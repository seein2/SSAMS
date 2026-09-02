package com.ssams.schedule.application;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public record RecurringLessonAttendanceCommand(List<Entry> entries) {

    public RecurringLessonAttendanceCommand {
        entries = entries == null
                ? null
                : Collections.unmodifiableList(new ArrayList<>(entries));
    }

    @Override
    public String toString() {
        return "RecurringLessonAttendanceCommand{entries=[REDACTED]}";
    }

    public record Entry(long childId, AttendanceState state) {

        @Override
        public String toString() {
            return "Entry{child=[REDACTED], state=" + state + '}';
        }
    }
}
