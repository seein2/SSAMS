package com.ssams.account.application;

import java.time.LocalDateTime;
import java.util.Objects;

public final class IssuedInvitation {

    private final Long parentId;
    private final String invitationCode;
    private final LocalDateTime expiresAt;

    public IssuedInvitation(Long parentId, String invitationCode, LocalDateTime expiresAt) {
        this.parentId = Objects.requireNonNull(parentId, "parentId must not be null");
        this.invitationCode = Objects.requireNonNull(invitationCode, "invitationCode must not be null");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt must not be null");
    }

    public Long getParentId() {
        return parentId;
    }

    public String getInvitationCode() {
        return invitationCode;
    }

    public LocalDateTime getExpiresAt() {
        return expiresAt;
    }

    @Override
    public String toString() {
        return "IssuedInvitation{parentId=" + parentId
                + ", invitationCode=[REDACTED], expiresAt=" + expiresAt + '}';
    }
}
