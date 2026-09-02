package com.ssams.schedule.web.attendance;

import com.ssams.schedule.application.AttendanceState;
import com.ssams.schedule.application.RecurringLessonAttendanceCommand;
import com.ssams.schedule.application.RecurringLessonAttendanceService.AttendanceRegister;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

public class RecurringLessonAttendanceForm {

    @NotNull
    @PositiveOrZero
    private Long expectedRevision;

    @NotNull
    private List<@NotNull @Valid Entry> entries = new ArrayList<>();

    public static RecurringLessonAttendanceForm from(AttendanceRegister register) {
        RecurringLessonAttendanceForm form = new RecurringLessonAttendanceForm();
        form.expectedRevision = register.attendanceRevision();
        form.entries = register.students().stream()
                .map(student -> new Entry(student.childId(), student.state()))
                .collect(Collectors.toCollection(ArrayList::new));
        return form;
    }

    public RecurringLessonAttendanceCommand toCommand() {
        return new RecurringLessonAttendanceCommand(entries.stream()
                .map(entry -> new RecurringLessonAttendanceCommand.Entry(
                        entry.childId,
                        entry.state
                ))
                .toList());
    }

    public Long getExpectedRevision() {
        return expectedRevision;
    }

    public void setExpectedRevision(Long expectedRevision) {
        this.expectedRevision = expectedRevision;
    }

    public List<Entry> getEntries() {
        return entries;
    }

    public void setEntries(List<Entry> entries) {
        this.entries = entries;
    }

    public static class Entry {

        @Positive
        private long childId;

        @NotNull
        private AttendanceState state;

        public Entry() {
        }

        private Entry(long childId, AttendanceState state) {
            this.childId = childId;
            this.state = state;
        }

        public long getChildId() {
            return childId;
        }

        public void setChildId(long childId) {
            this.childId = childId;
        }

        public AttendanceState getState() {
            return state;
        }

        public void setState(AttendanceState state) {
            this.state = state;
        }
    }
}
