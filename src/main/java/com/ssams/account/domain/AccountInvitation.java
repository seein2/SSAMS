package com.ssams.account.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.regex.Pattern;

@Entity
@Table(
        name = "account_invitation",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_account_invitation_token_hash",
                columnNames = "token_hash"
        ),
        indexes = @Index(
                name = "idx_account_invitation_user_open",
                columnList = "user_id, accepted_at, revoked_at, id"
        )
)
public class AccountInvitation {

    private static final Pattern SHA_256_HEX = Pattern.compile("[0-9a-f]{64}");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "user_id",
            nullable = false,
            foreignKey = @ForeignKey(name = "fk_account_invitation_user")
    )
    private AppUser user;

    @Column(name = "token_hash", nullable = false, length = 64, columnDefinition = "CHAR(64)")
    private String tokenHash;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "accepted_at")
    private LocalDateTime acceptedAt;

    @Column(name = "revoked_at")
    private LocalDateTime revokedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    protected AccountInvitation() {
    }

    public static AccountInvitation issue(
            AppUser user,
            String tokenHash,
            LocalDateTime expiresAt,
            LocalDateTime createdAt
    ) {
        AppUser invitedParent = Objects.requireNonNull(user, "user must not be null");
        if (!invitedParent.isInvitedParent()) {
            throw new IllegalArgumentException("초대 대기 중인 학부모 계정에만 초대를 발급할 수 있습니다.");
        }

        LocalDateTime issuedAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
        // MySQL DATETIME(6)에 저장할 때 반올림으로 초대 유효 시간이 늘어나지 않게 한다.
        LocalDateTime expiration = Objects.requireNonNull(expiresAt, "expiresAt must not be null")
                .truncatedTo(ChronoUnit.MICROS);
        if (!expiration.isAfter(issuedAt)) {
            throw new IllegalArgumentException("초대 만료 시각은 발급 시각보다 이후여야 합니다.");
        }

        AccountInvitation invitation = new AccountInvitation();
        invitation.user = invitedParent;
        invitation.tokenHash = requireSha256Hex(tokenHash);
        invitation.expiresAt = expiration;
        invitation.createdAt = issuedAt;
        return invitation;
    }

    public boolean isUsableAt(LocalDateTime now) {
        LocalDateTime currentTime = Objects.requireNonNull(now, "now must not be null");
        return acceptedAt == null && revokedAt == null && currentTime.isBefore(expiresAt);
    }

    public void accept(LocalDateTime acceptedAt) {
        LocalDateTime acceptanceTime = requireEventTime(acceptedAt, "acceptedAt");
        if (!isUsableAt(acceptanceTime)) {
            throw new IllegalStateException("사용할 수 없는 초대입니다.");
        }
        this.acceptedAt = acceptanceTime;
    }

    public void revoke(LocalDateTime revokedAt) {
        LocalDateTime revocationTime = requireEventTime(revokedAt, "revokedAt");
        if (acceptedAt != null) {
            throw new IllegalStateException("이미 수락된 초대는 취소할 수 없습니다.");
        }
        if (this.revokedAt == null) {
            this.revokedAt = revocationTime;
        }
    }

    public Long getId() {
        return id;
    }

    public AppUser getUser() {
        return user;
    }

    public Long getUserId() {
        return user.getId();
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public LocalDateTime getExpiresAt() {
        return expiresAt;
    }

    public LocalDateTime getAcceptedAt() {
        return acceptedAt;
    }

    public LocalDateTime getRevokedAt() {
        return revokedAt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    private static String requireSha256Hex(String tokenHash) {
        Objects.requireNonNull(tokenHash, "tokenHash must not be null");
        if (!SHA_256_HEX.matcher(tokenHash).matches()) {
            throw new IllegalArgumentException("tokenHash must be a lowercase SHA-256 hex value");
        }
        return tokenHash;
    }

    private LocalDateTime requireEventTime(LocalDateTime eventTime, String fieldName) {
        LocalDateTime time = Objects.requireNonNull(eventTime, fieldName + " must not be null");
        if (time.isBefore(createdAt)) {
            throw new IllegalArgumentException(fieldName + " must not be before createdAt");
        }
        return time;
    }
}
