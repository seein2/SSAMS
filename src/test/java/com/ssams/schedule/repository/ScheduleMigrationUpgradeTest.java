package com.ssams.schedule.repository;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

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

        // then: 최신 V7과 반복 수업·일정·휴관일 및 슬롯 충돌 가드가 모두 생성
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("7");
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

        // when: 같은 스키마를 최신 V7로 업그레이드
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

        // when: 데이터가 있는 스키마를 최신 V7로 업그레이드하고 일정과 대상을 저장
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
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("7");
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

        // when: 기존 데이터가 있는 스키마를 최신 V7로 업그레이드
        Flyway flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load();
        flyway.migrate();

        // then: 유형은 제목으로 변환되고 나머지 일정·대상·감사 이력은 그대로 보존
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("7");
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
