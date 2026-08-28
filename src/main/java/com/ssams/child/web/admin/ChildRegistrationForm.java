package com.ssams.child.web.admin;

import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.application.ChildRegistrationCommand;
import com.ssams.child.application.ParentSelectionMode;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public final class ChildRegistrationForm {

    @NotBlank(message = "{validation.childRegistration.childName.required}")
    @Size(max = 100, message = "{validation.childRegistration.childName.max}")
    private String childName;

    @NotNull(message = "{validation.childRegistration.childStatus.required}")
    private ChildStatus childStatus = ChildStatus.ACTIVE;

    @NotNull(message = "{validation.childRegistration.swimLevel.required}")
    private SwimLevel swimLevel = SwimLevel.UNASSESSED;

    @NotNull(message = "{validation.childRegistration.parentMode.required}")
    private ParentSelectionMode parentMode;

    private String submissionToken;

    @Positive(message = "{validation.childRegistration.existingParentId.positive}")
    private Long existingParentId;

    @Size(max = 100, message = "{validation.childRegistration.newParentName.max}")
    private String newParentName;

    @Size(max = 30, message = "{validation.childRegistration.newParentPhone.max}")
    private String newParentPhone;

    @Size(max = 254, message = "{validation.childRegistration.newParentEmail.max}")
    @Email(message = "{validation.childRegistration.newParentEmail.format}")
    private String newParentEmail;

    public String getChildName() {
        return childName;
    }

    public void setChildName(String childName) {
        this.childName = childName;
    }

    public ChildStatus getChildStatus() {
        return childStatus;
    }

    public void setChildStatus(ChildStatus childStatus) {
        this.childStatus = childStatus;
    }

    public SwimLevel getSwimLevel() {
        return swimLevel;
    }

    public void setSwimLevel(SwimLevel swimLevel) {
        this.swimLevel = swimLevel;
    }

    public ParentSelectionMode getParentMode() {
        return parentMode;
    }

    public void setParentMode(ParentSelectionMode parentMode) {
        this.parentMode = parentMode;
    }

    public String getSubmissionToken() {
        return submissionToken;
    }

    public void setSubmissionToken(String submissionToken) {
        this.submissionToken = submissionToken;
    }

    public Long getExistingParentId() {
        return existingParentId;
    }

    public void setExistingParentId(Long existingParentId) {
        this.existingParentId = existingParentId;
    }

    public String getNewParentName() {
        return newParentName;
    }

    public void setNewParentName(String newParentName) {
        this.newParentName = newParentName;
    }

    public String getNewParentPhone() {
        return newParentPhone;
    }

    public void setNewParentPhone(String newParentPhone) {
        this.newParentPhone = newParentPhone;
    }

    public String getNewParentEmail() {
        return newParentEmail;
    }

    public void setNewParentEmail(String newParentEmail) {
        this.newParentEmail = newParentEmail;
    }

    @AssertTrue(message = "{validation.childRegistration.parentSelection.valid}")
    public boolean isParentSelectionValid() {
        if (parentMode == null) {
            return true;
        }

        boolean hasExistingParent = existingParentId != null;
        boolean hasNewParentInput = hasText(newParentName)
                || hasText(newParentPhone)
                || hasText(newParentEmail);

        if (parentMode == ParentSelectionMode.EXISTING) {
            return hasExistingParent && !hasNewParentInput;
        }
        return !hasExistingParent && hasText(newParentName);
    }

    public ChildRegistrationCommand toCommand() {
        return new ChildRegistrationCommand(
                childName,
                childStatus,
                swimLevel,
                parentMode,
                existingParentId,
                newParentName,
                newParentPhone,
                newParentEmail
        );
    }

    @Override
    public String toString() {
        return "ChildRegistrationForm{personalData=[REDACTED], parentMode=" + parentMode
                + ", submissionToken=[REDACTED]}";
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
