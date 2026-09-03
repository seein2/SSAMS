package com.ssams.swim.web;

import com.ssams.swim.application.SwimRecordService;
import com.ssams.swim.domain.SwimStroke;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

public class SwimRecordBatchForm {

    @NotNull(message = "{validation.swim.measuredOn.required}")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate measuredOn;

    @NotNull(message = "{validation.swim.stroke.required}")
    private SwimStroke stroke;

    @NotNull(message = "{validation.swim.distance.required}")
    @Positive(message = "{validation.swim.distance.required}")
    private Integer distanceM;

    @NotNull
    @Size(max = 10_000)
    private List<@NotNull @Valid Entry> entries = new ArrayList<>();

    public static SwimRecordBatchForm from(SwimRecordService.Register register) {
        SwimRecordBatchForm form = new SwimRecordBatchForm();
        form.measuredOn = register.measuredOn();
        form.stroke = register.stroke();
        form.distanceM = register.distanceM();
        for (var row : register.students()) {
            Entry entry = new Entry();
            entry.childId = row.childId();
            entry.recordId = row.recordId();
            entry.expectedVersion = row.version();
            entry.time = SwimRecordTime.format(row.elapsedMs());
            form.entries.add(entry);
        }
        return form;
    }

    public SwimRecordService.BatchCommand toCommand() {
        return new SwimRecordService.BatchCommand(measuredOn, stroke, distanceM,
                entries.stream().map(entry -> new SwimRecordService.Entry(
                        entry.childId, entry.recordId, entry.expectedVersion,
                        SwimRecordTime.parse(entry.time))).toList());
    }

    public LocalDate getMeasuredOn() { return measuredOn; }
    public void setMeasuredOn(LocalDate measuredOn) { this.measuredOn = measuredOn; }
    public SwimStroke getStroke() { return stroke; }
    public void setStroke(SwimStroke stroke) { this.stroke = stroke; }
    public Integer getDistanceM() { return distanceM; }
    public void setDistanceM(Integer distanceM) { this.distanceM = distanceM; }
    public List<Entry> getEntries() { return entries; }
    public void setEntries(List<Entry> entries) { this.entries = entries; }

    @Override
    public String toString() { return "SwimRecordBatchForm{records=[REDACTED]}"; }

    public static class Entry {

        @Positive
        private long childId;

        @Positive
        private Long recordId;

        @PositiveOrZero
        private Long expectedVersion;

        private String time;

        public long getChildId() { return childId; }
        public void setChildId(long childId) { this.childId = childId; }
        public Long getRecordId() { return recordId; }
        public void setRecordId(Long recordId) { this.recordId = recordId; }
        public Long getExpectedVersion() { return expectedVersion; }
        public void setExpectedVersion(Long expectedVersion) { this.expectedVersion = expectedVersion; }
        public String getTime() { return time; }
        public void setTime(String time) { this.time = time; }

        @Override
        public String toString() { return "Entry{record=[REDACTED]}"; }
    }
}
