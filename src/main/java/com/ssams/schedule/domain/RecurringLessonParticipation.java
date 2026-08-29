package com.ssams.schedule.domain;

import com.ssams.global.jpa.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.LocalDate;
import java.util.Objects;

@Entity
@Table(
        name = "recurring_lesson_participation",
        indexes = {
                @Index(
                        name = "idx_lesson_participation_lesson_child_period",
                        columnList = "recurring_lesson_id, child_id, start_date, end_date"
                ),
                @Index(
                        name = "idx_lesson_participation_child_period",
                        columnList = "child_id, start_date, end_date, recurring_lesson_id"
                )
        }
)
public class RecurringLessonParticipation extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(
            name = "recurring_lesson_id",
            nullable = false,
            foreignKey = @ForeignKey(name = "fk_recurring_lesson_participation_lesson")
    )
    private RecurringLesson recurringLesson;

    @Column(name = "child_id", nullable = false)
    private Long childId;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "end_date")
    private LocalDate endDate;

    protected RecurringLessonParticipation() {
    }

    public static RecurringLessonParticipation create(
            RecurringLesson recurringLesson,
            Long childId,
            LocalDate startDate,
            LocalDate endDate
    ) {
        RecurringLessonParticipation participation = new RecurringLessonParticipation();
        participation.recurringLesson = Objects.requireNonNull(
                recurringLesson,
                "recurringLesson must not be null"
        );
        participation.childId = Objects.requireNonNull(childId, "childId must not be null");
        participation.startDate = Objects.requireNonNull(startDate, "startDate must not be null");
        participation.changeEndDate(endDate);
        return participation;
    }

    public void endOn(LocalDate lastDate) {
        Objects.requireNonNull(lastDate, "lastDate must not be null");
        if (lastDate.isBefore(startDate)) {
            throw new IllegalArgumentException("lastDate must not be before startDate");
        }
        endDate = lastDate;
    }

    public void moveTo(RecurringLesson lesson) {
        recurringLesson = Objects.requireNonNull(lesson, "lesson must not be null");
    }

    public void moveStartTo(LocalDate newStartDate) {
        Objects.requireNonNull(newStartDate, "newStartDate must not be null");
        if (endDate != null && endDate.isBefore(newStartDate)) {
            throw new IllegalArgumentException("endDate must not be before newStartDate");
        }
        startDate = newStartDate;
    }

    public boolean includes(LocalDate date) {
        Objects.requireNonNull(date, "date must not be null");
        return !date.isBefore(startDate) && (endDate == null || !date.isAfter(endDate));
    }

    public boolean overlaps(LocalDate otherStartDate, LocalDate otherEndDate) {
        Objects.requireNonNull(otherStartDate, "otherStartDate must not be null");
        boolean startsBeforeOtherEnds = otherEndDate == null || !startDate.isAfter(otherEndDate);
        boolean otherStartsBeforeThisEnds = endDate == null || !otherStartDate.isAfter(endDate);
        return startsBeforeOtherEnds && otherStartsBeforeThisEnds;
    }

    public Long getId() {
        return id;
    }

    public RecurringLesson getRecurringLesson() {
        return recurringLesson;
    }

    public Long getChildId() {
        return childId;
    }

    public LocalDate getStartDate() {
        return startDate;
    }

    public LocalDate getEndDate() {
        return endDate;
    }

    private void changeEndDate(LocalDate endDate) {
        if (endDate != null && endDate.isBefore(startDate)) {
            throw new IllegalArgumentException("endDate must not be before startDate");
        }
        this.endDate = endDate;
    }
}
