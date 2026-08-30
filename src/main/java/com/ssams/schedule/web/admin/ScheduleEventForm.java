package com.ssams.schedule.web.admin;

import com.ssams.schedule.application.ScheduleEventCommand;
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

public final class ScheduleEventForm {

    @NotBlank(message = "{validation.scheduleEvent.title.required}")
    @Size(max = 100, message = "{validation.scheduleEvent.title.size}")
    private String title;

    @NotNull(message = "{validation.scheduleEvent.eventDate.required}")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate eventDate;

    @NotNull(message = "{validation.scheduleEvent.startTime.required}")
    @DateTimeFormat(iso = DateTimeFormat.ISO.TIME)
    private LocalTime startTime;

    @NotNull(message = "{validation.scheduleEvent.targetScope.required}")
    private ScheduleEvent.TargetScope targetScope;

    private List<@NotNull(message = "{validation.scheduleEvent.target.invalid}")
            @Positive(message = "{validation.scheduleEvent.target.invalid}") Long>
            selectedChildIds = new ArrayList<>();

    private boolean closureConfirmed;

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate closureConfirmedDate;

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title == null ? null : title.strip();
    }

    public LocalDate getEventDate() {
        return eventDate;
    }

    public void setEventDate(LocalDate eventDate) {
        this.eventDate = eventDate;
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
                normalizedTitle(),
                eventDate,
                startTime,
                targetScope,
                selectedChildIds == null ? List.of() : List.copyOf(selectedChildIds),
                closureConfirmed,
                closureConfirmedDate
        );
    }

    @Override
    public String toString() {
        return "ScheduleEventForm{title=[REDACTED], dateTime=[REDACTED], targetScope="
                + targetScope
                + ", selectedChildren=[REDACTED]}";
    }

    private String normalizedTitle() {
        if (title == null || title.isBlank()) {
            return null;
        }
        return title.strip();
    }
}
