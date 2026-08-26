package com.ssams.child.application;

import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;

public record ChildRegistrationCommand(
        String childName,
        ChildStatus childStatus,
        SwimLevel swimLevel,
        RepresentativeParentMode parentMode,
        Long existingParentId,
        String newParentName,
        String newParentPhone,
        String newParentEmail
) {
    @Override
    public String toString() {
        return "ChildRegistrationCommand{personalData=[REDACTED], parentMode=" + parentMode
                + ", existingParentId=" + existingParentId + '}';
    }
}
