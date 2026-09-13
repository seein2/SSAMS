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
import java.util.UUID;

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
    private static final String ROUNDS = "[{\"status\":\"dns\",\"start\":null,\"finish\":null,\"elapsedMs\":null}]";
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
    void studentRoundSnapshotSessionOrderAndUtcTimestampsSurvivePersistence() {
        // given: 학생 이름·세션 UUID·회차 기록을 가진 완료된 인터벌 결과
        Fixture fixture = fixture();
        IntervalRecord stored = recordRepository.saveAndFlush(record(fixture, TOKEN, 0, FREESTYLE_KICK, 50));

        // when: 영속성 컨텍스트를 비우고 실제 MySQL 저장값을 재조회
        entityManager.clear();
        IntervalRecord reloaded = recordRepository.findById(stored.getId()).orElseThrow();

        // then: 학생별 불변 결과와 UTC 감사 시각을 보존
        assertThat(reloaded.getPerformedOn()).isEqualTo(DATE);
        assertThat(reloaded.getStroke()).isEqualTo(FREESTYLE_KICK);
        assertThat(reloaded.getDistanceM()).isEqualTo(50);
        assertThat(reloaded.getTargetIntervalMs()).isEqualTo(80_000);
        assertThat(reloaded.getRepetitions()).isEqualTo(1);
        assertThat(reloaded.getCreatedBy()).isEqualTo(fixture.creatorId());
        assertThat(reloaded.getChildName()).isEqualTo("인터벌 학생");
        assertThat(reloaded.getClientSessionId()).isEqualTo(TOKEN);
        assertThat(reloaded.getStudentOrder()).isZero();
        assertThat(reloaded.getRoundsJson()).isEqualTo(ROUNDS);
        assertThat(reloaded.getCompletedAt()).isEqualTo(AUDIT_TIME);
        assertThat(reloaded.getCreatedAt()).isEqualTo(AUDIT_TIME);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT DATE_FORMAT(created_at, '%Y-%m-%d %H:%i:%s.%f')
                FROM interval_record WHERE id = ?
                """, String.class, stored.getId())).isEqualTo("2026-09-02 16:23:45.123456");
    }

    @ParameterizedTest
    @EnumSource(IntervalStroke.class)
    void everyTimerStrokeSupportsAllFourDistances(IntervalStroke stroke) {
        // given: 타이머에서 지원하는 여섯 영법 중 하나와 네 거리
        Fixture fixture = fixture();

        // when: 각 거리를 서로 다른 세션 결과로 저장
        for (int distance : List.of(25, 50, 100, 200)) {
            recordRepository.save(record(fixture, UUID.randomUUID().toString(), 0, stroke, distance));
        }
        recordRepository.flush();
        entityManager.clear();

        // then: DB 영법·거리 제약과 JPA 매핑이 모든 허용 조합을 수용
        assertThat(recordRepository.findAll()).hasSize(4)
                .allSatisfy(record -> assertThat(record.getStroke()).isEqualTo(stroke))
                .extracting(IntervalRecord::getDistanceM).containsExactlyInAnyOrder(25, 50, 100, 200);
    }

    @Test
    void sameStudentCanHaveIndependentTimerSessionsWithIdenticalSettings() {
        // given: 같은 학생이 같은 조건으로 수행한 두 타이머 세션
        Fixture fixture = fixture();

        // when: 서로 다른 UUID의 결과를 저장
        IntervalRecord first = recordRepository.save(record(fixture, TOKEN, 0, FREESTYLE, 50));
        IntervalRecord second = recordRepository.saveAndFlush(record(fixture, UUID.randomUUID().toString(), 0, FREESTYLE, 50));

        // then: 훈련 조건이 같아도 세션별 기록이 각각 유지
        assertThat(first.getId()).isNotEqualTo(second.getId());
        assertThat(recordRepository.count()).isEqualTo(2);
    }

    @Test
    void databaseRejectsDuplicateStudentWithinOneSession() {
        // given: 한 세션에 이미 저장된 학생의 결과
        Fixture fixture = fixture();
        recordRepository.saveAndFlush(record(fixture, TOKEN, 0, FREESTYLE, 50));

        // when: 같은 세션의 다른 순서에 같은 학생을 다시 저장
        // then: 세션·학생 유일성 제약으로 중복 참가를 거부
        assertThatThrownBy(() -> recordRepository.saveAndFlush(record(fixture, TOKEN, 1, FREESTYLE, 50)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_interval_record_session_child");
    }

    @Test
    void databaseRejectsDuplicateStudentOrderWithinOneSession() {
        // given: 0번 순서가 이미 사용 중인 세션과 다른 학생
        Fixture fixture = fixture();
        recordRepository.saveAndFlush(record(fixture, TOKEN, 0, FREESTYLE, 50));
        Child first = childRepository.findById(fixture.childId()).orElseThrow();
        Child second = childRepository.saveAndFlush(Child.create(first.getParent(), "둘째 학생"));

        // when: 다른 학생에게 같은 세션의 0번 순서를 지정
        // then: 세션·순서 유일성 제약으로 두 대표 기록이 생기는 것을 방지
        assertThatThrownBy(() -> recordRepository.saveAndFlush(record(
                new Fixture(second.getId(), fixture.creatorId()), TOKEN, 0, FREESTYLE, 50)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_interval_record_session_order");
    }

    @Test
    void intervalResultsDoNotEnterMainRecordPersonalBestCalculation() {
        // given: 같은 학생의 자유형 50m 메인 측정 기록 80초
        Fixture fixture = fixture();
        mainRecordRepository.saveAndFlush(SwimRecord.create(
                fixture.childId(), DATE, SwimStroke.FREESTYLE, 50, 80_000, fixture.creatorId()));

        // when: 같은 종목의 인터벌 타이머 결과를 별도 저장
        recordRepository.saveAndFlush(record(fixture, TOKEN, 0, FREESTYLE, 50));

        // then: 메인 PB는 메인 측정 기록만 대상으로 계산
        assertThat(mainRecordRepository.findPersonalBest(fixture.childId(), SwimStroke.FREESTYLE, 50))
                .isEqualTo(80_000);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1_000, 1, 80_123, 3_600_000})
    void databaseRejectsTargetOutsideTimerLimits(int targetIntervalMs) {
        // given: 1~3599초 정수 간격 계약을 위반한 목표값
        Fixture fixture = fixture();

        // when: 도메인 검증을 우회해 잘못된 간격을 직접 저장
        // then: DB 제약이 잘못된 목표 간격을 거부
        assertThatThrownBy(() -> insert(fixture.childId(), fixture.creatorId(), "FREESTYLE", 50, targetIntervalMs, 1, ROUNDS))
                .isInstanceOf(RuntimeException.class).hasMessageContaining("chk_interval_record_target_interval");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 21})
    void databaseRejectsRepetitionsOutsideTimerLimits(int repetitions) {
        // given: 타이머 반복 횟수 1~20회 범위를 벗어난 값
        Fixture fixture = fixture();

        // when: 잘못된 반복 횟수를 직접 저장
        // then: DB 제약이 잘못된 훈련 조건을 거부
        assertThatThrownBy(() -> insert(fixture.childId(), fixture.creatorId(), "FREESTYLE", 50, 80_000, repetitions, ROUNDS))
                .isInstanceOf(RuntimeException.class).hasMessageContaining("chk_interval_record_repetitions");
    }

    @Test
    void databaseRejectsStrokeNoLongerSupportedByTheTimer() {
        // given: 타이머에서 사용하지 않는 과거 배영 발차기 코드
        Fixture fixture = fixture();

        // when: 해당 영법을 직접 저장
        // then: 현재 여섯 영법 범위 밖의 값을 거부
        assertThatThrownBy(() -> insert(fixture.childId(), fixture.creatorId(), "BACKSTROKE_KICK", 50, 80_000, 1, ROUNDS))
                .isInstanceOf(RuntimeException.class).hasMessageContaining("chk_interval_record_stroke");
    }

    @Test
    void databaseRejectsUnsupportedDistance() {
        // given: 지원하지 않는 400m 거리
        Fixture fixture = fixture();

        // when: 해당 거리를 직접 저장
        // then: 허용된 네 거리 외 값을 거부
        assertThatThrownBy(() -> insert(fixture.childId(), fixture.creatorId(), "FREESTYLE", 400, 80_000, 1, ROUNDS))
                .isInstanceOf(RuntimeException.class).hasMessageContaining("chk_interval_record_distance");
    }

    @Test
    void databaseRejectsInvalidRoundDocument() {
        // given: JSON 형식이 아닌 회차 기록
        Fixture fixture = fixture();

        // when: 손상된 회차 문서를 직접 저장
        // then: DB JSON 제약으로 재조회할 수 없는 결과를 거부
        assertThatThrownBy(() -> insert(fixture.childId(), fixture.creatorId(), "FREESTYLE", 50, 80_000, 1, "not-json"))
                .isInstanceOf(RuntimeException.class).hasMessageContaining("chk_interval_record_rounds");
    }

    @Test
    void studentForeignKeyRejectsOrphanResult() {
        // given: 존재하는 저장 계정과 존재하지 않는 학생
        Fixture fixture = fixture();

        // when: 대상 학생이 없는 결과를 직접 저장
        // then: 학생 FK가 고아 기록을 거부
        assertThatThrownBy(() -> insert(Long.MAX_VALUE, fixture.creatorId(), "FREESTYLE", 50, 80_000, 1, ROUNDS))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("fk_interval_record_child");
    }

    @Test
    void creatorForeignKeyRejectsMissingUser() {
        // given: 존재하는 학생과 존재하지 않는 저장 계정
        Fixture fixture = fixture();

        // when: 저장 계정이 없는 결과를 직접 저장
        // then: 작성자 FK가 잘못된 연결을 거부
        assertThatThrownBy(() -> insert(fixture.childId(), Long.MAX_VALUE, "FREESTYLE", 50, 80_000, 1, ROUNDS))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("fk_interval_record_creator");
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

    private static IntervalRecord record(Fixture fixture, String sessionId, int order, IntervalStroke stroke, int distance) {
        return IntervalRecord.create(sessionId, order, fixture.childId(), "인터벌 학생", DATE, AUDIT_TIME,
                stroke, distance, 80_000, 1, ROUNDS, fixture.creatorId(), AUDIT_TIME);
    }

    private void insert(long childId, long creatorId, String stroke, int distance,
                        int targetIntervalMs, int repetitions, String roundsJson) {
        jdbcTemplate.update("""
                INSERT INTO interval_record (
                    child_id, performed_on, stroke, distance_m, target_interval_ms, repetitions,
                    created_by, created_at, client_session_id, student_order, child_name, completed_at, rounds_json
                ) VALUES (?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), ?, 0, '학생', UTC_TIMESTAMP(6), ?)
                """, childId, DATE, stroke, distance, targetIntervalMs, repetitions, creatorId, TOKEN, roundsJson);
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
