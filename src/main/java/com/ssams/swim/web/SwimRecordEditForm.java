package com.ssams.swim.web;

import com.ssams.swim.application.SwimRecordService;
import com.ssams.swim.domain.SwimStroke;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

public class SwimRecordEditForm {

    @Positive
    private long childId;

    @NotNull
    @PositiveOrZero
    private Long expectedVersion;

    @NotNull(message = "{validation.swim.measuredOn.required}")
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate measuredOn;

    @NotNull(message = "{validation.swim.stroke.required}")
    private SwimStroke stroke;

    @NotNull(message = "{validation.swim.distance.required}")
    @Positive(message = "{validation.swim.distance.required}")
    private Integer distanceM;

    @NotBlank(message = "{validation.swim.time.required}")
    private String time;

    public static SwimRecordEditForm from(SwimRecordService.RecordDetail record) {
        SwimRecordEditForm form = new SwimRecordEditForm();
        form.childId = record.childId();
        form.expectedVersion = record.version();
        form.measuredOn = record.measuredOn();
        form.stroke = record.stroke();
        form.distanceM = record.distanceM();
        form.time = SwimRecordTime.format(record.elapsedMs());
        return form;
    }

    public SwimRecordService.UpdateCommand toCommand() {
        return new SwimRecordService.UpdateCommand(childId, expectedVersion, measuredOn,
                stroke, distanceM, SwimRecordTime.parse(time));
    }

    public long getChildId() { return childId; }
    public void setChildId(long childId) { this.childId = childId; }
    public Long getExpectedVersion() { return expectedVersion; }
    public void setExpectedVersion(Long expectedVersion) { this.expectedVersion = expectedVersion; }
    public LocalDate getMeasuredOn() { return measuredOn; }
    public void setMeasuredOn(LocalDate measuredOn) { this.measuredOn = measuredOn; }
    public SwimStroke getStroke() { return stroke; }
    public void setStroke(SwimStroke stroke) { this.stroke = stroke; }
    public Integer getDistanceM() { return distanceM; }
    public void setDistanceM(Integer distanceM) { this.distanceM = distanceM; }
    public String getTime() { return time; }
    public void setTime(String time) { this.time = time; }

    @Override
    public String toString() { return "SwimRecordEditForm{record=[REDACTED]}"; }
}
