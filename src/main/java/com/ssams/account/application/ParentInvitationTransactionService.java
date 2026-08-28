package com.ssams.account.application;

import com.ssams.account.domain.AccountInvitation;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

@Service
class ParentInvitationTransactionService {

    private final AppUserRepository appUserRepository;
    private final AccountInvitationRepository invitationRepository;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    ParentInvitationTransactionService(
            AppUserRepository appUserRepository,
            AccountInvitationRepository invitationRepository,
            PasswordEncoder passwordEncoder,
            Clock clock
    ) {
        this.appUserRepository = appUserRepository;
        this.invitationRepository = invitationRepository;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    @Transactional
    IssuanceReceipt createInvitedParentAndIssue(
            String name,
            String phone,
            String email,
            String tokenHash,
            Duration invitationTtl
    ) {
        LocalDateTime issuedAt = now();
        AppUser parent = appUserRepository.save(
                AppUser.createInvitedParent(name, phone, email)
        );
        AccountInvitation invitation = AccountInvitation.issue(
                parent,
                tokenHash,
                issuedAt.plus(invitationTtl),
                issuedAt
        );
        invitationRepository.saveAndFlush(invitation);

        return new IssuanceReceipt(parent.getId(), invitation.getExpiresAt());
    }

    @Transactional
    IssuanceReceipt reissueInvitation(
            Long parentId,
            String tokenHash,
            Duration invitationTtl
    ) {
        AppUser parent = lockInvitedParent(parentId);

        List<AccountInvitation> openInvitations =
                invitationRepository.findAllOpenByUserIdForUpdate(parent.getId());
        LocalDateTime issuedAt = now();
        openInvitations.forEach(invitation -> invitation.revoke(issuedAt));

        AccountInvitation invitation = AccountInvitation.issue(
                parent,
                tokenHash,
                issuedAt.plus(invitationTtl),
                issuedAt
        );
        invitationRepository.saveAndFlush(invitation);

        return new IssuanceReceipt(parent.getId(), invitation.getExpiresAt());
    }

    @Transactional
    void revokeInvitations(Long parentId) {
        AppUser parent = lockInvitedParent(parentId);
        List<AccountInvitation> openInvitations =
                invitationRepository.findAllOpenByUserIdForUpdate(parent.getId());
        LocalDateTime revokedAt = now();
        openInvitations
                .forEach(invitation -> invitation.revoke(revokedAt));
        invitationRepository.flush();
    }

    @Transactional(readOnly = true)
    VerificationReceipt verifyInvitation(String tokenHash, Duration completionGrantTtl) {
        AccountInvitationRepository.InvitationReference reference = invitationRepository
                .findReferenceByTokenHash(tokenHash)
                .orElseThrow(InvalidInvitationException::new);
        AppUser parent = appUserRepository.findById(reference.getUserId())
                .orElseThrow(InvalidInvitationException::new);
        AccountInvitation invitation = invitationRepository.findById(reference.getInvitationId())
                .orElseThrow(InvalidInvitationException::new);
        LocalDateTime verifiedAt = now();

        if (!Objects.equals(invitation.getUserId(), parent.getId())
                || !parent.isInvitedParent()
                || !invitation.isUsableAt(verifiedAt)) {
            throw new InvalidInvitationException();
        }

        LocalDateTime grantValidUntil = verifiedAt.plus(completionGrantTtl);
        if (invitation.getExpiresAt().isBefore(grantValidUntil)) {
            grantValidUntil = invitation.getExpiresAt();
        }

        return new VerificationReceipt(
                invitation.getId(),
                parent.getId(),
                grantValidUntil
        );
    }

    @Transactional
    void completeInvitation(
            Long parentId,
            Long invitationId,
            LocalDateTime grantValidUntil,
            String loginId,
            String rawPassword,
            String preferredLanguage
    ) {
        // 모든 기존 계정의 초대 변경은 app_user -> account_invitation 순서로 잠근다.
        if (parentId == null || invitationId == null || grantValidUntil == null) {
            throw new InvalidInvitationException();
        }
        AppUser parent = appUserRepository.findByIdForUpdate(parentId)
                .orElseThrow(InvalidInvitationException::new);
        AccountInvitation invitation = invitationRepository
                .findByIdForUpdate(invitationId)
                .orElseThrow(InvalidInvitationException::new);
        LocalDateTime completedAt = now();

        if (!completedAt.isBefore(grantValidUntil)
                || !Objects.equals(invitation.getUserId(), parent.getId())
                || !parent.isInvitedParent()
                || !invitation.isUsableAt(completedAt)) {
            throw new InvalidInvitationException();
        }
        if (appUserRepository.existsByLoginId(loginId)) {
            throw new LoginIdUnavailableException();
        }

        // 평문 비밀번호 인코딩은 이 트랜잭션 서비스 한 곳에서만 수행한다.
        String encodedPassword = passwordEncoder.encode(rawPassword);
        parent.completeInvitation(loginId, encodedPassword);
        if (preferredLanguage != null) {
            parent.changePreferredLanguage(preferredLanguage);
        }
        invitation.accept(completedAt);

        // DB UNIQUE를 같은 트랜잭션 안에서 확인한다. 예외는 외부 facade에서 번역한다.
        invitationRepository.flush();
    }

    private AppUser lockInvitedParent(Long parentId) {
        AppUser parent = appUserRepository.findByIdForUpdate(parentId)
                .orElseThrow(InvalidInvitationTargetException::new);
        if (!parent.isInvitedParent()) {
            throw new InvalidInvitationTargetException();
        }
        return parent;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    record IssuanceReceipt(Long parentId, LocalDateTime expiresAt) {
    }

    record VerificationReceipt(Long invitationId, Long parentId, LocalDateTime validUntil) {
    }
}
