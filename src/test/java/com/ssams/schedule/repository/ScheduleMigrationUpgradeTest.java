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

        // then: V3와 세 일정 테이블이 모두 생성
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("3");
        assertThat(tableCount(jdbcTemplate, "recurring_lesson")).isEqualTo(1);
        assertThat(tableCount(jdbcTemplate, "recurring_lesson_weekday")).isEqualTo(1);
        assertThat(tableCount(jdbcTemplate, "recurring_lesson_participation")).isEqualTo(1);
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

        // when: 같은 스키마를 최신 V3로 업그레이드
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

    private int tableCount(JdbcTemplate jdbcTemplate, String tableName) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name = ?
                """, Integer.class, tableName);
    }
}
