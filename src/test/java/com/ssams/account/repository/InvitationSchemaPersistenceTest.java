package com.ssams.account.repository;

import com.ssams.TestcontainersConfiguration;
import com.ssams.global.config.JpaAuditingConfig;
import com.ssams.account.domain.AccountInvitation;
import com.ssams.account.domain.AppUser;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({
        TestcontainersConfiguration.class,
        JpaAuditingConfig.class
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class InvitationSchemaPersistenceTest {

    private static final String TOKEN_HASH = "a".repeat(64);

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    AccountInvitationRepository invitationRepository;

    @Autowired
    EntityManager entityManager;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void invitedParentAndInvitationPersistWithoutCredentialsOrRawToken() {
        AppUser parent = appUserRepository.save(
                AppUser.createInvitedParent("테스트 학부모", "010-0000-0000", null)
        );
        LocalDateTime issuedAt = LocalDateTime.of(2026, 8, 25, 0, 0);
        AccountInvitation invitation = invitationRepository.save(
                AccountInvitation.issue(parent, TOKEN_HASH, issuedAt.plusHours(72), issuedAt)
        );
        entityManager.flush();
        entityManager.clear();

        CredentialRow credentials = jdbcTemplate.queryForObject(
                "SELECT login_id, password_hash FROM app_user WHERE id = ?",
                (resultSet, rowNumber) -> new CredentialRow(
                        resultSet.getString("login_id"),
                        resultSet.getString("password_hash")
                ),
                parent.getId()
        );
        String storedHash = jdbcTemplate.queryForObject(
                "SELECT token_hash FROM account_invitation WHERE id = ?",
                String.class,
                invitation.getId()
        );

        assertThat(credentials).isNotNull();
        assertThat(credentials.loginId()).isNull();
        assertThat(credentials.passwordHash()).isNull();
        assertThat(storedHash).isEqualTo(TOKEN_HASH);
        assertThat(storedHash).hasSize(64);
    }

    @Test
    void databaseRejectsCredentialsOnInvitedParent() {
        AppUser parent = appUserRepository.saveAndFlush(
                AppUser.createInvitedParent("테스트 학부모", null, null)
        );

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE app_user SET login_id = ?, password_hash = ? WHERE id = ?",
                "legacy-parent",
                "legacy-password-hash",
                parent.getId()
        )).isInstanceOf(DataAccessException.class);
    }

    @Test
    void databaseRejectsMissingCredentialOnActiveAccount() {
        AppUser admin = appUserRepository.saveAndFlush(
                AppUser.createAdmin("schema-admin", "encoded-password", "테스트 관리자")
        );

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE app_user SET password_hash = NULL WHERE id = ?",
                admin.getId()
        )).isInstanceOf(DataAccessException.class);
    }

    @Test
    void databaseRejectsInvitationThatIsBothAcceptedAndRevoked() {
        AppUser parent = appUserRepository.save(
                AppUser.createInvitedParent("테스트 학부모", null, null)
        );
        LocalDateTime issuedAt = LocalDateTime.of(2026, 8, 25, 0, 0);
        AccountInvitation invitation = invitationRepository.saveAndFlush(
                AccountInvitation.issue(parent, TOKEN_HASH, issuedAt.plusHours(72), issuedAt)
        );

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE account_invitation SET accepted_at = ?, revoked_at = ? WHERE id = ?",
                issuedAt.plusMinutes(1),
                issuedAt.plusMinutes(2),
                invitation.getId()
        )).isInstanceOf(DataAccessException.class);
    }

    private record CredentialRow(String loginId, String passwordHash) {
    }
}
