package com.ssams.swim.web;

import com.ssams.swim.application.IntervalRecordService;
import com.ssams.swim.domain.IntervalStroke;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class IntervalRecordForm {

    @NotNull(message = "{validation.interval.performedOn.required}")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate performedOn;
    @NotNull(message = "{validation.interval.stroke.required}")
    private IntervalStroke stroke;
    @NotNull(message = "{validation.swim.distance.required}")
    @Positive(message = "{validation.swim.distance.required}")
    private Integer distanceM;
    private String targetInterval;
    @NotNull(message = "{validation.interval.repetitions.required}")
    @Positive(message = "{validation.interval.repetitions.required}")
    private Integer plannedRepetitions;

    public LocalDate getPerformedOn() { return performedOn; }
    public void setPerformedOn(LocalDate performedOn) { this.performedOn = performedOn; }
    public IntervalStroke getStroke() { return stroke; }
    public void setStroke(IntervalStroke stroke) { this.stroke = stroke; }
    public Integer getDistanceM() { return distanceM; }
    public void setDistanceM(Integer distanceM) { this.distanceM = distanceM; }
    public String getTargetInterval() { return targetInterval; }
    public void setTargetInterval(String targetInterval) { this.targetInterval = targetInterval; }
    public Integer getPlannedRepetitions() { return plannedRepetitions; }
    public void setPlannedRepetitions(Integer plannedRepetitions) { this.plannedRepetitions = plannedRepetitions; }

    @Override
    public String toString() { return "IntervalRecordForm{records=[REDACTED]}"; }

    public static class Batch extends IntervalRecordForm {
        @NotBlank(message = "{validation.interval.submission.required}")
        @Pattern(regexp = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}",
                message = "{validation.interval.submission.required}")
        private String submissionToken;
        @NotNull(message = "{validation.interval.students.required}")
        @Size(min = 1, max = 10_000, message = "{validation.interval.students.required}")
        private List<@NotNull @Positive Long> childIds = new ArrayList<>();

        public static Batch create(LocalDate today) {
            Batch form = new Batch();
            form.submissionToken = UUID.randomUUID().toString();
            form.setPerformedOn(today);
            form.setStroke(IntervalStroke.FREESTYLE_KICK);
            form.setDistanceM(50);
            return form;
        }

        public IntervalRecordService.BatchCommand toCommand() {
            return new IntervalRecordService.BatchCommand(submissionToken, getPerformedOn(), getStroke(),
                    getDistanceM(), IntervalRecordTime.parse(getTargetInterval()), getPlannedRepetitions(), childIds);
        }

        public String getSubmissionToken() { return submissionToken; }
        public void setSubmissionToken(String submissionToken) { this.submissionToken = submissionToken; }
        public List<Long> getChildIds() { return childIds; }
        public void setChildIds(List<Long> childIds) { this.childIds = childIds; }
    }

    public static class Edit extends IntervalRecordForm {
        @Positive(message = "{validation.interval.record.required}") private long childId;
        @NotNull(message = "{validation.interval.record.required}")
        @PositiveOrZero(message = "{validation.interval.record.required}") private Long expectedVersion;

        public static Edit from(IntervalRecordService.RecordDetail record) {
            Edit form = new Edit();
            form.childId = record.childId();
            form.expectedVersion = record.version();
            form.setPerformedOn(record.performedOn());
            form.setStroke(record.stroke());
            form.setDistanceM(record.distanceM());
            form.setTargetInterval(IntervalRecordTime.format(record.targetIntervalMs()));
            form.setPlannedRepetitions(record.plannedRepetitions());
            return form;
        }

        public IntervalRecordService.UpdateCommand toCommand() {
            return new IntervalRecordService.UpdateCommand(childId, expectedVersion, getPerformedOn(), getStroke(),
                    getDistanceM(), IntervalRecordTime.parse(getTargetInterval()), getPlannedRepetitions());
        }

        public long getChildId() { return childId; }
        public void setChildId(long childId) { this.childId = childId; }
        public Long getExpectedVersion() { return expectedVersion; }
        public void setExpectedVersion(Long expectedVersion) { this.expectedVersion = expectedVersion; }
    }

    public static class Delete {
        @Positive(message = "{validation.interval.record.required}") private long childId;
        @NotNull(message = "{validation.interval.record.required}")
        @PositiveOrZero(message = "{validation.interval.record.required}") private Long expectedVersion;

        public Delete() { }
        Delete(long childId, Long expectedVersion) {
            this.childId = childId;
            this.expectedVersion = expectedVersion;
        }
        public long getChildId() { return childId; }
        public void setChildId(long childId) { this.childId = childId; }
        public Long getExpectedVersion() { return expectedVersion; }
        public void setExpectedVersion(Long expectedVersion) { this.expectedVersion = expectedVersion; }
        @Override
        public String toString() { return "IntervalDeleteForm{record=[REDACTED]}"; }
    }
}
