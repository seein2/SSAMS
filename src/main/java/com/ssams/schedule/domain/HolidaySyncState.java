package com.ssams.schedule.domain;

import com.ssams.global.jpa.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "holiday_sync_state")
public class HolidaySyncState extends BaseTimeEntity {

    public static final int MIN_SYNC_YEAR = 1900;
    public static final int MAX_SYNC_YEAR = 9999;

    @Id
    @Column(name = "sync_year", nullable = false)
    private Integer syncYear;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "last_attempt_at", nullable = false)
    private Instant lastAttemptAt;

    @Column(name = "last_success_at")
    private Instant lastSuccessAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "last_failure_code", length = 50)
    private FailureCode lastFailureCode;

    protected HolidaySyncState() {
    }

    public static HolidaySyncState start(int syncYear, Instant attemptedAt) {
        HolidaySyncState state = new HolidaySyncState();
        state.syncYear = requireYear(syncYear);
        state.lastAttemptAt = Objects.requireNonNull(
                attemptedAt,
                "attemptedAt must not be null"
        );
        return state;
    }

    public void recordAttempt(Instant attemptedAt) {
        lastAttemptAt = Objects.requireNonNull(attemptedAt, "attemptedAt must not be null");
    }

    public void recordSuccess(Instant completedAt) {
        Instant successAt = Objects.requireNonNull(completedAt, "completedAt must not be null");
        if (successAt.isBefore(lastAttemptAt)) {
            throw new IllegalArgumentException("completedAt must not be before lastAttemptAt");
        }
        lastSuccessAt = successAt;
        lastFailureCode = null;
    }

    public void recordFailure(FailureCode failureCode) {
        lastFailureCode = Objects.requireNonNull(
                failureCode,
                "failureCode must not be null"
        );
    }

    public int getSyncYear() {
        return syncYear;
    }

    public Instant getLastAttemptAt() {
        return lastAttemptAt;
    }

    public Instant getLastSuccessAt() {
        return lastSuccessAt;
    }

    public FailureCode getLastFailureCode() {
        return lastFailureCode;
    }

    public static int requireYear(int year) {
        if (year < MIN_SYNC_YEAR || year > MAX_SYNC_YEAR) {
            throw new IllegalArgumentException("sync year is outside the supported range");
        }
        return year;
    }

    public enum FailureCode {
        CONFIG_MISSING,
        NETWORK_ERROR,
        HTTP_ERROR,
        REMOTE_ERROR,
        INVALID_RESPONSE,
        INCOMPLETE_RESPONSE,
        STORAGE_ERROR,
        UNEXPECTED_ERROR
    }
}
