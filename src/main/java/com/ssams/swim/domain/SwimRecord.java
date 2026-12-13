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
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

@Entity
@Table(name = "swim_record",
        uniqueConstraints = @UniqueConstraint(name = "uk_swim_record_child_date_event",
                columnNames = {"child_id", "measured_on", "stroke", "distance_m"}),
        indexes = {
                @Index(name = "idx_swim_record_child_event_time",
                        columnList = "child_id, stroke, distance_m, elapsed_ms"),
                @Index(name = "idx_swim_record_date_id", columnList = "measured_on, id")
        })
public class SwimRecord extends BaseTimeEntity {

    public static final List<Integer> DISTANCES = List.of(25, 50, 100, 200);

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "child_id", nullable = false, updatable = false)
    private long childId;

    @Column(name = "measured_on", nullable = false)
    private LocalDate measuredOn;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private SwimStroke stroke;

    @Column(name = "distance_m", nullable = false)
    private int distanceM;

    @Column(name = "elapsed_ms", nullable = false)
    private int elapsedMs;

    @Column(name = "created_by", nullable = false, updatable = false)
    private long createdBy;

    @Version
    @Column(nullable = false)
    private long version;

    protected SwimRecord() {
    }

    public static SwimRecord create(long childId, LocalDate measuredOn, SwimStroke stroke,
                                    int distanceM, int elapsedMs, long createdBy) {
        if (childId <= 0 || createdBy <= 0) {
            throw new IllegalArgumentException("invalid record reference");
        }
        SwimRecord record = new SwimRecord();
        record.childId = childId;
        record.createdBy = createdBy;
        record.update(measuredOn, stroke, distanceM, elapsedMs);
        return record;
    }

    public void update(LocalDate measuredOn, SwimStroke stroke, int distanceM, int elapsedMs) {
        Objects.requireNonNull(measuredOn, "measuredOn must not be null");
        Objects.requireNonNull(stroke, "stroke must not be null");
        if (measuredOn.isBefore(LocalDate.of(1000, 1, 1))
                || measuredOn.isAfter(LocalDate.of(9999, 12, 31))
                || !supportsDistance(distanceM) || !supportsElapsed(elapsedMs)) {
            throw new IllegalArgumentException("invalid swim record values");
        }
        this.measuredOn = measuredOn;
        this.stroke = stroke;
        this.distanceM = distanceM;
        this.elapsedMs = elapsedMs;
    }

    public static boolean supportsDistance(int distanceM) {
        return DISTANCES.contains(distanceM);
    }

    public static boolean supportsElapsed(int elapsedMs) {
        return elapsedMs > 0 && elapsedMs % 10 == 0;
    }

    public Long getId() { return id; }
    public long getChildId() { return childId; }
    public LocalDate getMeasuredOn() { return measuredOn; }
    public SwimStroke getStroke() { return stroke; }
    public int getDistanceM() { return distanceM; }
    public int getElapsedMs() { return elapsedMs; }
    public long getCreatedBy() { return createdBy; }
    public long getVersion() { return version; }
}
