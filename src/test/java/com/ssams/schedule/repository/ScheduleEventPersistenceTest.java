package com.ssams.schedule.repository;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.global.config.JpaAuditingConfig;
import com.ssams.schedule.domain.ScheduleEvent;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({
        TestcontainersConfiguration.class,
        JpaAuditingConfig.class
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class ScheduleEventPersistenceTest {

    private static final Instant START_AT = Instant.parse("2026-09-15T08:30:00.123456Z");
    private static final LocalDateTime START_AT_UTC =
            LocalDateTime.ofInstant(START_AT, ZoneOffset.UTC);

    @Autowired
    ScheduleEventRepository eventRepository;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    EntityManager entityManager;

    @Test
    void eventValuesUtcInstantAndTargetsRoundTripThroughJpa() {
        // given: 공백을 제거할 제목과 선택 대상 학생을 가진 UTC 일정
        Child child = saveChild();
        ScheduleEvent event = eventRepository.saveAndFlush(ScheduleEvent.create(
                "  기록 측정  ",
                ScheduleEvent.TargetScope.SELECTED,
                START_AT,
                List.of(child.getId())
        ));
        entityManager.clear();

        // when: JPA와 DB를 통해 일정 값과 UTC 저장 시각을 각각 다시 조회
        ScheduleEvent reloaded = eventRepository.findByIdAndStatus(
                event.getId(),
                ScheduleEvent.Status.ACTIVE
        ).orElseThrow();
        StoredEvent storedEvent = jdbcTemplate.queryForObject("""
                SELECT title, target_scope, status, start_at
                FROM schedule_event
                WHERE id = ?
                """, (resultSet, rowNumber) -> new StoredEvent(
                resultSet.getString("title"),
                resultSet.getString("target_scope"),
                resultSet.getString("status"),
                resultSet.getObject("start_at", LocalDateTime.class)
        ), event.getId());

        // then: 정규화한 도메인 값·대상과 마이크로초 단위 UTC 값이 변형 없이 보존
        assertThat(reloaded.getTitle()).isEqualTo("기록 측정");
        assertThat(reloaded.getTargetScope()).isEqualTo(ScheduleEvent.TargetScope.SELECTED);
        assertThat(reloaded.getStartAt()).isEqualTo(START_AT);
        assertThat(reloaded.getSelectedChildIds()).containsExactly(child.getId());
        assertThat(storedEvent).isEqualTo(new StoredEvent(
                "기록 측정",
                "SELECTED",
                "ACTIVE",
                START_AT_UTC
        ));
    }

    @Test
    void databaseRejectsUnsupportedEventEnumValues() {
        // given: 대상 범위·상태 중 하나가 계약 밖의 문자열인 두 일정 입력

        // when: 잘못된 문자열을 각각 DB에 직접 저장
        // then: 각 enum CHECK 제약이 JPA 검증을 우회한 입력도 거부
        assertThatThrownBy(() -> insertEvent(
                7002L,
                "잘못된 대상 범위",
                "GROUP",
                "ACTIVE"
        )).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_schedule_event_target_scope");
        assertThatThrownBy(() -> insertEvent(
                7003L,
                "잘못된 상태",
                "ALL",
                "DELETED"
        )).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_schedule_event_status");
    }

    @Test
    void databaseEnforcesRequiredNormalizedEventTitle() {
        // given: 경계 길이 제목과 누락·공백·미정규화·초과 제목 입력

        // when: 제목 경계와 잘못된 제목을 DB에 직접 저장
        insertEvent(7005L, "가".repeat(100), "ALL", "ACTIVE");

        // then: 모든 일정은 정규화한 1~100자 제목만 허용
        assertThat(jdbcTemplate.queryForObject(
                "SELECT CHAR_LENGTH(title) FROM schedule_event WHERE id = 7005",
                Integer.class
        )).isEqualTo(100);
        assertThatThrownBy(() -> insertEvent(
                7006L,
                null,
                "ALL",
                "ACTIVE"
        )).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertEvent(
                7007L,
                "   ",
                "ALL",
                "ACTIVE"
        )).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_schedule_event_title");
        assertThatThrownBy(() -> insertEvent(
                7008L,
                "가".repeat(101),
                "ALL",
                "ACTIVE"
        )).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertEvent(
                7009L,
                "  미정규화 제목  ",
                "ALL",
                "ACTIVE"
        )).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_schedule_event_title");
    }

    @Test
    void targetRelationRejectsDuplicateChildPerEvent() {
        // given: 선택 대상 일정에 한 학생이 이미 연결된 관계
        Child child = saveChild();
        insertEvent(7010L, "선택 일정", "SELECTED", "ACTIVE");
        insertTarget(7010L, child.getId());

        // when: 같은 일정과 학생의 대상 관계를 한 번 더 저장
        // then: event_id와 child_id 복합 PK가 중복 대상을 거부
        assertThatThrownBy(() -> insertTarget(7010L, child.getId()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void referencedEventAndChildCannotBePhysicallyDeleted() {
        // given: 선택 대상 관계가 참조하는 일정과 학생
        Child child = saveChild();
        insertEvent(7011L, "삭제 방지 일정", "SELECTED", "ACTIVE");
        insertTarget(7011L, child.getId());

        // when: 대상 관계를 남긴 채 일정과 학생을 각각 물리 삭제
        // then: 두 RESTRICT FK가 일정 이력과 대상 연결 손실을 차단
        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM schedule_event WHERE id = 7011"
        )).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_schedule_event_target_event");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM child WHERE id = ?",
                child.getId()
        )).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_schedule_event_target_child");
    }

    private Child saveChild() {
        AppUser parent = appUserRepository.save(
                AppUser.createInvitedParent("테스트 학부모", null, null)
        );
        return childRepository.saveAndFlush(Child.create(parent, "테스트 학생"));
    }

    private void insertEvent(
            long id,
            String title,
            String targetScope,
            String status
    ) {
        jdbcTemplate.update("""
                INSERT INTO schedule_event (
                    id, title, target_scope, start_at, status,
                    created_at, updated_at
                ) VALUES (
                    ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """, id, title, targetScope, START_AT_UTC, status);
    }

    private void insertTarget(long eventId, long childId) {
        jdbcTemplate.update("""
                INSERT INTO schedule_event_target (event_id, child_id)
                VALUES (?, ?)
                """, eventId, childId);
    }

    private record StoredEvent(
            String title,
            String targetScope,
            String status,
            LocalDateTime startAt
    ) {
    }
}
