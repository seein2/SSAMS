package com.ssams.child.application;

import com.ssams.account.application.IssuedInvitation;

import java.util.Objects;

public final class ChildRegistrationResult {

    private final Long childId;
    private final String childName;
    private final Long parentId;
    private final String parentName;
    private final IssuedInvitation issuedInvitation;

    ChildRegistrationResult(
            Long childId,
            String childName,
            Long parentId,
            String parentName,
            IssuedInvitation issuedInvitation
    ) {
        this.childId = Objects.requireNonNull(childId, "childId must not be null");
        this.childName = Objects.requireNonNull(childName, "childName must not be null");
        this.parentId = Objects.requireNonNull(parentId, "parentId must not be null");
        this.parentName = Objects.requireNonNull(parentName, "parentName must not be null");
        this.issuedInvitation = issuedInvitation;
    }

    public Long getChildId() {
        return childId;
    }

    public String getChildName() {
        return childName;
    }

    public Long getParentId() {
        return parentId;
    }

    public String getParentName() {
        return parentName;
    }

    public boolean isInvitationIssued() {
        return issuedInvitation != null;
    }

    public IssuedInvitation getIssuedInvitation() {
        return issuedInvitation;
    }

    @Override
    public String toString() {
        return "ChildRegistrationResult{childId=" + childId
                + ", parentId=" + parentId
                + ", invitation=" + (issuedInvitation == null ? "none" : "[REDACTED]")
                + '}';
    }
}
