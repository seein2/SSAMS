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
class IntervalRecordMigrationTest {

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
    void v8UpgradePreservesExistingMainRecordAndAddsEmptyIntervalTables() {
        // given: V7 스키마에 학생과 수정 이력이 있는 메인 수영 기록이 저장된 상태
        flyway("7").migrate();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        insertExistingFixture(jdbcTemplate);

        // when: 운영 데이터 위에 인터벌 기록 V8 마이그레이션을 적용
        flyway("8").migrate();

        // then: 학생·메인 기록·최초 입력자·감사시각은 유지하고 두 독립 테이블만 추가
        assertThat(flyway("8").info().current().getVersion().getVersion()).isEqualTo("8");
        assertThat(jdbcTemplate.queryForObject("SELECT name FROM child WHERE id = 1", String.class))
                .isEqualTo("기존 기록 학생");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT CONCAT_WS('|', id, child_id, measured_on, stroke, distance_m,
                    elapsed_ms, created_by, version,
                    DATE_FORMAT(created_at, '%Y-%m-%d %H:%i:%s.%f'),
                    DATE_FORMAT(updated_at, '%Y-%m-%d %H:%i:%s.%f'))
                FROM swim_record WHERE id = 1
                """, String.class)).isEqualTo(
                "1|1|2026-09-03|FREESTYLE|50|80120|2|3|2026-09-02 16:00:00.123456|2026-09-03 01:00:00.123456");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM swim_record", Long.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM interval_record", Long.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM interval_record_submission", Long.class))
                .isZero();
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
                INSERT INTO app_user (
                    id, role, login_id, password_hash, name, preferred_lang, status, created_at, updated_at
                ) VALUES (2, 'ADMIN', 'existing-admin', '{noop}password', '기존 입력자', 'ko', 'ACTIVE',
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """);
        jdbcTemplate.update("""
                INSERT INTO child (id, parent_id, name, swim_level, status, created_at, updated_at)
                VALUES (1, 1, '기존 기록 학생', 'UNASSESSED', 'ACTIVE', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """);
        jdbcTemplate.update("""
                INSERT INTO swim_record (
                    id, child_id, measured_on, stroke, distance_m, elapsed_ms, created_by,
                    version, created_at, updated_at
                ) VALUES (1, 1, '2026-09-03', 'FREESTYLE', 50, 80120, 2,
                    3, '2026-09-02 16:00:00.123456', '2026-09-03 01:00:00.123456')
                """);
    }
}
