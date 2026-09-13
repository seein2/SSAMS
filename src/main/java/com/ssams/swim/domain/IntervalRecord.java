package com.ssams.swim.domain;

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
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

/** One student's immutable timer result; a session UUID groups the participating students. */
@Entity
@Immutable
@Table(name = "interval_record", indexes = {
        @Index(name = "idx_interval_record_child_date_id", columnList = "child_id, performed_on, id"),
        @Index(name = "idx_interval_record_session_date", columnList = "student_order, performed_on, completed_at, id")
}, uniqueConstraints = {
        @UniqueConstraint(name = "uk_interval_record_session_order", columnNames = {"client_session_id", "student_order"}),
        @UniqueConstraint(name = "uk_interval_record_session_child", columnNames = {"client_session_id", "child_id"})
})
public class IntervalRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "client_session_id", nullable = false, updatable = false, length = 36)
    private String clientSessionId;

    @Column(name = "student_order", nullable = false, updatable = false)
    private int studentOrder;

    @Column(name = "child_id", nullable = false, updatable = false)
    private long childId;

    @Column(name = "child_name", nullable = false, updatable = false, length = 100)
    private String childName;

    @Column(name = "performed_on", nullable = false, updatable = false)
    private LocalDate performedOn;

    @Column(name = "completed_at", nullable = false, updatable = false)
    private Instant completedAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, updatable = false, length = 30)
    private IntervalStroke stroke;

    @Column(name = "distance_m", nullable = false, updatable = false)
    private int distanceM;

    @Column(name = "target_interval_ms", nullable = false, updatable = false)
    private int targetIntervalMs;

    @Column(nullable = false, updatable = false)
    private int repetitions;

    @Column(name = "rounds_json", nullable = false, updatable = false, columnDefinition = "longtext")
    private String roundsJson;

    @Column(name = "created_by", nullable = false, updatable = false)
    private long createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected IntervalRecord() {
    }

    public static IntervalRecord create(String clientSessionId, int studentOrder, long childId, String childName,
                                        LocalDate performedOn, Instant completedAt, IntervalStroke stroke,
                                        int distanceM, int targetIntervalMs, int repetitions, String roundsJson,
                                        long createdBy, Instant createdAt) {
        Objects.requireNonNull(performedOn, "performedOn must not be null");
        Objects.requireNonNull(completedAt, "completedAt must not be null");
        Objects.requireNonNull(stroke, "stroke must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        if (clientSessionId == null || clientSessionId.length() != 36 || childId <= 0 || createdBy <= 0
                || studentOrder < 0 || studentOrder > 999 || childName == null || childName.isBlank()
                || childName.length() > 100 || roundsJson == null || roundsJson.isBlank()
                || !supportsDistance(distanceM) || targetIntervalMs < 1000 || targetIntervalMs > 3_599_000
                || targetIntervalMs % 1000 != 0 || repetitions < 1 || repetitions > 20) {
            throw new IllegalArgumentException("invalid interval result values");
        }
        IntervalRecord record = new IntervalRecord();
        record.clientSessionId = clientSessionId;
        record.studentOrder = studentOrder;
        record.childId = childId;
        record.childName = childName;
        record.performedOn = performedOn;
        record.completedAt = completedAt;
        record.stroke = stroke;
        record.distanceM = distanceM;
        record.targetIntervalMs = targetIntervalMs;
        record.repetitions = repetitions;
        record.roundsJson = roundsJson;
        record.createdBy = createdBy;
        record.createdAt = createdAt;
        return record;
    }

    public static boolean supportsDistance(int distanceM) {
        return distanceM == 25 || distanceM == 50 || distanceM == 100 || distanceM == 200;
    }

    public Long getId() { return id; }
    public String getClientSessionId() { return clientSessionId; }
    public int getStudentOrder() { return studentOrder; }
    public long getChildId() { return childId; }
    public String getChildName() { return childName; }
    public LocalDate getPerformedOn() { return performedOn; }
    public Instant getCompletedAt() { return completedAt; }
    public IntervalStroke getStroke() { return stroke; }
    public int getDistanceM() { return distanceM; }
    public int getTargetIntervalMs() { return targetIntervalMs; }
    public int getRepetitions() { return repetitions; }
    public String getRoundsJson() { return roundsJson; }
    public long getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
}
