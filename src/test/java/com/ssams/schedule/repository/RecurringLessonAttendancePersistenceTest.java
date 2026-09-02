package com.ssams.schedule.repository;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.global.config.JpaAuditingConfig;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonAttendance;
import com.ssams.schedule.domain.RecurringLessonOccurrence;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({
        TestcontainersConfiguration.class,
        JpaAuditingConfig.class
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class RecurringLessonAttendancePersistenceTest {

    @Autowired
    RecurringLessonRepository lessonRepository;

    @Autowired
    RecurringLessonOccurrenceRepository occurrenceRepository;

    @Autowired
    RecurringLessonAttendanceRepository attendanceRepository;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    EntityManager entityManager;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void attendancePersistsEnumAuditTimestampsAndOccurrenceRevision() {
        // given: 출석 revision을 한 번 올린 실제 정규수업 회차와 참여 학생
        StoredFixture fixture = saveFixture();
        fixture.occurrence().advanceAttendanceRevision();
        RecurringLessonAttendance attendance = attendanceRepository.save(
                RecurringLessonAttendance.create(
                        fixture.occurrence(),
                        fixture.child().getId(),
                        RecurringLessonAttendance.Status.PRESENT
                )
        );

        // when: 영속성 컨텍스트를 비우고 출석과 회차를 다시 조회
        entityManager.flush();
        entityManager.clear();
        RecurringLessonAttendance reloaded = attendanceRepository.findById(
                attendance.getId()
        ).orElseThrow();
        RecurringLessonOccurrence reloadedOccurrence = occurrenceRepository.findById(
                fixture.occurrence().getId()
        ).orElseThrow();

        // then: PRESENT 문자열 상태·감사시각과 revision 1을 스키마와 일치하게 복원
        assertThat(reloaded.getStatus()).isEqualTo(RecurringLessonAttendance.Status.PRESENT);
        assertThat(reloaded.getCreatedAt()).isNotNull();
        assertThat(reloaded.getUpdatedAt()).isNotNull();
        assertThat(reloadedOccurrence.getAttendanceRevision()).isEqualTo(1);
    }

    @Test
    void uniqueConstraintRejectsDuplicateAttendanceForOccurrenceAndChild() {
        // given: 같은 실제 회차와 학생에 이미 저장된 출석 한 건
        StoredFixture fixture = saveFixture();
        attendanceRepository.saveAndFlush(RecurringLessonAttendance.create(
                fixture.occurrence(),
                fixture.child().getId(),
                RecurringLessonAttendance.Status.PRESENT
        ));

        // when: 같은 회차·학생 조합으로 결석 행을 하나 더 삽입
        // then: DB 복합 UNIQUE가 상태와 무관하게 중복 출석을 거부
        assertThatThrownBy(() -> attendanceRepository.saveAndFlush(
                RecurringLessonAttendance.create(
                        fixture.occurrence(),
                        fixture.child().getId(),
                        RecurringLessonAttendance.Status.ABSENT
                )
        )).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void databaseCheckRejectsUnsupportedAttendanceStatus() {
        // given: 유효한 실제 회차·학생 FK와 직접 SQL에 필요한 감사시각
        StoredFixture fixture = saveFixture();
        entityManager.flush();

        // when: 도메인 enum을 우회해 LATE 상태를 직접 삽입
        // then: DB CHECK가 PRESENT·ABSENT 외 상태를 거부
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO recurring_lesson_attendance (
                    recurring_lesson_occurrence_id, child_id, status, created_at, updated_at
                ) VALUES (?, ?, 'LATE', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, fixture.occurrence().getId(), fixture.child().getId()))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("chk_recurring_lesson_attendance_status");
    }

    @Test
    void databaseCheckRejectsNegativeAttendanceRevision() {
        // given: attendance revision 0으로 생성된 정상 실제 회차
        StoredFixture fixture = saveFixture();
        entityManager.flush();

        // when: 도메인을 우회해 회차의 attendance revision을 음수로 갱신
        // then: DB CHECK가 0보다 작은 revision을 거부
        assertThatThrownBy(() -> jdbcTemplate.update("""
                UPDATE recurring_lesson_occurrence
                SET attendance_revision = -1
                WHERE id = ?
                """, fixture.occurrence().getId()))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("chk_recurring_lesson_occurrence_attendance_revision");
    }

    @Test
    void attendanceForeignKeysRejectMissingOccurrenceAndChild() {
        // given: 존재하지 않는 회차와 학생 ID 및 직접 SQL에 필요한 감사시각

        // when: 두 FK가 모두 없는 출석 행을 직접 삽입
        // then: DB 외래키가 고아 출석 생성을 거부
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO recurring_lesson_attendance (
                    recurring_lesson_occurrence_id, child_id, status, created_at, updated_at
                ) VALUES (?, ?, 'PRESENT', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, Long.MAX_VALUE, Long.MAX_VALUE))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private StoredFixture saveFixture() {
        AppUser parent = appUserRepository.save(
                AppUser.createInvitedParent("출석 영속성 학부모", null, null)
        );
        Child child = childRepository.save(Child.create(parent, "출석 영속성 학생"));
        RecurringLesson lesson = lessonRepository.save(RecurringLesson.create(
                LocalDate.of(2026, 9, 1),
                LocalTime.of(17, 0),
                Set.of(DayOfWeek.THURSDAY)
        ));
        RecurringLessonOccurrence occurrence = occurrenceRepository.save(
                RecurringLessonOccurrence.create(lesson, LocalDate.of(2026, 9, 10))
        );
        return new StoredFixture(child, occurrence);
    }

    private record StoredFixture(Child child, RecurringLessonOccurrence occurrence) {
    }
}
