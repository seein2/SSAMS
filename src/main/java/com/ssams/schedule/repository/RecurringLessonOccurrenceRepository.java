package com.ssams.schedule.repository;

import com.ssams.schedule.domain.RecurringLessonOccurrence;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface RecurringLessonOccurrenceRepository
        extends JpaRepository<RecurringLessonOccurrence, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT occurrence
            FROM RecurringLessonOccurrence occurrence
            WHERE occurrence.recurringLesson.id = :lessonId
              AND occurrence.lessonDate = :lessonDate
            """)
    Optional<RecurringLessonOccurrence> findByLessonAndDateForUpdate(
            @Param("lessonId") Long lessonId,
            @Param("lessonDate") LocalDate lessonDate
    );

    @Query("""
            SELECT occurrence
            FROM RecurringLessonOccurrence occurrence
            WHERE occurrence.recurringLesson.id IN :lessonIds
              AND occurrence.lessonDate BETWEEN :fromDate AND :toDate
            ORDER BY occurrence.lessonDate, occurrence.id
            """)
    List<RecurringLessonOccurrence> findAllForLessonsInRange(
            @Param("lessonIds") Collection<Long> lessonIds,
            @Param("fromDate") LocalDate fromDate,
            @Param("toDate") LocalDate toDate
    );

    Optional<RecurringLessonOccurrence>
            findFirstByRecurringLesson_IdAndLessonDateGreaterThanEqualOrderByLessonDateAsc(
                    Long lessonId,
                    LocalDate fromDate
            );

    Optional<RecurringLessonOccurrence>
            findFirstByRecurringLesson_IdAndLessonDateGreaterThanOrderByLessonDateAsc(
                    Long lessonId,
                    LocalDate lastDate
            );
}
