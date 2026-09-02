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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.Objects;

@Entity
@Table(
        name = "recurring_lesson_attendance",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_recurring_lesson_attendance_occurrence_child",
                columnNames = {"recurring_lesson_occurrence_id", "child_id"}
        ),
        indexes = @Index(
                name = "idx_recurring_lesson_attendance_child_occurrence",
                columnList = "child_id, recurring_lesson_occurrence_id, id"
        )
)
public class RecurringLessonAttendance extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "recurring_lesson_occurrence_id",
            nullable = false,
            foreignKey = @ForeignKey(name = "fk_recurring_lesson_attendance_occurrence")
    )
    private RecurringLessonOccurrence occurrence;

    @Column(name = "child_id", nullable = false)
    private Long childId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 30)
    private Status status;

    protected RecurringLessonAttendance() {
    }

    public static RecurringLessonAttendance create(
            RecurringLessonOccurrence occurrence,
            Long childId,
            Status status
    ) {
        RecurringLessonAttendance attendance = new RecurringLessonAttendance();
        attendance.occurrence = Objects.requireNonNull(
                occurrence,
                "occurrence must not be null"
        );
        attendance.childId = Objects.requireNonNull(childId, "childId must not be null");
        attendance.status = Objects.requireNonNull(status, "status must not be null");
        return attendance;
    }

    public void changeStatus(Status status) {
        this.status = Objects.requireNonNull(status, "status must not be null");
    }

    public Long getId() {
        return id;
    }

    public RecurringLessonOccurrence getOccurrence() {
        return occurrence;
    }

    public Long getChildId() {
        return childId;
    }

    public Status getStatus() {
        return status;
    }

    public enum Status {
        PRESENT,
        ABSENT
    }
}
