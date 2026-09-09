package com.ssams.swim.repository;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.global.config.JpaAuditingConfig;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({TestcontainersConfiguration.class, JpaAuditingConfig.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class SwimRecordPersistenceTest {

    private static final LocalDate DATE = LocalDate.of(2026, 9, 3);

    @Autowired
    SwimRecordRepository recordRepository;

    @Autowired
    AppUserRepository userRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    EntityManager entityManager;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @ParameterizedTest
    @EnumSource(value = SwimStroke.class, names = {"FREESTYLE", "IM"})
    void dateHundredthPrecisionCreatorAndAuditFieldsSurvivePersistence(SwimStroke stroke) {
        // given: 1분 20.12초를 의미하는 정수 80120ms 메인 기록
        Fixture fixture = fixture();
        SwimRecord stored = recordRepository.saveAndFlush(SwimRecord.create(
                fixture.childId(), DATE, stroke, 50, 80_120, fixture.creatorId()));

        // when: 영속성 컨텍스트를 비우고 실제 MySQL 저장값을 재조회
        entityManager.clear();
        SwimRecord reloaded = recordRepository.findById(stored.getId()).orElseThrow();

        // then: 날짜 이동·시간 반올림 없이 DATE·정수 시간·입력자·감사시각 보존
        assertThat(reloaded.getMeasuredOn()).isEqualTo(DATE);
        assertThat(reloaded.getStroke()).isEqualTo(stroke);
        assertThat(reloaded.getElapsedMs()).isEqualTo(80_120);
        assertThat(reloaded.getCreatedBy()).isEqualTo(fixture.creatorId());
        assertThat(reloaded.getVersion()).isZero();
        assertThat(reloaded.getCreatedAt()).isNotNull();
        assertThat(reloaded.getUpdatedAt()).isNotNull();
    }

    @ParameterizedTest
    @EnumSource(value = SwimStroke.class, names = {"FREESTYLE", "IM"})
    void uniqueConstraintRejectsSecondRecordForSameStudentDateStrokeAndDistance(SwimStroke stroke) {
        // given: 학생·측정일·영법·50m 조합에 이미 저장된 한 기록
        Fixture fixture = fixture();
        recordRepository.saveAndFlush(SwimRecord.create(
                fixture.childId(), DATE, stroke, 50, 80_120, fixture.creatorId()));

        // when: 같은 복합 키에 다른 측정 시간을 추가
        // then: 서비스 검증을 우회해도 DB UNIQUE가 중복을 거부
        assertThatThrownBy(() -> recordRepository.saveAndFlush(SwimRecord.create(
                fixture.childId(), DATE, stroke, 50, 79_000, fixture.creatorId())))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @ParameterizedTest
    @CsvSource({"FREESTYLE, 0", "FREESTYLE, -10", "FREESTYLE, 1", "FREESTYLE, 80123",
            "IM, 0", "IM, -10", "IM, 1", "IM, 80123"})
    void checkConstraintRejectsNonPositiveOrSubHundredthMilliseconds(String stroke, int elapsedMs) {
        // given: 유효한 학생·작성자 FK와 10ms 단위 양수 계약을 위반하는 시간
        Fixture fixture = fixture();

        // when: 도메인 검증을 우회해 잘못된 시간을 직접 INSERT
        // then: DB CHECK가 0·음수·허용 정밀도 미만 입력을 거부
        assertThatThrownBy(() -> insert(fixture.childId(), fixture.creatorId(),
                stroke, 50, elapsedMs, 0))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("chk_swim_record_elapsed");
    }

    @Test
    void checkConstraintRejectsUnsupportedStroke() {
        // given: 유효한 FK와 지원하지 않는 영법 문자열
        Fixture fixture = fixture();

        // when: 알 수 없는 영법을 직접 SQL로 저장
        // then: DB CHECK가 지원하는 다섯 영법 외 값을 거부
        assertThatThrownBy(() -> insert(fixture.childId(), fixture.creatorId(),
                "UNKNOWN", 50, 80_000, 0))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("chk_swim_record_stroke");
    }

    @ParameterizedTest
    @ValueSource(strings = {"FREESTYLE", "IM"})
    void checkConstraintRejectsUnsupportedDistance(String stroke) {
        // given: 유효한 FK와 지원하지 않는 400m 거리
        Fixture fixture = fixture();

        // when: 400m 기록을 직접 SQL로 저장
        // then: DB CHECK가 25·50·100·200m 외 거리를 거부
        assertThatThrownBy(() -> insert(fixture.childId(), fixture.creatorId(),
                stroke, 400, 80_000, 0))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("chk_swim_record_distance");
    }

    @Test
    void checkConstraintRejectsNegativeVersion() {
        // given: 유효한 FK와 음수인 동시 편집 버전
        Fixture fixture = fixture();

        // when: version -1의 기록을 직접 SQL로 저장
        // then: DB CHECK가 음수 버전을 거부
        assertThatThrownBy(() -> insert(fixture.childId(), fixture.creatorId(),
                "FREESTYLE", 50, 80_000, -1))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("chk_swim_record_version");
    }

    @Test
    void childForeignKeyRejectsMissingStudent() {
        // given: 존재하는 작성자와 존재하지 않는 학생 ID
        Fixture fixture = fixture();

        // when: 학생이 없는 기록을 직접 저장
        // then: 실제 MySQL FK가 고아 기록 생성을 거부
        assertThatThrownBy(() -> insert(Long.MAX_VALUE, fixture.creatorId(),
                "FREESTYLE", 50, 80_000, 0))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void creatorForeignKeyRejectsMissingInputUser() {
        // given: 존재하는 학생과 존재하지 않는 입력자 ID
        Fixture fixture = fixture();

        // when: 입력자가 없는 기록을 직접 저장
        // then: 실제 MySQL FK가 잘못된 입력자 연결을 거부
        assertThatThrownBy(() -> insert(fixture.childId(), Long.MAX_VALUE,
                "FREESTYLE", 50, 80_000, 0))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private Fixture fixture() {
        AppUser creator = userRepository.save(AppUser.createAdmin(
                "persistence-admin", "{noop}password", "입력자"));
        AppUser parent = userRepository.save(AppUser.createInvitedParent("학부모", null, null));
        Child child = childRepository.save(Child.create(parent, "기록 학생"));
        entityManager.flush();
        return new Fixture(child.getId(), creator.getId());
    }

    private void insert(long childId, long creatorId, String stroke, int distance,
                        int elapsedMs, long version) {
        jdbcTemplate.update("""
                INSERT INTO swim_record (
                    child_id, measured_on, stroke, distance_m, elapsed_ms, created_by,
                    version, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, childId, DATE, stroke, distance, elapsedMs, creatorId, version);
    }

    private record Fixture(long childId, long creatorId) {
    }
}
