package com.ssams.child.web.admin;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

public final class ChildLessonAssignmentForm {

    @NotNull(message = "{validation.childLesson.lesson.required}")
    @Positive(message = "{validation.childLesson.lesson.required}")
    private Long lessonId;

    @NotNull(message = "{validation.schedule.participationStart.required}")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate startDate;

    public Long getLessonId() {
        return lessonId;
    }

    public void setLessonId(Long lessonId) {
        this.lessonId = lessonId;
    }

    public LocalDate getStartDate() {
        return startDate;
    }

    public void setStartDate(LocalDate startDate) {
        this.startDate = startDate;
    }

    @Override
    public String toString() {
        return "ChildLessonAssignmentForm{lesson=[REDACTED], period=[REDACTED]}";
    }
}
