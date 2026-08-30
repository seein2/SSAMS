package com.ssams.schedule.application;

import com.ssams.schedule.domain.HolidaySyncState.FailureCode;

import java.util.Objects;

public final class OfficialHolidaySyncException extends RuntimeException {

    private final FailureCode failureCode;

    public OfficialHolidaySyncException(FailureCode failureCode) {
        super(Objects.requireNonNull(failureCode, "failureCode must not be null").name());
        this.failureCode = failureCode;
    }

    public FailureCode getFailureCode() {
        return failureCode;
    }
}
