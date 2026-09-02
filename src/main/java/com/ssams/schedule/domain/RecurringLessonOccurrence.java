package com.ssams.schedule.domain;

import com.ssams.global.jpa.BaseTimeEntity;
import jakarta.persistence.Column;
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
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Objects;

@Entity
@Table(
        name = "recurring_lesson_occurrence",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_recurring_lesson_occurrence_lesson_date",
                columnNames = {"recurring_lesson_id", "lesson_date"}
        ),
        indexes = @Index(
                name = "idx_recurring_lesson_occurrence_date",
                columnList = "lesson_date, status, recurring_lesson_id, id"
        )
)
public class RecurringLessonOccurrence extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    @Column(nullable = false)
    private long version;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "recurring_lesson_id",
            nullable = false,
            foreignKey = @ForeignKey(name = "fk_recurring_lesson_occurrence_lesson")
    )
    private RecurringLesson recurringLesson;

    @Column(name = "lesson_date", nullable = false)
    private LocalDate lessonDate;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private Status status = Status.NORMAL;

    @Column(name = "changed_start_time")
    private LocalTime changedStartTime;

    @Column(name = "attendance_revision", nullable = false)
    private long attendanceRevision;

    protected RecurringLessonOccurrence() {
    }

    public static RecurringLessonOccurrence create(
            RecurringLesson recurringLesson,
            LocalDate lessonDate
    ) {
        RecurringLessonOccurrence occurrence = new RecurringLessonOccurrence();
        RecurringLesson requiredLesson = Objects.requireNonNull(
                recurringLesson,
                "recurringLesson must not be null"
        );
        LocalDate requiredDate = Objects.requireNonNull(
                lessonDate,
                "lessonDate must not be null"
        );
        if (!requiredLesson.occursOn(requiredDate)) {
            throw new IllegalArgumentException("lessonDate must match the recurring rule");
        }
        occurrence.recurringLesson = requiredLesson;
        occurrence.lessonDate = requiredDate;
        return occurrence;
    }

    public void cancel() {
        status = Status.CANCELLED;
        changedStartTime = null;
    }

    public void changeStartTime(LocalTime startTime) {
        changedStartTime = requireMinutePrecision(startTime);
        status = Status.TIME_CHANGED;
    }

    public void restore() {
        status = Status.NORMAL;
        changedStartTime = null;
    }

    public void advanceAttendanceRevision() {
        if (attendanceRevision == Long.MAX_VALUE) {
            throw new IllegalStateException("attendanceRevision is exhausted");
        }
        attendanceRevision++;
    }

    public LocalTime effectiveStartTime(LocalTime originalStartTime) {
        LocalTime requiredOriginalStartTime = Objects.requireNonNull(
                originalStartTime,
                "originalStartTime must not be null"
        );
        return switch (status) {
            case NORMAL -> requiredOriginalStartTime;
            case TIME_CHANGED -> changedStartTime;
            case CANCELLED -> null;
        };
    }

    public Long getId() {
        return id;
    }

    public long getVersion() {
        return version;
    }

    public RecurringLesson getRecurringLesson() {
        return recurringLesson;
    }

    public LocalDate getLessonDate() {
        return lessonDate;
    }

    public Status getStatus() {
        return status;
    }

    public LocalTime getChangedStartTime() {
        return changedStartTime;
    }

    public long getAttendanceRevision() {
        return attendanceRevision;
    }

    private static LocalTime requireMinutePrecision(LocalTime startTime) {
        LocalTime requiredStartTime = Objects.requireNonNull(
                startTime,
                "startTime must not be null"
        );
        if (requiredStartTime.getSecond() != 0 || requiredStartTime.getNano() != 0) {
            throw new IllegalArgumentException("startTime must use minute precision");
        }
        return requiredStartTime;
    }

    public enum Status {
        NORMAL,
        CANCELLED,
        TIME_CHANGED
    }
}
