package com.ssams.schedule.web.admin;

import com.ssams.schedule.application.ScheduleEventCommand;
import com.ssams.schedule.application.ScheduleEventService;
import com.ssams.schedule.domain.ScheduleEvent;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

public class ScheduleEventForm {

    @NotBlank(message = "{validation.scheduleEvent.title.required}")
    @Size(max = 100, message = "{validation.scheduleEvent.title.size}")
    private String title;

    @NotNull(message = "{validation.scheduleEvent.startTime.required}")
    @DateTimeFormat(iso = DateTimeFormat.ISO.TIME)
    private LocalTime startTime;

    @NotNull(message = "{validation.scheduleEvent.targetScope.required}")
    private ScheduleEvent.TargetScope targetScope;

    private List<@NotNull(message = "{validation.scheduleEvent.target.invalid}")
            @Positive(message = "{validation.scheduleEvent.target.invalid}") Long>
            selectedChildIds = new ArrayList<>();

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title == null ? null : title.strip();
    }

    public LocalTime getStartTime() {
        return startTime;
    }

    public void setStartTime(LocalTime startTime) {
        this.startTime = startTime;
    }

    public ScheduleEvent.TargetScope getTargetScope() {
        return targetScope;
    }

    public void setTargetScope(ScheduleEvent.TargetScope targetScope) {
        this.targetScope = targetScope;
    }

    public List<Long> getSelectedChildIds() {
        return selectedChildIds;
    }

    public void setSelectedChildIds(List<Long> selectedChildIds) {
        this.selectedChildIds = selectedChildIds == null
                ? new ArrayList<>()
                : new ArrayList<>(selectedChildIds);
    }

    @Override
    public String toString() {
        return "ScheduleEventForm{title=[REDACTED], dateTime=[REDACTED], targetScope="
                + targetScope
                + ", selectedChildren=[REDACTED]}";
    }

    public static class Create extends ScheduleEventForm {

        @NotBlank(message = "{validation.scheduleEvent.eventDates.required}")
        @Size(max = 1200, message = "{validation.scheduleEvent.eventDates.size}")
        private String eventDates;

        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        private List<LocalDate> closureConfirmedDates = new ArrayList<>();

        public static Create create(LocalDate date) {
            Create form = new Create();
            form.eventDates = date == null ? "" : date.toString();
            form.setTargetScope(ScheduleEvent.TargetScope.ALL);
            return form;
        }

        List<LocalDate> parseEventDates() {
            if (eventDates == null || eventDates.isBlank()) {
                return List.of();
            }
            if (eventDates.length() > 1200) {
                throw new IllegalArgumentException("Too many event dates");
            }
            TreeSet<LocalDate> dates = new TreeSet<>();
            for (String value : eventDates.split(",", -1)) {
                String dateValue = value.strip();
                if (!dateValue.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                    throw new IllegalArgumentException("Invalid event date");
                }
                LocalDate date = LocalDate.parse(dateValue);
                if (date.getYear() < 1000) {
                    throw new IllegalArgumentException("Invalid event date");
                }
                dates.add(date);
            }
            return List.copyOf(dates);
        }

        public ScheduleEventService.CreateCommand toCommand() {
            return new ScheduleEventService.CreateCommand(
                    getTitle(), parseEventDates(), getStartTime(),
                    getTargetScope(), getSelectedChildIds(), closureConfirmedDates
            );
        }

        public String getEventDates() {
            return eventDates;
        }

        public void setEventDates(String eventDates) {
            this.eventDates = eventDates;
        }

        public List<LocalDate> getClosureConfirmedDates() {
            return closureConfirmedDates;
        }

        public void setClosureConfirmedDates(List<LocalDate> closureConfirmedDates) {
            this.closureConfirmedDates = closureConfirmedDates == null
                    ? new ArrayList<>() : new ArrayList<>(closureConfirmedDates);
        }
    }

    public static class Edit extends ScheduleEventForm {

        @NotNull(message = "{validation.scheduleEvent.eventDate.required}")
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        private LocalDate eventDate;

        private boolean closureConfirmed;

        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        private LocalDate closureConfirmedDate;

        public LocalDate getEventDate() {
            return eventDate;
        }

        public void setEventDate(LocalDate eventDate) {
            this.eventDate = eventDate;
        }

        public boolean isClosureConfirmed() {
            return closureConfirmed;
        }

        public void setClosureConfirmed(boolean closureConfirmed) {
            this.closureConfirmed = closureConfirmed;
        }

        public LocalDate getClosureConfirmedDate() {
            return closureConfirmedDate;
        }

        public void setClosureConfirmedDate(LocalDate closureConfirmedDate) {
            this.closureConfirmedDate = closureConfirmedDate;
        }

        public ScheduleEventCommand toCommand() {
            return new ScheduleEventCommand(
                    getTitle(),
                    getEventDate(),
                    getStartTime(),
                    getTargetScope(),
                    getSelectedChildIds(),
                    closureConfirmed,
                    closureConfirmedDate
            );
        }

    }
}
