package com.ssams.schedule.repository;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.global.config.JpaAuditingConfig;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonParticipation;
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
class RecurringLessonPersistenceTest {

    @Autowired
    RecurringLessonRepository lessonRepository;

    @Autowired
    RecurringLessonParticipationRepository participationRepository;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    EntityManager entityManager;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void weekdaysUseStringValuesAndRejectDuplicatesPerLesson() {
        // given: 월요일 한 개를 가진 반복수업
        RecurringLesson lesson = lessonRepository.save(RecurringLesson.create(
                LocalDate.of(2026, 9, 1),
                null,
                LocalTime.of(17, 0),
                Set.of(DayOfWeek.MONDAY)
        ));
        entityManager.flush();

        // when: 같은 수업에 동일한 MONDAY 요일을 DB로 한 번 더 삽입
        // then: 문자열 저장값과 복합 PK가 중복 요일을 거부
        assertThat(jdbcTemplate.queryForObject("""
                SELECT weekday
                FROM recurring_lesson_weekday
                WHERE recurring_lesson_id = ?
                """, String.class, lesson.getId())).isEqualTo("MONDAY");
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO recurring_lesson_weekday (recurring_lesson_id, weekday)
                VALUES (?, 'MONDAY')
                """, lesson.getId()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void databaseRejectsReversedLessonAndParticipationRanges() {
        // given: 유효한 수업·학부모·학생 FK
        Child child = saveChild();
        RecurringLesson lesson = lessonRepository.save(RecurringLesson.create(
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 12, 31),
                LocalTime.of(17, 0),
                Set.of(DayOfWeek.MONDAY)
        ));
        entityManager.flush();

        // when: 종료일이 시작일보다 빠른 참여기간을 SQL로 직접 삽입
        // then: MySQL CHECK 제약이 JPA 검증을 우회한 잘못된 기간도 거부
        assertThatThrownBy(() -> jdbcTemplate.update("""
                INSERT INTO recurring_lesson_participation (
                    recurring_lesson_id, child_id, start_date, end_date,
                    created_at, updated_at
                ) VALUES (
                    ?, ?, '2026-10-10', '2026-10-09',
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """, lesson.getId(), child.getId()))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("chk_recurring_lesson_participation_date_range");
    }

    @Test
    void referencedLessonAndChildCannotBePhysicallyDeleted() {
        // given: 참여 이력이 FK로 참조하는 수업과 학생
        Child child = saveChild();
        RecurringLesson lesson = lessonRepository.save(RecurringLesson.create(
                LocalDate.of(2026, 9, 1),
                null,
                LocalTime.of(17, 0),
                Set.of(DayOfWeek.MONDAY)
        ));
        participationRepository.save(RecurringLessonParticipation.create(
                lesson,
                child.getId(),
                LocalDate.of(2026, 9, 1),
                null
        ));
        entityManager.flush();

        // when: 참여 이력을 남긴 채 학생을 물리 삭제
        childRepository.deleteById(child.getId());

        // then: RESTRICT FK가 과거 참여 이력 손실을 차단
        assertThatThrownBy(entityManager::flush)
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("fk_recurring_lesson_participation_child");
    }

    private Child saveChild() {
        AppUser parent = appUserRepository.save(
                AppUser.createInvitedParent("테스트 학부모", null, null)
        );
        return childRepository.save(Child.create(parent, "테스트 학생"));
    }
}
