package com.ssams.schedule.domain;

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

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

@Entity
@Table(
        name = "facility_closure",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_facility_closure_source_date",
                columnNames = {"source", "closure_date"}
        ),
        indexes = @Index(
                name = "idx_facility_closure_date_status_source",
                columnList = "closure_date, status, source, id"
        )
)
public class FacilityClosure extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    @Column(nullable = false)
    private long version;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private Source source;

    @Column(name = "closure_date", nullable = false)
    private LocalDate closureDate;

    @Column(nullable = false, length = 100)
    private String name;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private Status status;

    @Column(name = "official_synced_at")
    private Instant officialSyncedAt;

    protected FacilityClosure() {
    }

    public static FacilityClosure createCustom(LocalDate closureDate, String name) {
        FacilityClosure closure = new FacilityClosure();
        closure.source = Source.CUSTOM;
        closure.closureDate = requireDate(closureDate);
        closure.name = normalizeName(name);
        closure.status = Status.ACTIVE;
        closure.officialSyncedAt = null;
        return closure;
    }

    public static FacilityClosure createOfficial(
            LocalDate closureDate,
            String name,
            Instant syncedAt
    ) {
        FacilityClosure closure = new FacilityClosure();
        closure.source = Source.OFFICIAL;
        closure.closureDate = requireDate(closureDate);
        closure.name = normalizeName(name);
        closure.status = Status.ACTIVE;
        closure.officialSyncedAt = Objects.requireNonNull(
                syncedAt,
                "syncedAt must not be null"
        );
        return closure;
    }

    public void changeCustom(LocalDate closureDate, String name) {
        requireSource(Source.CUSTOM);
        this.closureDate = requireDate(closureDate);
        this.name = normalizeName(name);
        this.status = Status.ACTIVE;
        this.officialSyncedAt = null;
    }

    public void deactivateCustom() {
        requireSource(Source.CUSTOM);
        status = Status.INACTIVE;
    }

    public void syncOfficial(String name, Instant syncedAt) {
        requireSource(Source.OFFICIAL);
        this.name = normalizeName(name);
        this.status = Status.ACTIVE;
        this.officialSyncedAt = Objects.requireNonNull(
                syncedAt,
                "syncedAt must not be null"
        );
    }

    public void markOfficialMissing(Instant syncedAt) {
        requireSource(Source.OFFICIAL);
        status = Status.INACTIVE;
        officialSyncedAt = Objects.requireNonNull(syncedAt, "syncedAt must not be null");
    }

    public Long getId() {
        return id;
    }

    public Source getSource() {
        return source;
    }

    public LocalDate getClosureDate() {
        return closureDate;
    }

    public String getName() {
        return name;
    }

    public Status getStatus() {
        return status;
    }

    public Instant getOfficialSyncedAt() {
        return officialSyncedAt;
    }

    public boolean isActive() {
        return status == Status.ACTIVE;
    }

    private void requireSource(Source expected) {
        if (source != expected) {
            throw new IllegalStateException("closure source does not allow this operation");
        }
    }

    private static LocalDate requireDate(LocalDate closureDate) {
        LocalDate requiredDate = Objects.requireNonNull(
                closureDate,
                "closureDate must not be null"
        );
        if (requiredDate.getYear() < 1000 || requiredDate.getYear() > 9999) {
            throw new IllegalArgumentException("closureDate is outside the supported range");
        }
        return requiredDate;
    }

    private static String normalizeName(String name) {
        if (name == null) {
            throw new IllegalArgumentException("name must not be null");
        }
        String normalized = name.strip();
        if (normalized.isEmpty() || normalized.length() > 100) {
            throw new IllegalArgumentException("name length is invalid");
        }
        return normalized;
    }

    public enum Source {
        OFFICIAL,
        CUSTOM
    }

    public enum Status {
        ACTIVE,
        INACTIVE
    }
}
