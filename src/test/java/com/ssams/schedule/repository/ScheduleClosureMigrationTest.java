package com.ssams.schedule.repository;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class ScheduleClosureMigrationTest {

    @Container
    static final MySQLContainer MYSQL =
            new MySQLContainer(DockerImageName.parse("mysql:8.4.11"));

    private DataSource dataSource;

    @BeforeEach
    void cleanSchema() {
        dataSource = new DriverManagerDataSource(
                MYSQL.getJdbcUrl(),
                MYSQL.getUsername(),
                MYSQL.getPassword()
        );
        Flyway.configure()
                .dataSource(dataSource)
                .cleanDisabled(false)
                .load()
                .clean();
    }

    @Test
    void v5DatabaseUpgradesWithoutChangingExistingScheduleRows() {
        // given: V5까지 적용한 뒤 반복 수업과 일정 이력이 저장된 기존 스키마
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .target("5")
                .load()
                .migrate();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson (
                    id, start_date, end_date, start_time, created_at, updated_at
                ) VALUES (
                    7101, '2026-09-01', NULL, '17:00:00',
                    '2026-08-01 00:00:00', '2026-08-01 00:00:00'
                )
                """);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson_weekday (recurring_lesson_id, weekday)
                VALUES (7101, 'MONDAY')
                """);
        jdbcTemplate.update("""
                INSERT INTO schedule_event (
                    id, title, target_scope, start_at, status, created_at, updated_at
                ) VALUES (
                    7201, '기존 일정', 'ALL', '2026-09-01 08:00:00', 'ACTIVE',
                    '2026-08-01 00:00:00', '2026-08-01 00:00:00'
                )
                """);

        // when: 같은 데이터베이스를 최신 V8까지 업그레이드
        Flyway flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load();
        flyway.migrate();

        // then: 기존 행은 그대로이며 휴관일·동기화·실제 회차 테이블이 추가됨
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("8");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT title FROM schedule_event WHERE id = 7201",
                String.class
        )).isEqualTo("기존 일정");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT weekday FROM recurring_lesson_weekday WHERE recurring_lesson_id = 7101",
                String.class
        )).isEqualTo("MONDAY");
        assertThat(tableCount(jdbcTemplate, "facility_closure")).isEqualTo(1);
        assertThat(tableCount(jdbcTemplate, "holiday_sync_state")).isEqualTo(1);
        assertThat(tableCount(jdbcTemplate, "recurring_lesson_occurrence")).isEqualTo(1);
    }

    @Test
    void facilityClosureSchemaSeparatesSourcesAndEnforcesSafeValues() {
        // given: V6 스키마와 같은 날짜의 공식·자체 휴관일 및 정상 동기화 상태
        migrateLatest();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        insertClosure(jdbcTemplate, 7301, "OFFICIAL", "2026-10-03", "개천절", "ACTIVE", true);
        insertClosure(jdbcTemplate, 7302, "CUSTOM", "2026-10-03", "시설 점검", "ACTIVE", false);
        jdbcTemplate.update("""
                INSERT INTO holiday_sync_state (
                    sync_year, last_attempt_at, last_success_at, last_failure_code,
                    created_at, updated_at
                ) VALUES (
                    2026, '2026-08-30 00:00:00', '2026-08-30 00:00:01', NULL,
                    '2026-08-30 00:00:00', '2026-08-30 00:00:01'
                )
                """);

        // when: 동일 source/date 중복과 잘못된 이름·source별 동기화 시각·실패 코드를 저장
        // then: 서로 다른 source는 공존하지만 각 DB 제약이 잘못된 값은 거부
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM facility_closure WHERE closure_date = '2026-10-03'",
                Long.class
        )).isEqualTo(2L);
        assertThatThrownBy(() -> insertClosure(
                jdbcTemplate,
                7303,
                "OFFICIAL",
                "2026-10-03",
                "중복",
                "ACTIVE",
                true
        )).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertClosure(
                jdbcTemplate,
                7304,
                "CUSTOM",
                "2026-10-04",
                "   ",
                "ACTIVE",
                false
        )).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_facility_closure_name");
        assertThatThrownBy(() -> insertClosure(
                jdbcTemplate,
                7305,
                "CUSTOM",
                "2026-10-05",
                "자체 휴관",
                "ACTIVE",
                true
        )).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_facility_closure_sync_source");
        assertThatThrownBy(() -> insertClosure(
                jdbcTemplate,
                7306,
                "OFFICIAL",
                "2026-10-06",
                "공식 휴일",
                "ACTIVE",
                false
        )).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_facility_closure_sync_source");
        assertThatThrownBy(() -> jdbcTemplate.update("""
                UPDATE holiday_sync_state
                SET last_failure_code = 'AUTH_KEY_EXPOSED'
                WHERE sync_year = 2026
                """)).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_holiday_sync_state_failure_code");
    }

    @Test
    void recurringLessonOccurrenceSchemaEnforcesOneValidOverridePerDate() {
        // given: V6 스키마의 반복 수업 한 건과 NORMAL·TIME_CHANGED 실제 회차
        migrateLatest();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson (
                    id, start_date, end_date, start_time, created_at, updated_at
                ) VALUES (
                    7401, '2026-09-01', NULL, '17:00:00',
                    '2026-08-01 00:00:00', '2026-08-01 00:00:00'
                )
                """);
        insertOccurrence(jdbcTemplate, 7501, 7401, "2026-09-07", "NORMAL", null);
        insertOccurrence(jdbcTemplate, 7502, 7401, "2026-09-14", "TIME_CHANGED", "18:30:00");

        // when: 같은 수업·날짜 중복과 상태에 맞지 않는 변경 시각 및 원본 수업 삭제를 시도
        // then: unique·상태-시간 CHECK·RESTRICT FK가 실제 회차 이력을 보호
        assertThatThrownBy(() -> insertOccurrence(
                jdbcTemplate,
                7503,
                7401,
                "2026-09-07",
                "CANCELLED",
                null
        )).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertOccurrence(
                jdbcTemplate,
                7504,
                7401,
                "2026-09-21",
                "CANCELLED",
                "19:00:00"
        )).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_recurring_lesson_occurrence_changed_time");
        assertThatThrownBy(() -> insertOccurrence(
                jdbcTemplate,
                7505,
                7401,
                "2026-09-28",
                "TIME_CHANGED",
                null
        )).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_recurring_lesson_occurrence_changed_time");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM recurring_lesson WHERE id = 7401"
        )).isInstanceOf(DataAccessException.class)
                .hasMessageContaining("fk_recurring_lesson_occurrence_lesson");
    }

    private void migrateLatest() {
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate();
    }

    private void insertClosure(
            JdbcTemplate jdbcTemplate,
            long id,
            String source,
            String closureDate,
            String name,
            String status,
            boolean withOfficialSyncTime
    ) {
        jdbcTemplate.update("""
                INSERT INTO facility_closure (
                    id, source, closure_date, name, status, official_synced_at,
                    created_at, updated_at
                ) VALUES (
                    ?, ?, CAST(? AS DATE), ?, ?, ?,
                    '2026-08-30 00:00:00', '2026-08-30 00:00:00'
                )
                """, id, source, closureDate, name, status,
                withOfficialSyncTime ? "2026-08-30 00:00:00" : null);
    }

    private void insertOccurrence(
            JdbcTemplate jdbcTemplate,
            long id,
            long lessonId,
            String lessonDate,
            String status,
            String changedStartTime
    ) {
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson_occurrence (
                    id, recurring_lesson_id, lesson_date, status, changed_start_time,
                    created_at, updated_at
                ) VALUES (
                    ?, ?, CAST(? AS DATE), ?, CAST(? AS TIME),
                    '2026-08-30 00:00:00', '2026-08-30 00:00:00'
                )
                """, id, lessonId, lessonDate, status, changedStartTime);
    }

    private int tableCount(JdbcTemplate jdbcTemplate, String tableName) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name = ?
                """, Integer.class, tableName);
    }
}
