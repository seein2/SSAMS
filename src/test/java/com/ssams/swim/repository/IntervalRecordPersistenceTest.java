package com.ssams.swim.repository;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.global.config.JpaAuditingConfig;
import com.ssams.swim.domain.IntervalRecord;
import com.ssams.swim.domain.IntervalStroke;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static com.ssams.swim.domain.IntervalStroke.FREESTYLE;
import static com.ssams.swim.domain.IntervalStroke.FREESTYLE_KICK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({TestcontainersConfiguration.class, JpaAuditingConfig.class,
        IntervalRecordPersistenceTest.FixedClockConfiguration.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class IntervalRecordPersistenceTest {

    private static final LocalDate DATE = LocalDate.of(2026, 9, 3);
    private static final Instant AUDIT_TIME = Instant.parse("2026-09-02T16:23:45.123456Z");
    private static final String TOKEN = "eb035a10-2d6c-4442-aeb8-a8743b5a27d2";

    @Autowired
    IntervalRecordRepository recordRepository;

    @Autowired
    SwimRecordRepository mainRecordRepository;

    @Autowired
    AppUserRepository userRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    EntityManager entityManager;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void businessDateWholeSecondTargetCreatorAndUtcAuditSurvivePersistence() {
        // given: 한국 수행일과 1분 20초 출발 간격·계획 8회인 발차기 목표 기록
        Fixture fixture = fixture();
        IntervalRecord stored = recordRepository.saveAndFlush(IntervalRecord.create(
                fixture.childId(), DATE, FREESTYLE_KICK, 50, 80_000, 8, fixture.creatorId()));

        // when: 영속성 컨텍스트를 비우고 실제 MySQL 저장값을 재조회
        entityManager.clear();
        IntervalRecord reloaded = recordRepository.findById(stored.getId()).orElseThrow();

        // then: DATE·목표값·횟수·최초 입력자를 보존하고 감사시각은 UTC로 저장
        assertThat(reloaded.getPerformedOn()).isEqualTo(DATE);
        assertThat(reloaded.getStroke()).isEqualTo(FREESTYLE_KICK);
        assertThat(reloaded.getDistanceM()).isEqualTo(50);
        assertThat(reloaded.getTargetIntervalMs()).isEqualTo(80_000);
        assertThat(reloaded.getPlannedRepetitions()).isEqualTo(8);
        assertThat(reloaded.getCreatedBy()).isEqualTo(fixture.creatorId());
        assertThat(reloaded.getVersion()).isZero();
        assertThat(reloaded.getCreatedAt()).isEqualTo(AUDIT_TIME);
        assertThat(reloaded.getUpdatedAt()).isEqualTo(AUDIT_TIME);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT DATE_FORMAT(created_at, '%Y-%m-%d %H:%i:%s.%f')
                FROM interval_record WHERE id = ?
                """, String.class, stored.getId())).isEqualTo("2026-09-02 16:23:45.123456");
    }

    @Test
    void changingGoalKeepsOriginalStudentCreatorAndCreationTimeButAdvancesVersion() {
        // given: 처음 저장한 학생별 인터벌 목표와 최초 입력자·생성시각
        Fixture fixture = fixture();
        IntervalRecord stored = recordRepository.saveAndFlush(IntervalRecord.create(
                fixture.childId(), DATE, FREESTYLE_KICK, 50, 80_000, 8, fixture.creatorId()));

        // when: 기존 행의 수행일과 훈련 목표를 수정한 뒤 다시 조회
        stored.update(DATE.minusDays(1), FREESTYLE, 100, 120_000, 6);
        recordRepository.flush();
        entityManager.clear();
        IntervalRecord reloaded = recordRepository.findById(stored.getId()).orElseThrow();

        // then: 수정 가능한 값만 바뀌고 소유 학생·최초 입력자·생성시각은 유지
        assertThat(reloaded.getPerformedOn()).isEqualTo(DATE.minusDays(1));
        assertThat(reloaded.getStroke()).isEqualTo(FREESTYLE);
        assertThat(reloaded.getDistanceM()).isEqualTo(100);
        assertThat(reloaded.getTargetIntervalMs()).isEqualTo(120_000);
        assertThat(reloaded.getPlannedRepetitions()).isEqualTo(6);
        assertThat(reloaded.getChildId()).isEqualTo(fixture.childId());
        assertThat(reloaded.getCreatedBy()).isEqualTo(fixture.creatorId());
        assertThat(reloaded.getCreatedAt()).isEqualTo(AUDIT_TIME);
        assertThat(reloaded.getVersion()).isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource(IntervalStroke.class)
    void allEightStrokesSupportAllFourDistances(IntervalStroke stroke) {
        // given: 지원하는 영법 또는 발차기 한 종류와 네 훈련 거리
        Fixture fixture = fixture();

        // when: 같은 학생·날짜에 25·50·100·200m 목표를 각각 저장
        for (int distance : List.of(25, 50, 100, 200)) {
            recordRepository.save(IntervalRecord.create(
                    fixture.childId(), DATE, stroke, distance, 90_000, 10, fixture.creatorId()));
        }
        recordRepository.flush();
        entityManager.clear();

        // then: DB 영법·거리 제약과 JPA 매핑이 모든 허용 조합을 수용
        assertThat(recordRepository.findAll()).hasSize(4)
                .allSatisfy(record -> assertThat(record.getStroke()).isEqualTo(stroke))
                .extracting(IntervalRecord::getDistanceM).containsExactlyInAnyOrder(25, 50, 100, 200);
    }

    @Test
    void identicalTrainingConditionsCanBeSavedAsIndependentRecords() {
        // given: 같은 학생·수행일·영법·거리·목표 간격·횟수를 가진 두 번의 훈련
        Fixture fixture = fixture();

        // when: 모든 업무 조건이 같은 두 행을 각각 저장
        IntervalRecord first = recordRepository.save(IntervalRecord.create(
                fixture.childId(), DATE, FREESTYLE, 50, 80_000, 8, fixture.creatorId()));
        IntervalRecord second = recordRepository.saveAndFlush(IntervalRecord.create(
                fixture.childId(), DATE, FREESTYLE, 50, 80_000, 8, fixture.creatorId()));

        // then: 업무 UNIQUE나 훈련 그룹 없이 서로 다른 식별자를 가진 두 기록이 유지
        assertThat(first.getId()).isNotEqualTo(second.getId());
        assertThat(recordRepository.count()).isEqualTo(2);
    }

    @Test
    void intervalTargetsNeverEnterMainRecordPersonalBestCalculation() {
        // given: 같은 학생의 자유형 50m 메인 측정 기록 80초
        Fixture fixture = fixture();
        mainRecordRepository.saveAndFlush(SwimRecord.create(
                fixture.childId(), DATE, SwimStroke.FREESTYLE, 50, 80_000, fixture.creatorId()));

        // when: 같은 종목의 인터벌 목표로 1초를 별도 저장
        recordRepository.saveAndFlush(IntervalRecord.create(
                fixture.childId(), DATE, FREESTYLE, 50, 1_000, 8, fixture.creatorId()));

        // then: 메인 PB는 실제 측정 기록 80초를 유지하고 두 기록 유형이 분리
        assertThat(mainRecordRepository.findPersonalBest(fixture.childId(), SwimStroke.FREESTYLE, 50))
                .isEqualTo(80_000);
        assertThat(mainRecordRepository.count()).isEqualTo(1);
        assertThat(recordRepository.count()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1_000, 1, 80_123})
    void databaseRejectsNonPositiveOrFractionalSecondTarget(int targetIntervalMs) {
        // given: 양수 1000ms 배수 계약을 위반하는 목표 간격
        Fixture fixture = fixture();

        // when: 도메인 검증을 우회해 잘못된 간격을 직접 INSERT
        // then: DB CHECK가 0·음수·소수 초 간격을 거부
        assertThatThrownBy(() -> insert(fixture.childId(), fixture.creatorId(),
                "FREESTYLE", 50, targetIntervalMs, 8, 0))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("chk_interval_record_target_interval");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void databaseRejectsNonPositivePlannedRepetitions(int plannedRepetitions) {
        // given: 양의 정수 계약을 위반하는 계획 횟수
        Fixture fixture = fixture();

        // when: 0회 또는 음수 횟수를 직접 INSERT
        // then: DB CHECK가 유효하지 않은 훈련 계획을 거부
        assertThatThrownBy(() -> insert(fixture.childId(), fixture.creatorId(),
                "FREESTYLE", 50, 80_000, plannedRepetitions, 0))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("chk_interval_record_repetitions");
    }

    @Test
    void databaseRejectsUnsupportedStroke() {
        // given: 유효한 FK와 지원하지 않는 개인혼영 문자열
        Fixture fixture = fixture();

        // when: 허용된 여덟 영법 외 값을 직접 저장
        // then: DB CHECK가 정의되지 않은 영법을 거부
        assertThatThrownBy(() -> insert(fixture.childId(), fixture.creatorId(),
                "MEDLEY", 50, 80_000, 8, 0))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("chk_interval_record_stroke");
    }

    @Test
    void databaseRejectsUnsupportedDistance() {
        // given: 유효한 FK와 지원하지 않는 400m 거리
        Fixture fixture = fixture();

        // when: 400m 목표를 직접 저장
        // then: DB CHECK가 허용된 네 거리 외 값을 거부
        assertThatThrownBy(() -> insert(fixture.childId(), fixture.creatorId(),
                "FREESTYLE", 400, 80_000, 8, 0))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("chk_interval_record_distance");
    }

    @Test
    void databaseRejectsNegativeVersion() {
        // given: 유효한 FK와 음수 동시 수정 버전
        Fixture fixture = fixture();

        // when: version -1인 목표를 직접 저장
        // then: DB CHECK가 음수 버전을 거부
        assertThatThrownBy(() -> insert(fixture.childId(), fixture.creatorId(),
                "FREESTYLE", 50, 80_000, 8, -1))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("chk_interval_record_version");
    }

    @Test
    void studentForeignKeyRejectsOrphanRecord() {
        // given: 존재하는 입력자와 존재하지 않는 학생 ID
        Fixture fixture = fixture();

        // when: 대상 학생이 없는 목표 기록을 직접 저장
        // then: FK가 고아 기록 생성을 거부
        assertThatThrownBy(() -> insert(Long.MAX_VALUE, fixture.creatorId(),
                "FREESTYLE", 50, 80_000, 8, 0))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_interval_record_child");
    }

    @Test
    void creatorForeignKeyRejectsMissingInputUser() {
        // given: 존재하는 학생과 존재하지 않는 최초 입력자 ID
        Fixture fixture = fixture();

        // when: 최초 입력자가 없는 목표 기록을 직접 저장
        // then: FK가 잘못된 입력자 연결을 거부
        assertThatThrownBy(() -> insert(fixture.childId(), Long.MAX_VALUE,
                "FREESTYLE", 50, 80_000, 8, 0))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_interval_record_creator");
    }

    @Test
    void submissionPrimaryKeyRejectsReusedRequestToken() {
        // given: 이미 처리 영수증이 저장된 제출 토큰
        Fixture fixture = fixture();
        insertSubmission(fixture.creatorId(), 1);

        // when: 같은 토큰으로 새 영수증 행을 직접 저장
        // then: 업무 중복 허용과 별개로 요청 토큰은 DB에서 유일
        assertThatThrownBy(() -> insertSubmission(fixture.creatorId(), 0))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void submissionForeignKeyRejectsMissingActor() {
        // given: 별도 사전 조건 없이 존재하지 않는 제출 사용자 ID

        // when: 실제 사용자가 없는 영수증을 직접 저장
        // then: FK가 제출자 없는 기술용 영수증을 거부
        assertThatThrownBy(() -> insertSubmission(Long.MAX_VALUE, 0))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_interval_submission_actor");
    }

    @Test
    void submissionCompletionConstraintRejectsNonBooleanValue() {
        // given: 존재하는 제출 사용자와 참·거짓 이외의 완료값
        Fixture fixture = fixture();

        // when: MySQL BOOLEAN 표현 범위를 벗어난 2를 직접 저장
        // then: DB CHECK가 잘못된 영수증 상태를 거부
        assertThatThrownBy(() -> insertSubmission(fixture.creatorId(), 2))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("chk_interval_submission_completed");
    }

    private Fixture fixture() {
        AppUser creator = userRepository.save(AppUser.createAdmin(
                "interval-persistence-admin", "{noop}password", "입력자"));
        AppUser parent = userRepository.save(AppUser.createInvitedParent("학부모", null, null));
        Child child = childRepository.save(Child.create(parent, "인터벌 학생"));
        entityManager.flush();
        return new Fixture(child.getId(), creator.getId());
    }

    private void insert(long childId, long creatorId, String stroke, int distance,
                        int targetIntervalMs, int plannedRepetitions, long version) {
        jdbcTemplate.update("""
                INSERT INTO interval_record (
                    child_id, performed_on, stroke, distance_m, target_interval_ms, planned_repetitions,
                    created_by, version, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, childId, DATE, stroke, distance, targetIntervalMs, plannedRepetitions, creatorId, version);
    }

    private void insertSubmission(long actorId, int completed) {
        jdbcTemplate.update("""
                INSERT INTO interval_record_submission (token, actor_id, payload_hash, completed, created_at)
                VALUES (?, ?, ?, ?, UTC_TIMESTAMP(6))
                """, TOKEN, actorId, "a".repeat(64), completed);
    }

    private record Fixture(long childId, long creatorId) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean
        Clock clock() {
            return Clock.fixed(AUDIT_TIME, ZoneOffset.UTC);
        }
    }
}
