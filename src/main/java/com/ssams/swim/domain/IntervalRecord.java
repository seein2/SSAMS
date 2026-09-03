package com.ssams.swim.domain;

import com.ssams.global.jpa.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDate;
import java.util.Objects;

@Entity
@Table(name = "interval_record", indexes = {
        @Index(name = "idx_interval_record_child_date_id", columnList = "child_id, performed_on, id"),
        @Index(name = "idx_interval_record_date_id", columnList = "performed_on, id")
})
public class IntervalRecord extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "child_id", nullable = false, updatable = false)
    private long childId;

    @Column(name = "performed_on", nullable = false)
    private LocalDate performedOn;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private IntervalStroke stroke;

    @Column(name = "distance_m", nullable = false)
    private int distanceM;

    @Column(name = "target_interval_ms", nullable = false)
    private int targetIntervalMs;

    @Column(name = "planned_repetitions", nullable = false)
    private int plannedRepetitions;

    @Column(name = "created_by", nullable = false, updatable = false)
    private long createdBy;

    @Version
    @Column(nullable = false)
    private long version;

    protected IntervalRecord() {
    }

    public static IntervalRecord create(long childId, LocalDate performedOn, IntervalStroke stroke,
                                        int distanceM, int targetIntervalMs, int plannedRepetitions,
                                        long createdBy) {
        if (childId <= 0 || createdBy <= 0) {
            throw new IllegalArgumentException("invalid interval record reference");
        }
        IntervalRecord record = new IntervalRecord();
        record.childId = childId;
        record.createdBy = createdBy;
        record.update(performedOn, stroke, distanceM, targetIntervalMs, plannedRepetitions);
        return record;
    }

    public void update(LocalDate performedOn, IntervalStroke stroke, int distanceM,
                       int targetIntervalMs, int plannedRepetitions) {
        Objects.requireNonNull(performedOn, "performedOn must not be null");
        Objects.requireNonNull(stroke, "stroke must not be null");
        if (performedOn.isBefore(LocalDate.of(1000, 1, 1))
                || performedOn.isAfter(LocalDate.of(9999, 12, 31))
                || !supportsDistance(distanceM) || !supportsTargetInterval(targetIntervalMs)
                || plannedRepetitions <= 0) {
            throw new IllegalArgumentException("invalid interval record values");
        }
        this.performedOn = performedOn;
        this.stroke = stroke;
        this.distanceM = distanceM;
        this.targetIntervalMs = targetIntervalMs;
        this.plannedRepetitions = plannedRepetitions;
    }

    public static boolean supportsDistance(int distanceM) {
        return distanceM == 25 || distanceM == 50 || distanceM == 100 || distanceM == 200;
    }

    public static boolean supportsTargetInterval(int targetIntervalMs) {
        return targetIntervalMs > 0 && targetIntervalMs % 1_000 == 0;
    }

    public Long getId() { return id; }
    public long getChildId() { return childId; }
    public LocalDate getPerformedOn() { return performedOn; }
    public IntervalStroke getStroke() { return stroke; }
    public int getDistanceM() { return distanceM; }
    public int getTargetIntervalMs() { return targetIntervalMs; }
    public int getPlannedRepetitions() { return plannedRepetitions; }
    public long getCreatedBy() { return createdBy; }
    public long getVersion() { return version; }
}
