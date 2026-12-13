package com.ssams.swim.web;

import com.ssams.swim.application.SwimRecordGraphService.MainEntry;

import java.time.LocalDate;
import java.util.List;

public record SwimRecordSummary(LocalDate date, String time, Integer difference, String differenceSeconds) {

    public static SwimRecordSummary latest(List<MainEntry> entries) {
        if (entries.isEmpty()) {
            return null;
        }
        MainEntry previous = entries.size() > 1 ? entries.get(entries.size() - 2) : null;
        return from(entries.getLast(), previous);
    }

    public static SwimRecordSummary from(MainEntry entry, MainEntry previous) {
        Integer difference = previous == null ? null : entry.elapsedMs() - previous.elapsedMs();
        return new SwimRecordSummary(entry.measuredOn(), SwimRecordTime.format(entry.elapsedMs()), difference,
                difference == null ? null : SwimRecordTime.formatSeconds(Math.abs(difference)));
    }

    @Override
    public String toString() {
        return "SwimRecordSummary{record=[REDACTED]}";
    }
}
