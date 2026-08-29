package com.ssams.schedule.domain;

import com.ssams.global.jpa.BaseTimeEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

@Entity
@Table(
        name = "schedule_event",
        indexes = @Index(
                name = "idx_schedule_event_status_start_at",
                columnList = "status, start_at, id"
        )
)
public class ScheduleEvent extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(nullable = false, length = 100)
    private String title;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "target_scope", nullable = false, length = 30)
    private TargetScope targetScope;

    @Column(name = "start_at", nullable = false)
    private Instant startAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private Status status = Status.ACTIVE;

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(
            name = "schedule_event_target",
            joinColumns = @JoinColumn(
                    name = "event_id",
                    nullable = false,
                    foreignKey = @ForeignKey(name = "fk_schedule_event_target_event")
            )
    )
    @Column(name = "child_id", nullable = false)
    private Set<Long> selectedChildIds = new LinkedHashSet<>();

    protected ScheduleEvent() {
    }

    public static ScheduleEvent create(
            String title,
            TargetScope targetScope,
            Instant startAt,
            Collection<Long> selectedChildIds
    ) {
        ScheduleEvent event = new ScheduleEvent();
        event.change(title, targetScope, startAt, selectedChildIds);
        event.status = Status.ACTIVE;
        return event;
    }

    public void change(
            String title,
            TargetScope targetScope,
            Instant startAt,
            Collection<Long> selectedChildIds
    ) {
        TargetScope requiredScope = Objects.requireNonNull(
                targetScope,
                "targetScope must not be null"
        );
        LinkedHashSet<Long> requiredTargets = requireTargets(
                requiredScope,
                selectedChildIds
        );

        this.title = normalizeTitle(title);
        this.targetScope = requiredScope;
        this.startAt = Objects.requireNonNull(startAt, "startAt must not be null");
        this.selectedChildIds.clear();
        this.selectedChildIds.addAll(requiredTargets);
    }

    public void hide() {
        status = Status.HIDDEN;
    }

    public boolean isEditableAt(Instant now) {
        Instant currentTime = Objects.requireNonNull(now, "now must not be null");
        return status == Status.ACTIVE && currentTime.isBefore(startAt);
    }

    public Long getId() {
        return id;
    }

    public String getTitle() {
        return title;
    }

    public TargetScope getTargetScope() {
        return targetScope;
    }

    public Instant getStartAt() {
        return startAt;
    }

    public Status getStatus() {
        return status;
    }

    public Set<Long> getSelectedChildIds() {
        return Set.copyOf(selectedChildIds);
    }

    private static String normalizeTitle(String title) {
        if (title == null) {
            throw new IllegalArgumentException("event must have a title");
        }
        String normalized = title.strip();
        if (normalized.isEmpty() || normalized.length() > 100) {
            throw new IllegalArgumentException("title length is invalid");
        }
        return normalized;
    }

    private static LinkedHashSet<Long> requireTargets(
            TargetScope targetScope,
            Collection<Long> selectedChildIds
    ) {
        Objects.requireNonNull(selectedChildIds, "selectedChildIds must not be null");
        LinkedHashSet<Long> targets = new LinkedHashSet<>(selectedChildIds);
        if (targets.size() != selectedChildIds.size()
                || targets.contains(null)
                || targets.stream().anyMatch(id -> id <= 0)) {
            throw new IllegalArgumentException("selected child id is invalid");
        }
        if (targetScope == TargetScope.ALL && !targets.isEmpty()) {
            throw new IllegalArgumentException("ALL event must not have selected targets");
        }
        if (targetScope == TargetScope.SELECTED && targets.isEmpty()) {
            throw new IllegalArgumentException("SELECTED event must have a target");
        }
        return targets;
    }

    public enum TargetScope {
        ALL,
        SELECTED
    }

    public enum Status {
        ACTIVE,
        HIDDEN
    }
}
