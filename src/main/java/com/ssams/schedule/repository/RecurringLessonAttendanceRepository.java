package com.ssams.schedule.repository;

import com.ssams.schedule.domain.RecurringLessonAttendance;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

public interface RecurringLessonAttendanceRepository
        extends JpaRepository<RecurringLessonAttendance, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT attendance
            FROM RecurringLessonAttendance attendance
            WHERE attendance.occurrence.id = :occurrenceId
            ORDER BY attendance.childId, attendance.id
            """)
    List<RecurringLessonAttendance> findAllByOccurrenceIdForUpdate(
            @Param("occurrenceId") Long occurrenceId
    );

    List<RecurringLessonAttendance> findAllByOccurrence_IdOrderByChildIdAscIdAsc(
            Long occurrenceId
    );

    List<RecurringLessonAttendance> findAllByOccurrence_IdInOrderByChildIdAscIdAsc(
            Collection<Long> occurrenceIds
    );

    boolean existsByOccurrence_Id(Long occurrenceId);

    @Query("""
            SELECT attendance
            FROM RecurringLessonAttendance attendance
            JOIN FETCH attendance.occurrence occurrence
            JOIN FETCH occurrence.recurringLesson lesson
            WHERE attendance.childId = :childId
              AND occurrence.lessonDate BETWEEN :fromDate AND :toDate
            ORDER BY occurrence.lessonDate, lesson.id, attendance.id
            """)
    List<RecurringLessonAttendance> findAllForChildInDateRange(
            @Param("childId") Long childId,
            @Param("fromDate") LocalDate fromDate,
            @Param("toDate") LocalDate toDate
    );
}
