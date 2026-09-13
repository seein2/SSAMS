package com.ssams.swim.repository;

import com.ssams.swim.domain.IntervalRecord;
import com.ssams.swim.domain.IntervalStroke;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface IntervalRecordRepository extends JpaRepository<IntervalRecord, Long> {

    Optional<IntervalRecord> findByClientSessionIdAndStudentOrder(String clientSessionId, int studentOrder);

    Optional<IntervalRecord> findByIdAndStudentOrder(long id, int studentOrder);

    List<IntervalRecord> findByClientSessionIdOrderByStudentOrder(String clientSessionId);

    @Query(value = """
            SELECT record.id AS id, record.performedOn AS performedOn, record.completedAt AS completedAt,
                   record.distanceM AS distanceM, record.stroke AS stroke,
                   record.targetIntervalMs AS targetIntervalMs, record.repetitions AS repetitions,
                   (SELECT COUNT(participant.id) FROM IntervalRecord participant
                    WHERE participant.clientSessionId = record.clientSessionId) AS studentCount
            FROM IntervalRecord record
            WHERE record.studentOrder = 0
              AND (:performedOn IS NULL OR record.performedOn = :performedOn)
              AND (:namePattern IS NULL OR EXISTS (
                  SELECT participant.id FROM IntervalRecord participant
                  WHERE participant.clientSessionId = record.clientSessionId
                    AND participant.childName LIKE :namePattern ESCAPE '!'
              ))
            """, countQuery = """
            SELECT COUNT(record.id) FROM IntervalRecord record
            WHERE record.studentOrder = 0
              AND (:performedOn IS NULL OR record.performedOn = :performedOn)
              AND (:namePattern IS NULL OR EXISTS (
                  SELECT participant.id FROM IntervalRecord participant
                  WHERE participant.clientSessionId = record.clientSessionId
                    AND participant.childName LIKE :namePattern ESCAPE '!'
              ))
            """)
    Page<SessionSummary> findHistory(@Param("performedOn") LocalDate performedOn,
                                      @Param("namePattern") String namePattern, Pageable pageable);

    @Query(value = """
            SELECT DISTINCT record.performedOn FROM IntervalRecord record
            WHERE record.childId = :childId ORDER BY record.performedOn DESC
            """, countQuery = """
            SELECT COUNT(DISTINCT record.performedOn) FROM IntervalRecord record
            WHERE record.childId = :childId
            """)
    Page<LocalDate> findChildTrainingDates(@Param("childId") long childId, Pageable pageable);

    @Query("""
            SELECT record FROM IntervalRecord record
            WHERE record.childId = :childId AND record.performedOn IN :dates
            ORDER BY record.performedOn DESC, record.completedAt DESC, record.id DESC
            """)
    List<IntervalRecord> findChildResultsOnDates(@Param("childId") long childId,
                                                @Param("dates") List<LocalDate> dates);

    interface SessionSummary {
        long getId();
        LocalDate getPerformedOn();
        Instant getCompletedAt();
        int getDistanceM();
        IntervalStroke getStroke();
        int getTargetIntervalMs();
        int getRepetitions();
        int getStudentCount();
    }
}
