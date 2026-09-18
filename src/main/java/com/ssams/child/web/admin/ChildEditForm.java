package com.ssams.child.web.admin;

import com.ssams.child.application.ChildManagementService;
import com.ssams.child.application.ChildUpdateCommand;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class ChildEditForm {

    @NotBlank(message = "{validation.childUpdate.name.required}")
    @Size(max = 100, message = "{validation.childUpdate.name.max}")
    private String name;

    @NotNull(message = "{validation.childUpdate.status.required}")
    private ChildStatus status;

    @NotNull(message = "{validation.childUpdate.swimLevel.required}")
    private SwimLevel swimLevel;

    @Size(max = 1000, message = "{validation.childUpdate.healthNote.max}")
    private String healthNote;

    static ChildEditForm from(ChildManagementService.ChildProfile child) {
        ChildEditForm form = new ChildEditForm();
        form.name = child.name();
        form.status = child.status();
        form.swimLevel = child.swimLevel();
        form.healthNote = child.healthNote();
        return form;
    }

    public ChildUpdateCommand toCommand() {
        return new ChildUpdateCommand(name, status, swimLevel, healthNote);
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name == null ? null : name.strip();
    }

    public ChildStatus getStatus() {
        return status;
    }

    public void setStatus(ChildStatus status) {
        this.status = status;
    }

    public SwimLevel getSwimLevel() {
        return swimLevel;
    }

    public void setSwimLevel(SwimLevel swimLevel) {
        this.swimLevel = swimLevel;
    }

    public String getHealthNote() {
        return healthNote;
    }

    public void setHealthNote(String healthNote) {
        this.healthNote = healthNote;
    }

    @Override
    public String toString() {
        return "ChildEditForm{name=[REDACTED], status=" + status
                + ", healthNote=[REDACTED], swimLevel=" + swimLevel + '}';
    }
}
