package com.ssams.schedule.repository;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class ScheduleMigrationUpgradeTest {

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
    void emptyDatabaseMigratesThroughScheduleSchema() {
        // given: 어떤 애플리케이션 테이블도 없는 빈 MySQL 스키마

        // when: 전체 Flyway 마이그레이션을 최신 버전까지 실행
        Flyway flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load();
        flyway.migrate();

        // then: 최신 V8과 반복 수업·일정·휴관일 및 슬롯 충돌 가드가 모두 생성
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("8");
        assertThat(tableCount(jdbcTemplate, "recurring_lesson")).isEqualTo(1);
        assertThat(tableCount(jdbcTemplate, "recurring_lesson_weekday")).isEqualTo(1);
        assertThat(tableCount(jdbcTemplate, "recurring_lesson_participation")).isEqualTo(1);
        assertThat(tableCount(jdbcTemplate, "recurring_lesson_conflict_guard")).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT guard_id FROM recurring_lesson_conflict_guard",
                Integer.class
        )).isEqualTo(1);
        assertThat(tableCount(jdbcTemplate, "schedule_event")).isEqualTo(1);
        assertThat(tableCount(jdbcTemplate, "schedule_event_target")).isEqualTo(1);
    }

    @Test
    void v2DatabaseUpgradesWithoutChangingExistingChildData() {
        // given: V2까지 적용되고 기존 학부모·학생 데이터가 저장된 스키마
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .target("2")
                .load()
                .migrate();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.update("""
                INSERT INTO app_user (
                    id, role, login_id, password_hash, name,
                    preferred_lang, status, created_at, updated_at
                ) VALUES (
                    2001, 'PARENT', 'existing-parent', '{noop}password', '기존 학부모',
                    'ko', 'ACTIVE', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """);
        jdbcTemplate.update("""
                INSERT INTO child (
                    id, parent_id, name, swim_level, status, created_at, updated_at
                ) VALUES (
                    3001, 2001, '기존 학생', 'UNASSESSED', 'ACTIVE',
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """);

        // when: 같은 스키마를 최신 V8로 업그레이드
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate();

        // then: 기존 학생은 그대로 남고 새 일정 테이블을 사용할 수 있음
        assertThat(jdbcTemplate.queryForObject(
                "SELECT name FROM child WHERE id = 3001",
                String.class
        )).isEqualTo("기존 학생");
        assertThat(jdbcTemplate.update("""
                INSERT INTO recurring_lesson (
                    start_date, end_date, start_time, created_at, updated_at
                ) VALUES (
                    '2026-09-01', NULL, '17:00:00', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """)).isEqualTo(1);
    }

    @Test
    void v3DatabaseUpgradesWithoutChangingExistingScheduleData() {
        // given: V3까지 적용되고 반복수업·참여 이력이 저장된 기존 스키마
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .target("3")
                .load()
                .migrate();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.update("""
                INSERT INTO app_user (
                    id, role, login_id, password_hash, name,
                    preferred_lang, status, created_at, updated_at
                ) VALUES (
                    2101, 'PARENT', 'schedule-parent', '{noop}password', '일정 학부모',
                    'ko', 'ACTIVE', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """);
        jdbcTemplate.update("""
                INSERT INTO child (
                    id, parent_id, name, swim_level, status, created_at, updated_at
                ) VALUES (
                    3101, 2101, '일정 학생', 'UNASSESSED', 'ACTIVE',
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson (
                    id, start_date, end_date, start_time, created_at, updated_at
                ) VALUES (
                    4101, '2026-09-01', NULL, '17:00:00',
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson_weekday (recurring_lesson_id, weekday)
                VALUES (4101, 'TUESDAY')
                """);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson_participation (
                    id, recurring_lesson_id, child_id, start_date, end_date,
                    created_at, updated_at
                ) VALUES (
                    5101, 4101, 3101, '2026-09-01', NULL,
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """);

        // when: 데이터가 있는 스키마를 최신 V8로 업그레이드하고 일정과 대상을 저장
        Flyway flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load();
        flyway.migrate();
        jdbcTemplate.update("""
                INSERT INTO schedule_event (
                    id, title, target_scope, start_at, status,
                    created_at, updated_at
                ) VALUES (
                    6101, '기존 데이터 보존 확인', 'SELECTED',
                    '2026-09-15 08:00:00', 'ACTIVE',
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """);
        jdbcTemplate.update("""
                INSERT INTO schedule_event_target (event_id, child_id)
                VALUES (6101, 3101)
                """);

        // then: V3 데이터가 그대로 남고 최신 일정·대상 관계를 사용할 수 있음
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("8");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT weekday FROM recurring_lesson_weekday WHERE recurring_lesson_id = 4101",
                String.class
        )).isEqualTo("TUESDAY");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT child_id FROM recurring_lesson_participation WHERE id = 5101",
                Long.class
        )).isEqualTo(3101L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT child_id FROM schedule_event_target WHERE event_id = 6101",
                Long.class
        )).isEqualTo(3101L);
    }

    @Test
    void v4DatabaseConvertsEventTypesWithoutChangingExistingEventHistory() {
        // given: V4 스키마에 세 유형의 일정과 선택 대상·감사 시각 이력이 저장됨
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .target("4")
                .load()
                .migrate();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.update("""
                INSERT INTO app_user (
                    id, role, login_id, password_hash, name,
                    preferred_lang, status, created_at, updated_at
                ) VALUES (
                    2201, 'PARENT', 'v4-parent', '{noop}password', 'V4 학부모',
                    'ko', 'ACTIVE', '2026-08-01 08:00:00', '2026-08-02 08:00:00'
                )
                """);
        jdbcTemplate.update("""
                INSERT INTO child (
                    id, parent_id, name, swim_level, status, created_at, updated_at
                ) VALUES (
                    3201, 2201, 'V4 학생', 'UNASSESSED', 'ACTIVE',
                    '2026-08-01 09:00:00', '2026-08-02 09:00:00'
                )
                """);
        jdbcTemplate.update("""
                INSERT INTO schedule_event (
                    id, version, event_type, title, target_scope, start_at, status,
                    created_at, updated_at
                ) VALUES
                    (6201, 2, 'COMPETITION', NULL, 'ALL',
                     '2026-09-15 08:00:00.123456', 'ACTIVE',
                     '2026-08-01 10:01:02.123456', '2026-08-02 10:01:02.123456'),
                    (6202, 3, 'MAKEUP', NULL, 'ALL',
                     '2026-09-16 09:00:00.234567', 'HIDDEN',
                     '2026-08-03 11:02:03.234567', '2026-08-04 11:02:03.234567'),
                    (6203, 4, 'OTHER', '기존 기타 일정', 'SELECTED',
                     '2026-09-17 10:00:00.345678', 'ACTIVE',
                     '2026-08-05 12:03:04.345678', '2026-08-06 12:03:04.345678')
                """);
        jdbcTemplate.update("""
                INSERT INTO schedule_event_target (event_id, child_id)
                VALUES (6203, 3201)
                """);

        // when: 기존 데이터가 있는 스키마를 최신 V8로 업그레이드
        Flyway flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load();
        flyway.migrate();

        // then: 유형은 제목으로 변환되고 나머지 일정·대상·감사 이력은 그대로 보존
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("8");
        assertThat(jdbcTemplate.query("""
                SELECT id, version, title, target_scope, start_at, status,
                       created_at, updated_at
                FROM schedule_event
                ORDER BY id
                """, (resultSet, rowNumber) -> new MigratedEvent(
                resultSet.getLong("id"),
                resultSet.getLong("version"),
                resultSet.getString("title"),
                resultSet.getString("target_scope"),
                resultSet.getObject("start_at", LocalDateTime.class),
                resultSet.getString("status"),
                resultSet.getObject("created_at", LocalDateTime.class),
                resultSet.getObject("updated_at", LocalDateTime.class)
        ))).isEqualTo(List.of(
                new MigratedEvent(
                        6201L,
                        2L,
                        "대회",
                        "ALL",
                        LocalDateTime.parse("2026-09-15T08:00:00.123456"),
                        "ACTIVE",
                        LocalDateTime.parse("2026-08-01T10:01:02.123456"),
                        LocalDateTime.parse("2026-08-02T10:01:02.123456")
                ),
                new MigratedEvent(
                        6202L,
                        3L,
                        "보충수업",
                        "ALL",
                        LocalDateTime.parse("2026-09-16T09:00:00.234567"),
                        "HIDDEN",
                        LocalDateTime.parse("2026-08-03T11:02:03.234567"),
                        LocalDateTime.parse("2026-08-04T11:02:03.234567")
                ),
                new MigratedEvent(
                        6203L,
                        4L,
                        "기존 기타 일정",
                        "SELECTED",
                        LocalDateTime.parse("2026-09-17T10:00:00.345678"),
                        "ACTIVE",
                        LocalDateTime.parse("2026-08-05T12:03:04.345678"),
                        LocalDateTime.parse("2026-08-06T12:03:04.345678")
                )
        ));
        assertThat(columnCount(jdbcTemplate, "schedule_event", "event_type")).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT child_id FROM schedule_event_target WHERE event_id = 6203",
                Long.class
        )).isEqualTo(3201L);
    }

    @Test
    void v7DatabaseRemovesSuccessorMetadataWithoutLosingScheduleHistory() {
        // given: V7 스키마에 과거 후속 계보·이력과 미래·오늘 종료 수업이 저장됨
        migrateToV7();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        LocalDate kstToday = databaseKstToday(jdbcTemplate);
        LocalDate predecessorStart = kstToday.minusMonths(3);
        LocalDate predecessorEnd = kstToday.minusMonths(2);
        LocalDate successorStart = predecessorEnd.plusDays(1);
        LocalDate successorEnd = kstToday.minusDays(1);
        LocalDate futureEnd = kstToday.plusMonths(1);
        jdbcTemplate.update("""
                INSERT INTO app_user (
                    id, role, login_id, password_hash, name,
                    preferred_lang, status, created_at, updated_at
                ) VALUES (
                    2301, 'PARENT', 'v7-parent', '{noop}password', 'V7 학부모',
                    'ko', 'ACTIVE', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """);
        jdbcTemplate.update("""
                INSERT INTO child (
                    id, parent_id, name, swim_level, status, created_at, updated_at
                ) VALUES (
                    3301, 2301, 'V7 학생', 'UNASSESSED', 'ACTIVE',
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson (
                    id, start_date, end_date, start_time, successor_id,
                    created_at, updated_at
                ) VALUES (
                    4302, CAST(? AS DATE), CAST(? AS DATE), '18:00:00', NULL,
                    '2026-08-01 00:00:00', '2026-08-01 00:00:00'
                )
                """, successorStart, successorEnd);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson (
                    id, start_date, end_date, start_time, successor_id,
                    created_at, updated_at
                ) VALUES (
                    4301, CAST(? AS DATE), CAST(? AS DATE), '17:00:00', 4302,
                    '2026-08-01 00:00:00', '2026-08-02 00:00:00'
                )
                """, predecessorStart, predecessorEnd);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson (
                    id, start_date, end_date, start_time, successor_id,
                    created_at, updated_at
                ) VALUES
                    (4303, CAST(? AS DATE), CAST(? AS DATE), '19:00:00', NULL,
                     '2026-08-01 00:00:00', '2026-08-01 00:00:00'),
                    (4304, CAST(? AS DATE), CAST(? AS DATE), '20:00:00', NULL,
                     '2026-08-01 00:00:00', '2026-08-01 00:00:00')
                """,
                kstToday.minusMonths(1),
                futureEnd,
                kstToday.minusMonths(1),
                kstToday);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson_weekday (recurring_lesson_id, weekday)
                VALUES
                    (4301, 'MONDAY'),
                    (4302, 'TUESDAY'),
                    (4303, 'WEDNESDAY'),
                    (4304, 'THURSDAY')
                """);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson_participation (
                    id, recurring_lesson_id, child_id, start_date, end_date,
                    created_at, updated_at
                ) VALUES (
                    5301, 4301, 3301, CAST(? AS DATE), CAST(? AS DATE),
                    '2026-08-01 00:00:00', '2026-08-02 00:00:00'
                )
                """, predecessorStart, predecessorEnd);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson_occurrence (
                    id, version, recurring_lesson_id, lesson_date, status,
                    changed_start_time, created_at, updated_at
                ) VALUES (
                    6301, 0, 4301, CAST(? AS DATE), 'CANCELLED', NULL,
                    '2026-08-01 00:00:00', '2026-08-02 00:00:00'
                )
                """, predecessorStart.plusDays(1));

        // when: 같은 데이터베이스를 후속 규칙 계보가 제거된 최신 V8로 업그레이드
        Flyway flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load();
        flyway.migrate();

        // then: 이력과 오늘 종료는 보존하고 미래 종료만 열며 successor 메타데이터를 제거함
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("8");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM recurring_lesson WHERE id BETWEEN 4301 AND 4304",
                Long.class
        )).isEqualTo(4L);
        assertThat(jdbcTemplate.queryForList("""
                SELECT CONCAT(recurring_lesson_id, ':', weekday)
                FROM recurring_lesson_weekday
                WHERE recurring_lesson_id IN (4301, 4302)
                ORDER BY recurring_lesson_id
                """, String.class)).containsExactly("4301:MONDAY", "4302:TUESDAY");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT end_date FROM recurring_lesson WHERE id = 4301",
                java.sql.Date.class
        ).toLocalDate()).isEqualTo(predecessorEnd);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT end_date FROM recurring_lesson WHERE id = 4302",
                java.sql.Date.class
        ).toLocalDate()).isEqualTo(successorEnd);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT end_date FROM recurring_lesson WHERE id = 4303",
                java.sql.Date.class
        )).isNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT end_date FROM recurring_lesson WHERE id = 4304",
                java.sql.Date.class
        ).toLocalDate()).isEqualTo(kstToday);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT child_id FROM recurring_lesson_participation WHERE id = 5301",
                Long.class
        )).isEqualTo(3301L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM recurring_lesson_occurrence WHERE id = 6301",
                String.class
        )).isEqualTo("CANCELLED");
        assertThat(columnCount(jdbcTemplate, "recurring_lesson", "successor_id")).isZero();
        assertThat(constraintCount(
                jdbcTemplate,
                "recurring_lesson",
                "fk_recurring_lesson_successor"
        )).isZero();
        assertThat(indexCount(
                jdbcTemplate,
                "recurring_lesson",
                "uk_recurring_lesson_successor"
        )).isZero();
    }

    @Test
    void v7DatabaseWithFutureLessonStartFailsBeforeAnyV8Mutation() {
        // given: V7 스키마에 미래 시작 수업과 미래 종료가 예약된 기존 수업이 함께 저장됨
        migrateToV7();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        LocalDate kstToday = databaseKstToday(jdbcTemplate);
        LocalDate futureEnd = kstToday.plusMonths(1);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson (
                    id, start_date, end_date, start_time, successor_id,
                    created_at, updated_at
                ) VALUES
                    (4401, CAST(? AS DATE), CAST(? AS DATE), '17:00:00', NULL,
                     UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)),
                    (4402, CAST(? AS DATE), NULL, '18:00:00', NULL,
                     UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """,
                kstToday.minusMonths(1),
                futureEnd,
                kstToday.plusDays(1));

        // when: 미래 시작 의미를 자동 변경할 수 있는 V8 업그레이드를 실행
        // then: named CHECK가 UPDATE·DDL 전에 중단하고 미래 종료와 successor 스키마를 유지함
        assertThatThrownBy(() -> latestFlyway().migrate())
                .isInstanceOf(FlywayException.class)
                .hasStackTraceContaining("chk_recurring_lesson_v8_migration_safe");
        assertThat(latestSuccessfulVersion(jdbcTemplate)).isEqualTo(7);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT end_date FROM recurring_lesson WHERE id = 4401",
                java.sql.Date.class
        ).toLocalDate()).isEqualTo(futureEnd);
        assertV7SuccessorSchemaRemains(jdbcTemplate);
    }

    @Test
    void v7DatabaseWithUnfinishedSuccessorChainFailsBeforeAnyV8Ddl() {
        // given: 모든 시작일은 오늘 이하이나 이전 규칙이 오늘까지 유효한 V7 successor 계보
        migrateToV7();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        LocalDate kstToday = databaseKstToday(jdbcTemplate);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson (
                    id, start_date, end_date, start_time, successor_id,
                    created_at, updated_at
                ) VALUES (
                    4502, CAST(? AS DATE), NULL, '18:00:00', NULL,
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """, kstToday.minusDays(1));
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson (
                    id, start_date, end_date, start_time, successor_id,
                    created_at, updated_at
                ) VALUES (
                    4501, CAST(? AS DATE), CAST(? AS DATE), '17:00:00', 4502,
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """, kstToday.minusMonths(1), kstToday);

        // when: 아직 포함 경계가 끝나지 않은 계보의 successor 컬럼 제거를 실행
        // then: named CHECK가 DDL 전에 중단하고 연결값·FK·유일 인덱스를 그대로 유지함
        assertThatThrownBy(() -> latestFlyway().migrate())
                .isInstanceOf(FlywayException.class)
                .hasStackTraceContaining("chk_recurring_lesson_v8_migration_safe");
        assertThat(latestSuccessfulVersion(jdbcTemplate)).isEqualTo(7);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT successor_id FROM recurring_lesson WHERE id = 4501",
                Long.class
        )).isEqualTo(4502L);
        assertV7SuccessorSchemaRemains(jdbcTemplate);
    }

    private void migrateToV7() {
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .target("7")
                .load()
                .migrate();
    }

    private Flyway latestFlyway() {
        return Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load();
    }

    private LocalDate databaseKstToday(JdbcTemplate jdbcTemplate) {
        return jdbcTemplate.queryForObject(
                "SELECT DATE(DATE_ADD(UTC_TIMESTAMP(), INTERVAL 9 HOUR))",
                java.sql.Date.class
        ).toLocalDate();
    }

    private int latestSuccessfulVersion(JdbcTemplate jdbcTemplate) {
        return jdbcTemplate.queryForObject("""
                SELECT MAX(CAST(version AS UNSIGNED))
                FROM flyway_schema_history
                WHERE success = 1
                """, Integer.class);
    }

    private void assertV7SuccessorSchemaRemains(JdbcTemplate jdbcTemplate) {
        assertThat(columnCount(jdbcTemplate, "recurring_lesson", "successor_id")).isOne();
        assertThat(constraintCount(
                jdbcTemplate,
                "recurring_lesson",
                "fk_recurring_lesson_successor"
        )).isOne();
        assertThat(indexCount(
                jdbcTemplate,
                "recurring_lesson",
                "uk_recurring_lesson_successor"
        )).isOne();
    }

    private int tableCount(JdbcTemplate jdbcTemplate, String tableName) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name = ?
                """, Integer.class, tableName);
    }

    private int columnCount(
            JdbcTemplate jdbcTemplate,
            String tableName,
            String columnName
    ) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name = ?
                  AND column_name = ?
                """, Integer.class, tableName, columnName);
    }

    private int constraintCount(
            JdbcTemplate jdbcTemplate,
            String tableName,
            String constraintName
    ) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM information_schema.table_constraints
                WHERE constraint_schema = DATABASE()
                  AND table_name = ?
                  AND constraint_name = ?
                """, Integer.class, tableName, constraintName);
    }

    private int indexCount(
            JdbcTemplate jdbcTemplate,
            String tableName,
            String indexName
    ) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(DISTINCT index_name)
                FROM information_schema.statistics
                WHERE table_schema = DATABASE()
                  AND table_name = ?
                  AND index_name = ?
                """, Integer.class, tableName, indexName);
    }

    private record MigratedEvent(
            long id,
            long version,
            String title,
            String targetScope,
            LocalDateTime startAt,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {
    }
}
