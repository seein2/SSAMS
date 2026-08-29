package com.ssams.schedule.application;

import com.ssams.schedule.domain.ScheduleEvent.TargetScope;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public record ScheduleEventCommand(
        String title,
        LocalDate eventDate,
        LocalTime startTime,
        TargetScope targetScope,
        List<Long> selectedChildIds
) {

    public ScheduleEventCommand {
        selectedChildIds = selectedChildIds == null
                ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(selectedChildIds));
    }

    @Override
    public String toString() {
        return "ScheduleEventCommand{title=[REDACTED], eventDate=" + eventDate
                + ", startTime=" + startTime + ", targetScope=" + targetScope
                + ", selectedChildIds=[REDACTED]}";
    }
}
