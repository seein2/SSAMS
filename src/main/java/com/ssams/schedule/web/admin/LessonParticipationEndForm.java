package com.ssams.schedule.web.admin;

import jakarta.validation.constraints.NotNull;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

public final class LessonParticipationEndForm {

    @NotNull(message = "{validation.schedule.participationEnd.required}")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate lastLessonDate;

    public LocalDate getLastLessonDate() {
        return lastLessonDate;
    }

    public void setLastLessonDate(LocalDate lastLessonDate) {
        this.lastLessonDate = lastLessonDate;
    }

    @Override
    public String toString() {
        return "LessonParticipationEndForm{period=[REDACTED]}";
    }
}
