package com.ssams.schedule.application;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;

public record RecurringLessonChangeCommand(
        Set<DayOfWeek> weekdays,
        LocalTime startTime,
        LocalDate endDate,
        LocalDate effectiveDate
) {
}
