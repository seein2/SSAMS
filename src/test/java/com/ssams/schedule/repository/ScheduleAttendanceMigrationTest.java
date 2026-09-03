package com.ssams.schedule.repository;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class ScheduleAttendanceMigrationTest {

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
    void v6UpgradePreservesExistingOccurrenceAndInitializesAttendanceRevision() {
        // given: V5 스키마에 실제 시간 변경 회차와 연결된 기존 수업·학생 데이터
        migrateToV5();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        insertExistingFixture(jdbcTemplate);

        // when: 기존 데이터가 있는 스키마를 V6으로 마이그레이션
        v6Flyway().migrate();

        // then: 기존 회차를 보존하고 revision 0과 빈 출석 테이블을 안전하게 추가
        assertThat(v6Flyway().info().current().getVersion().getVersion()).isEqualTo("6");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT attendance_revision
                FROM recurring_lesson_occurrence
                WHERE id = 1
                """, Long.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status
                FROM recurring_lesson_occurrence
                WHERE id = 1
                """, String.class)).isEqualTo("TIME_CHANGED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM recurring_lesson_attendance",
                Long.class
        )).isZero();
    }

    @Test
    void v6ConstraintsAllowOneSupportedStatusPerOccurrenceAndChild() {
        // given: V6까지 적용하고 실제 회차·학생 FK를 준비한 데이터베이스
        v6Flyway().migrate();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        insertExistingFixture(jdbcTemplate);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson_attendance (
                    id, recurring_lesson_occurrence_id, child_id, status,
                    created_at, updated_at
                ) VALUES (1, 1, 1, 'PRESENT', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """);

        // when: 같은 회차·학생 중복, 미지원 상태와 음수 revision을 각각 저장
        Throwable duplicate = org.assertj.core.api.Assertions.catchThrowable(() ->
                jdbcTemplate.update("""
                        INSERT INTO recurring_lesson_attendance (
                            recurring_lesson_occurrence_id, child_id, status,
                            created_at, updated_at
                        ) VALUES (1, 1, 'ABSENT', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                        """));
        Throwable invalidStatus = org.assertj.core.api.Assertions.catchThrowable(() ->
                jdbcTemplate.update("""
                        UPDATE recurring_lesson_attendance
                        SET status = 'LATE'
                        WHERE id = 1
                        """));
        Throwable negativeRevision = org.assertj.core.api.Assertions.catchThrowable(() ->
                jdbcTemplate.update("""
                        UPDATE recurring_lesson_occurrence
                        SET attendance_revision = -1
                        WHERE id = 1
                        """));

        // then: UNIQUE와 두 CHECK가 잘못된 저장을 모두 데이터베이스에서 거부
        assertThat(duplicate).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(invalidStatus).isInstanceOf(RuntimeException.class)
                .hasMessageContaining("chk_recurring_lesson_attendance_status");
        assertThat(negativeRevision).isInstanceOf(RuntimeException.class)
                .hasMessageContaining("chk_recurring_lesson_occurrence_attendance_revision");
    }

    @Test
    void v6ForeignKeysAndLookupIndexUseTheExactAttendanceContract() {
        // given: V6까지 적용된 빈 스키마
        v6Flyway().migrate();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);

        // when: 출석 테이블의 FK와 인덱스 메타데이터를 조회
        // then: occurrence·child RESTRICT FK와 child 범위 조회 인덱스를 정확히 보유
        assertThat(jdbcTemplate.queryForList("""
                SELECT constraint_name
                FROM information_schema.referential_constraints
                WHERE constraint_schema = DATABASE()
                  AND table_name = 'recurring_lesson_attendance'
                  AND delete_rule = 'RESTRICT'
                ORDER BY constraint_name
                """, String.class)).containsExactly(
                "fk_recurring_lesson_attendance_child",
                "fk_recurring_lesson_attendance_occurrence"
        );
        assertThat(jdbcTemplate.queryForList("""
                SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',')
                FROM information_schema.statistics
                WHERE table_schema = DATABASE()
                  AND table_name = 'recurring_lesson_attendance'
                  AND index_name = 'idx_recurring_lesson_attendance_child_occurrence'
                GROUP BY index_name
                """, String.class)).containsExactly(
                "child_id,recurring_lesson_occurrence_id,id"
        );
    }

    private void migrateToV5() {
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .target("5")
                .load()
                .migrate();
    }

    private Flyway v6Flyway() {
        return Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .target("6")
                .load();
    }

    private static void insertExistingFixture(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.update("""
                INSERT INTO app_user (
                    id, role, login_id, password_hash, name, preferred_lang, status,
                    created_at, updated_at
                ) VALUES (
                    1, 'PARENT', 'migration-parent', '{noop}password', '기존 학부모',
                    'ko', 'ACTIVE', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """);
        jdbcTemplate.update("""
                INSERT INTO child (
                    id, parent_id, name, swim_level, status, created_at, updated_at
                ) VALUES (
                    1, 1, '기존 학생', 'UNASSESSED', 'ACTIVE',
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson (
                    id, start_date, start_time, created_at, updated_at
                ) VALUES (
                    1, '2026-09-01', '17:00:00', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson_weekday (recurring_lesson_id, weekday)
                VALUES (1, 'THURSDAY')
                """);
        jdbcTemplate.update("""
                INSERT INTO recurring_lesson_occurrence (
                    id, recurring_lesson_id, lesson_date, status, changed_start_time,
                    created_at, updated_at
                ) VALUES (
                    1, 1, '2026-09-10', 'TIME_CHANGED', '18:30:00',
                    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """);
    }
}
