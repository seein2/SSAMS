package com.ssams.swim.application;

public class SwimRecordValidationException extends RuntimeException {

    private final Reason reason;
    private final Integer entryIndex;

    public SwimRecordValidationException(Reason reason) {
        this(reason, null);
    }

    public SwimRecordValidationException(Reason reason, Integer entryIndex) {
        super("invalid swim record request");
        this.reason = reason;
        this.entryIndex = entryIndex;
    }

    public Reason getReason() { return reason; }
    public Integer getEntryIndex() { return entryIndex; }

    public enum Reason {
        INVALID_INPUT,
        INVALID_RECORD,
        INVALID_STUDENT,
        INACTIVE_CHILD,
        STALE_RECORD,
        FUTURE_DATE,
        SUBMISSION_CONFLICT
    }
}
