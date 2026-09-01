package com.ssams.schedule.repository;

import com.ssams.schedule.domain.RecurringLesson;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface RecurringLessonRepository extends JpaRepository<RecurringLesson, Long> {

    @EntityGraph(attributePaths = "weekdays")
    List<RecurringLesson> findAllByOrderByStartDateDescIdDesc();

    @EntityGraph(attributePaths = "weekdays")
    @Query("SELECT lesson FROM RecurringLesson lesson WHERE lesson.id = :lessonId")
    Optional<RecurringLesson> findByIdWithWeekdays(@Param("lessonId") Long lessonId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT lesson FROM RecurringLesson lesson WHERE lesson.id = :lessonId")
    Optional<RecurringLesson> findByIdForUpdate(@Param("lessonId") Long lessonId);

    @EntityGraph(attributePaths = "weekdays")
    @Query("""
            SELECT DISTINCT lesson
            FROM RecurringLesson lesson
            WHERE lesson.endDate IS NULL
              AND NOT EXISTS (
                    SELECT participation.id
                    FROM RecurringLessonParticipation participation
                    WHERE participation.recurringLesson = lesson
                      AND participation.childId = :childId
                      AND participation.endDate IS NULL
              )
            ORDER BY lesson.startTime, lesson.id
            """)
    List<RecurringLesson> findAssignableForChild(
            @Param("childId") Long childId
    );

    @Query(
            value = """
                    SELECT guard_id
                    FROM recurring_lesson_conflict_guard
                    WHERE guard_id = 1
                    FOR UPDATE
                    """,
            nativeQuery = true
    )
    Integer lockConflictGuard();

    @Query("""
            SELECT COUNT(DISTINCT lesson.id)
            FROM RecurringLesson lesson
            JOIN lesson.weekdays weekday
            WHERE lesson.startTime = :startTime
              AND (lesson.endDate IS NULL OR lesson.endDate >= :startDate)
              AND weekday IN :weekdays
            """)
    long countSlotConflicts(
            @Param("startTime") LocalTime startTime,
            @Param("startDate") LocalDate startDate,
            @Param("weekdays") Set<DayOfWeek> weekdays
    );

    @EntityGraph(attributePaths = "weekdays")
    @Query("""
            SELECT DISTINCT lesson
            FROM RecurringLesson lesson
            WHERE lesson.startDate <= :toDate
              AND (lesson.endDate IS NULL OR lesson.endDate >= :fromDate)
            """)
    List<RecurringLesson> findAllOverlapping(
            @Param("fromDate") LocalDate fromDate,
            @Param("toDate") LocalDate toDate
    );
}
