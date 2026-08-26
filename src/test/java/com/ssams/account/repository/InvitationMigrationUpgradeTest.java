package com.ssams.account.repository;

import org.flywaydb.core.Flyway;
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
class InvitationMigrationUpgradeTest {

    private static final long LEGACY_PARENT_ID = 1001L;

    @Container
    static final MySQLContainer MYSQL =
            new MySQLContainer(DockerImageName.parse("mysql:8.4.11"));

    @Test
    void v2ClearsCredentialsFromLegacyInvitedParent() {
        DataSource dataSource = new DriverManagerDataSource(
                MYSQL.getJdbcUrl(),
                MYSQL.getUsername(),
                MYSQL.getPassword()
        );

        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .target("1")
                .load()
                .migrate();

        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.update("""
                INSERT INTO app_user (
                    id, role, login_id, password_hash, name,
                    preferred_lang, status, created_at, updated_at
                )
                VALUES (
                    ?, 'PARENT', ?, ?, ?,
                    'ko', 'INVITED', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """,
                LEGACY_PARENT_ID,
                "legacy-parent",
                "legacy-password-hash",
                "Legacy Parent"
        );

        assertThat(readCredentials(jdbcTemplate))
                .isEqualTo(new CredentialRow(
                        "legacy-parent",
                        "legacy-password-hash"
                ));

        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate();

        assertThat(readCredentials(jdbcTemplate))
                .isEqualTo(new CredentialRow(null, null));
    }

    private CredentialRow readCredentials(JdbcTemplate jdbcTemplate) {
        return jdbcTemplate.queryForObject(
                """
                SELECT login_id, password_hash
                FROM app_user
                WHERE id = ?
                """,
                (resultSet, rowNumber) -> new CredentialRow(
                        resultSet.getString("login_id"),
                        resultSet.getString("password_hash")
                ),
                LEGACY_PARENT_ID
        );
    }

    private record CredentialRow(String loginId, String passwordHash) {
    }
}
