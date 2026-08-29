package com.ssams.schedule.web.admin;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

public final class LessonParticipationStartForm {

    @NotNull(message = "{validation.schedule.child.required}")
    @Positive(message = "{validation.schedule.child.required}")
    private Long childId;

    @NotNull(message = "{validation.schedule.participationStart.required}")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate startDate;

    public Long getChildId() {
        return childId;
    }

    public void setChildId(Long childId) {
        this.childId = childId;
    }

    public LocalDate getStartDate() {
        return startDate;
    }

    public void setStartDate(LocalDate startDate) {
        this.startDate = startDate;
    }

    @Override
    public String toString() {
        return "LessonParticipationStartForm{child=[REDACTED], period=[REDACTED]}";
    }
}
