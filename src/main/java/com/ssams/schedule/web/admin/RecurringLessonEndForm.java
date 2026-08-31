package com.ssams.schedule.web.admin;

import jakarta.validation.constraints.NotNull;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

public final class RecurringLessonEndForm {

    @NotNull(message = "{validation.schedule.lessonEnd.required}")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate lastOperationDate;

    public LocalDate getLastOperationDate() {
        return lastOperationDate;
    }

    public void setLastOperationDate(LocalDate lastOperationDate) {
        this.lastOperationDate = lastOperationDate;
    }
}
