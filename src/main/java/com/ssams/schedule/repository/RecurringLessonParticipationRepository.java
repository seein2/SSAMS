package com.ssams.schedule.repository;

import com.ssams.schedule.domain.RecurringLessonParticipation;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface RecurringLessonParticipationRepository
        extends JpaRepository<RecurringLessonParticipation, Long> {

    List<RecurringLessonParticipation> findAllByRecurringLesson_IdOrderByStartDateAscIdAsc(
            Long lessonId
    );

    List<RecurringLessonParticipation>
            findAllByRecurringLesson_IdAndChildIdOrderByStartDateAscIdAsc(
                    Long lessonId,
                    Long childId
            );

    Optional<RecurringLessonParticipation> findByIdAndRecurringLesson_Id(
            Long participationId,
            Long lessonId
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT participation
            FROM RecurringLessonParticipation participation
            WHERE participation.id = :participationId
              AND participation.recurringLesson.id = :lessonId
            """)
    Optional<RecurringLessonParticipation> findByIdAndLessonIdForUpdate(
            @Param("participationId") Long participationId,
            @Param("lessonId") Long lessonId
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT participation
            FROM RecurringLessonParticipation participation
            WHERE participation.recurringLesson.id = :lessonId
            ORDER BY participation.id
            """)
    List<RecurringLessonParticipation> findAllByLessonIdForUpdate(
            @Param("lessonId") Long lessonId
    );

    @Query("""
            SELECT DISTINCT participation
            FROM RecurringLessonParticipation participation
            JOIN FETCH participation.recurringLesson lesson
            JOIN FETCH lesson.weekdays
            WHERE participation.childId = :childId
              AND participation.startDate <= :toDate
              AND (participation.endDate IS NULL OR participation.endDate >= :fromDate)
            """)
    List<RecurringLessonParticipation> findAllForChildOverlapping(
            @Param("childId") Long childId,
            @Param("fromDate") LocalDate fromDate,
            @Param("toDate") LocalDate toDate
    );

    @Query("""
            SELECT DISTINCT participation
            FROM RecurringLessonParticipation participation
            JOIN FETCH participation.recurringLesson lesson
            JOIN FETCH lesson.weekdays
            WHERE participation.childId IN :childIds
              AND (
                    participation.startDate > :today
                    OR (
                        participation.startDate <= :today
                        AND (participation.endDate IS NULL OR participation.endDate >= :today)
                        AND (lesson.endDate IS NULL OR lesson.endDate >= :today)
                    )
              )
            ORDER BY participation.childId, participation.startDate,
                     lesson.startTime, participation.id
            """)
    List<RecurringLessonParticipation> findCurrentAndPlannedForChildren(
            @Param("childIds") Collection<Long> childIds,
            @Param("today") LocalDate today
    );

    @Query("""
            SELECT DISTINCT participation
            FROM RecurringLessonParticipation participation
            JOIN FETCH participation.recurringLesson lesson
            JOIN FETCH lesson.weekdays
            WHERE participation.childId = :childId
            ORDER BY participation.startDate, lesson.startTime, participation.id
            """)
    List<RecurringLessonParticipation> findAllForChildWithLesson(
            @Param("childId") Long childId
    );
}
