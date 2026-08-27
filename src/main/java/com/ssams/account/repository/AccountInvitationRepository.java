package com.ssams.account.repository;

import com.ssams.account.domain.AccountInvitation;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface AccountInvitationRepository extends JpaRepository<AccountInvitation, Long> {

    @Query("""
            SELECT invitation.id AS invitationId, invitation.user.id AS userId
            FROM AccountInvitation invitation
            WHERE invitation.tokenHash = :tokenHash
            """)
    Optional<InvitationReference> findReferenceByTokenHash(@Param("tokenHash") String tokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT invitation FROM AccountInvitation invitation WHERE invitation.id = :invitationId")
    Optional<AccountInvitation> findByIdForUpdate(@Param("invitationId") Long invitationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT invitation
            FROM AccountInvitation invitation
            WHERE invitation.user.id = :userId
              AND invitation.acceptedAt IS NULL
              AND invitation.revokedAt IS NULL
            ORDER BY invitation.id
            """)
    List<AccountInvitation> findAllOpenByUserIdForUpdate(@Param("userId") Long userId);

    interface InvitationReference {

        Long getInvitationId();

        Long getUserId();
    }
}
