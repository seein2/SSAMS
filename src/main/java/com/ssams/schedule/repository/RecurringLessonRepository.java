package com.ssams.schedule.repository;

import com.ssams.schedule.domain.RecurringLesson;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.time.LocalDate;
import java.util.Optional;

public interface RecurringLessonRepository extends JpaRepository<RecurringLesson, Long> {

    @EntityGraph(attributePaths = "weekdays")
    List<RecurringLesson> findAllBySuccessorIdIsNullOrderByStartDateDescIdDesc();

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
            WHERE lesson.startDate <= :toDate
              AND (lesson.endDate IS NULL OR lesson.endDate >= :fromDate)
            """)
    List<RecurringLesson> findAllOverlapping(
            @Param("fromDate") LocalDate fromDate,
            @Param("toDate") LocalDate toDate
    );
}
