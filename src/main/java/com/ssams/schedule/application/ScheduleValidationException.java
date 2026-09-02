package com.ssams.schedule.application;

import java.time.LocalDate;
import java.util.Objects;

public final class ScheduleValidationException extends RuntimeException {

    private final Reason reason;
    private final LocalDate conflictDate;

    public ScheduleValidationException(Reason reason) {
        this(reason, null);
    }

    public ScheduleValidationException(Reason reason, LocalDate conflictDate) {
        super(message(reason, conflictDate));
        this.reason = Objects.requireNonNull(reason, "reason must not be null");
        this.conflictDate = conflictDate;
    }

    public Reason getReason() {
        return reason;
    }

    public LocalDate getConflictDate() {
        return conflictDate;
    }

    private static String message(Reason reason, LocalDate conflictDate) {
        String reasonName = Objects.requireNonNull(reason, "reason must not be null").name();
        return conflictDate == null ? reasonName : reasonName + ": " + conflictDate;
    }

    public enum Reason {
        INVALID_RULE,
        DUPLICATE_LESSON_SLOT,
        CHILD_NOT_ACTIVE,
        PARTICIPATION_OUTSIDE_RULE,
        PARTICIPATION_OVERLAP,
        PARTICIPATION_ALREADY_ENDED,
        PARTICIPATION_NOT_STARTED,
        PARTICIPATION_NOT_PLANNED,
        ENDED_RULE,
        INVALID_LESSON_START_DATE,
        INVALID_LESSON_END_DATE,
        PARTICIPATION_CONFLICTS_WITH_LESSON_END,
        OCCURRENCE_CONFLICTS_WITH_LESSON_END,
        INVALID_OCCURRENCE,
        INVALID_EVENT,
        EVENT_NOT_IN_FUTURE,
        INVALID_EVENT_TARGETS,
        EVENT_ALREADY_STARTED,
        CLOSURE_CONFIRMATION_REQUIRED,
        INVALID_DATE,
        INVALID_NAME,
        INVALID_RANGE,
        INVALID_YEAR,
        DUPLICATE_CUSTOM_DATE,
        INVALID_ATTENDANCE,
        ATTENDANCE_FUTURE_DATE,
        ATTENDANCE_NOT_AVAILABLE,
        ATTENDANCE_ROSTER_MISMATCH,
        ATTENDANCE_STALE,
        ATTENDANCE_EXISTS
    }
}
