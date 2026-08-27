package com.ssams.account.application;

import java.io.Serial;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 초대 코드 검증과 계정 설정 사이에서 서버 세션에만 보관하는 단기 진행 권한이다.
 * 원문 초대 코드와 토큰 해시는 포함하지 않는다.
 */
public final class InvitationCompletionGrant implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String flowId;
    private final Long invitationId;
    private final Long parentId;
    private final LocalDateTime validUntil;

    InvitationCompletionGrant(
            String flowId,
            Long invitationId,
            Long parentId,
            LocalDateTime validUntil
    ) {
        this.flowId = Objects.requireNonNull(flowId, "flowId must not be null");
        this.invitationId = Objects.requireNonNull(invitationId, "invitationId must not be null");
        this.parentId = Objects.requireNonNull(parentId, "parentId must not be null");
        this.validUntil = Objects.requireNonNull(validUntil, "validUntil must not be null");
    }

    public String getFlowId() {
        return flowId;
    }

    public LocalDateTime getValidUntil() {
        return validUntil;
    }

    Long invitationId() {
        return invitationId;
    }

    Long parentId() {
        return parentId;
    }

    boolean matchesFlowId(String submittedFlowId) {
        if (submittedFlowId == null || submittedFlowId.length() != flowId.length()) {
            return false;
        }
        return MessageDigest.isEqual(
                flowId.getBytes(StandardCharsets.UTF_8),
                submittedFlowId.getBytes(StandardCharsets.UTF_8)
        );
    }

    boolean isUsableAt(LocalDateTime now) {
        return Objects.requireNonNull(now, "now must not be null").isBefore(validUntil);
    }

    @Override
    public String toString() {
        return "InvitationCompletionGrant{flowId=[REDACTED], invitationId=[REDACTED], "
                + "parentId=[REDACTED], validUntil=[REDACTED]}";
    }
}
