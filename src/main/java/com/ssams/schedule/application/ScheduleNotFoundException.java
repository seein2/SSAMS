package com.ssams.schedule.application;

public final class ScheduleNotFoundException extends RuntimeException {

    public ScheduleNotFoundException() {
        super("schedule resource not found");
    }
}
