package com.ssams.swim.repository;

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
class SwimRecordMigrationTest {

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.4.11"));

    private DataSource dataSource;

    @BeforeEach
    void cleanSchema() {
        dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(),
                MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(dataSource).cleanDisabled(false).load().clean();
    }

    @Test
    void v7UpgradePreservesExistingChildAndAttendanceData() {
        // given: V6 스키마에서 운영 중인 학생과 실제 수업 출석 한 건
        flyway("6").migrate();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        insertExistingFixture(jdbcTemplate);

        // when: 기존 운영 데이터를 가진 스키마에 기록 기능 V7을 적용
        flyway("7").migrate();

        // then: 기존 학생·출석 데이터를 바꾸지 않고 빈 메인 기록 테이블만 추가
        assertThat(flyway("7").info().current().getVersion().getVersion()).isEqualTo("7");
        assertThat(jdbcTemplate.queryForObject("SELECT name FROM child WHERE id = 1", String.class))
                .isEqualTo("기존 학생");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM recurring_lesson_attendance WHERE id = 1", String.class))
                .isEqualTo("PRESENT");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM swim_record", Long.class)).isZero();
    }

    private Flyway flyway(String version) {
        return Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .target(version).load();
    }

    private static void insertExistingFixture(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.update("""
                INSERT INTO app_user (
                    id, role, name, preferred_lang, status, created_at, updated_at
                ) VALUES (1, 'PARENT', '기존 학부모', 'ko', 'INVITED', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """);
        jdbcTemplate.update("""
                INSERT INTO child (id, parent_id, name, swim_level, status, created_at, updated_at)
                VALUES (1, 1, '기존 학생', 'UNASSESSED', 'ACTIVE', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson (id, start_date, start_time, created_at, updated_at)
                VALUES (1, '2026-09-01', '17:00:00', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson_occurrence (
                    id, recurring_lesson_id, lesson_date, status, created_at, updated_at
                ) VALUES (1, 1, '2026-09-03', 'NORMAL', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson_attendance (
                    id, recurring_lesson_occurrence_id, child_id, status, created_at, updated_at
                ) VALUES (1, 1, 1, 'PRESENT', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """);
    }
}
