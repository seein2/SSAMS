package com.ssams.member.service;

import com.ssams.member.domain.ChildStatus;
import com.ssams.member.domain.SwimLevel;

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
