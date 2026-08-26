package com.ssams.child.web.admin;

import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.application.ChildRegistrationCommand;
import com.ssams.child.application.RepresentativeParentMode;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public final class ChildRegistrationForm {

    @NotBlank(message = "학생 이름을 입력해 주세요.")
    @Size(max = 100, message = "학생 이름은 100자 이하로 입력해 주세요.")
    private String childName;

    @NotNull(message = "학생 상태를 선택해 주세요.")
    private ChildStatus childStatus = ChildStatus.ACTIVE;

    @NotNull(message = "현재 수영 단계를 선택해 주세요.")
    private SwimLevel swimLevel = SwimLevel.UNASSESSED;

    @NotNull(message = "대표 학부모 지정 방식을 선택해 주세요.")
    private RepresentativeParentMode parentMode;

    private String submissionToken;

    @Positive(message = "대표 학부모를 다시 선택해 주세요.")
    private Long existingParentId;

    @Size(max = 100, message = "학부모 이름은 100자 이하로 입력해 주세요.")
    private String newParentName;

    @Size(max = 30, message = "전화번호는 30자 이하로 입력해 주세요.")
    private String newParentPhone;

    @Size(max = 254, message = "이메일은 254자 이하로 입력해 주세요.")
    @Email(message = "이메일 형식을 확인해 주세요.")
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

    public RepresentativeParentMode getParentMode() {
        return parentMode;
    }

    public void setParentMode(RepresentativeParentMode parentMode) {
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

    @AssertTrue(message = "기존 학부모 선택과 새 학부모 입력 중 한 가지만 완료해 주세요.")
    public boolean isParentSelectionValid() {
        if (parentMode == null) {
            return true;
        }

        boolean hasExistingParent = existingParentId != null;
        boolean hasNewParentInput = hasText(newParentName)
                || hasText(newParentPhone)
                || hasText(newParentEmail);

        if (parentMode == RepresentativeParentMode.EXISTING) {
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
