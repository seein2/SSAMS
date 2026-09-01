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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

@Entity
@Table(
        name = "recurring_lesson",
        indexes = {
                @Index(
                        name = "idx_recurring_lesson_period",
                        columnList = "start_date, end_date, id"
                ),
                @Index(
                        name = "idx_recurring_lesson_time_period",
                        columnList = "start_time, start_date, end_date, id"
                )
        }
)
public class RecurringLesson extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "end_date")
    private LocalDate endDate;

    @Column(name = "start_time", nullable = false)
    private LocalTime startTime;

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(
            name = "recurring_lesson_weekday",
            joinColumns = @JoinColumn(
                    name = "recurring_lesson_id",
                    nullable = false,
                    foreignKey = @ForeignKey(name = "fk_recurring_lesson_weekday_lesson")
            ),
            indexes = @Index(
                    name = "idx_recurring_lesson_weekday_lookup",
                    columnList = "weekday, recurring_lesson_id"
            )
    )
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "weekday", nullable = false, length = 10)
    private Set<DayOfWeek> weekdays = new LinkedHashSet<>();

    protected RecurringLesson() {
    }

    public static RecurringLesson create(
            LocalDate startDate,
            LocalTime startTime,
            Set<DayOfWeek> weekdays
    ) {
        RecurringLesson lesson = new RecurringLesson();
        lesson.startDate = Objects.requireNonNull(startDate, "startDate must not be null");
        lesson.startTime = requireMinutePrecision(startTime);
        LinkedHashSet<DayOfWeek> requiredWeekdays = requireWeekdays(weekdays);
        lesson.weekdays.addAll(requiredWeekdays);
        return lesson;
    }

    public void closeOn(LocalDate lastDate) {
        Objects.requireNonNull(lastDate, "lastDate must not be null");
        if (lastDate.isBefore(startDate)) {
            throw new IllegalArgumentException("lastDate must not be before startDate");
        }
        endDate = lastDate;
    }

    public boolean includes(LocalDate date) {
        Objects.requireNonNull(date, "date must not be null");
        return !date.isBefore(startDate) && (endDate == null || !date.isAfter(endDate));
    }

    public boolean occursOn(LocalDate date) {
        return includes(date) && weekdays.contains(date.getDayOfWeek());
    }

    public Long getId() {
        return id;
    }

    public LocalDate getStartDate() {
        return startDate;
    }

    public LocalDate getEndDate() {
        return endDate;
    }

    public LocalTime getStartTime() {
        return startTime;
    }

    public Set<DayOfWeek> getWeekdays() {
        return Set.copyOf(weekdays);
    }

    private static LinkedHashSet<DayOfWeek> requireWeekdays(Set<DayOfWeek> weekdays) {
        Objects.requireNonNull(weekdays, "weekdays must not be null");
        LinkedHashSet<DayOfWeek> copy = new LinkedHashSet<>(weekdays);
        if (copy.isEmpty() || copy.contains(null)) {
            throw new IllegalArgumentException("at least one weekday is required");
        }
        return copy;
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
}
