package com.ssams.swim.repository;

import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface SwimRecordRepository extends JpaRepository<SwimRecord, Long> {

    List<SwimRecord> findAllByMeasuredOnAndStrokeAndDistanceM(
            LocalDate measuredOn, SwimStroke stroke, int distanceM);

    @Query("""
            SELECT record FROM SwimRecord record
            WHERE (:measuredOn IS NULL OR record.measuredOn = :measuredOn)
              AND (:distanceM IS NULL OR record.distanceM = :distanceM)
              AND (:stroke IS NULL OR record.stroke = :stroke)
              AND (:namePattern IS NULL OR EXISTS (
                  SELECT child.id FROM Child child
                  WHERE child.id = record.childId AND child.name LIKE :namePattern ESCAPE '!'
              ))
            """)
    Page<SwimRecord> findHistory(@Param("measuredOn") LocalDate measuredOn,
                                 @Param("namePattern") String namePattern,
                                 @Param("distanceM") Integer distanceM,
                                 @Param("stroke") SwimStroke stroke,
                                 Pageable pageable);

    @Query("""
            SELECT record FROM SwimRecord record
            WHERE record.childId = :childId
              AND record.stroke = :stroke AND record.distanceM = :distanceM
            """)
    Page<SwimRecord> findChildHistory(@Param("childId") long childId,
                                      @Param("stroke") SwimStroke stroke,
                                      @Param("distanceM") int distanceM,
                                      Pageable pageable);

    @Query("""
            SELECT record FROM SwimRecord record
            WHERE record.childId = :childId
              AND record.stroke = :stroke AND record.distanceM = :distanceM
              AND record.measuredOn BETWEEN :from AND :through
            ORDER BY record.measuredOn ASC, record.id ASC
            """)
    List<SwimRecord> findChildGraph(@Param("childId") long childId,
                                    @Param("stroke") SwimStroke stroke,
                                    @Param("distanceM") int distanceM,
                                    @Param("from") LocalDate from,
                                    @Param("through") LocalDate through);

    @Query("""
            SELECT record.stroke AS stroke, record.distanceM AS distanceM,
                   record.measuredOn AS measuredOn
            FROM SwimRecord record
            WHERE record.childId = :childId AND record.createdAt >= :from AND record.createdAt < :until
            ORDER BY record.measuredOn DESC, record.id DESC
            """)
    List<RecentRegistration> findRecentRegistrations(@Param("childId") long childId,
                                                      @Param("from") Instant from, @Param("until") Instant until,
                                                      Pageable pageable);

    Optional<SwimRecord> findFirstByChildIdAndMeasuredOnLessThanEqualOrderByMeasuredOnDescIdDesc(
            long childId, LocalDate measuredOn);

    List<SwimRecord> findTop2ByChildIdAndStrokeAndDistanceMAndMeasuredOnLessThanEqualOrderByMeasuredOnDesc(
            long childId, SwimStroke stroke, int distanceM, LocalDate measuredOn);

    long countByChildIdAndStrokeAndDistanceMAndMeasuredOnGreaterThan(
            long childId, SwimStroke stroke, int distanceM, LocalDate measuredOn);

    @Query("""
            SELECT record.measuredOn AS measuredOn, record.elapsedMs AS elapsedMs,
                   MIN(record.elapsedMs) OVER () AS bestMs
            FROM SwimRecord record
            WHERE record.childId = :childId AND record.stroke = :stroke
              AND record.distanceM = :distanceM AND record.measuredOn < :before
            ORDER BY record.measuredOn DESC
            LIMIT 1
            """)
    Optional<PreviousMeasurement> findPreviousMeasurement(@Param("childId") long childId,
                                                         @Param("stroke") SwimStroke stroke,
                                                         @Param("distanceM") int distanceM,
                                                         @Param("before") LocalDate before);

    Optional<BestMeasurement> findFirstByChildIdAndStrokeAndDistanceMOrderByElapsedMsAscMeasuredOnAsc(
            long childId, SwimStroke stroke, int distanceM);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT record FROM SwimRecord record WHERE record.id = :id")
    Optional<SwimRecord> findByIdForUpdate(@Param("id") long id);

    @Query("SELECT record.childId FROM SwimRecord record WHERE record.id = :id")
    Optional<Long> findChildIdById(@Param("id") long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT record FROM SwimRecord record
            WHERE record.childId IN :childIds AND record.measuredOn = :measuredOn
              AND record.stroke = :stroke AND record.distanceM = :distanceM
            ORDER BY record.childId
            """)
    List<SwimRecord> findForUpdate(@Param("childIds") Collection<Long> childIds,
                                  @Param("measuredOn") LocalDate measuredOn,
                                  @Param("stroke") SwimStroke stroke,
                                  @Param("distanceM") int distanceM);

    @Query("""
            SELECT record.childId AS childId, MIN(record.elapsedMs) AS elapsedMs
            FROM SwimRecord record
            WHERE record.childId IN :childIds
              AND record.stroke = :stroke AND record.distanceM = :distanceM
            GROUP BY record.childId
            """)
    List<PersonalBest> findPersonalBests(@Param("childIds") Collection<Long> childIds,
                                       @Param("stroke") SwimStroke stroke,
                                       @Param("distanceM") int distanceM);

    @Query("""
            SELECT MIN(record.elapsedMs) FROM SwimRecord record
            WHERE record.childId = :childId
              AND record.stroke = :stroke AND record.distanceM = :distanceM
            """)
    Integer findPersonalBest(@Param("childId") long childId,
                             @Param("stroke") SwimStroke stroke,
                             @Param("distanceM") int distanceM);

    interface PersonalBest {
        long getChildId();
        int getElapsedMs();
    }

    interface RecentRegistration {
        SwimStroke getStroke();
        int getDistanceM();
        LocalDate getMeasuredOn();
    }

    interface PreviousMeasurement {
        LocalDate getMeasuredOn();
        int getElapsedMs();
        int getBestMs();
    }

    interface BestMeasurement {
        int getElapsedMs();
        LocalDate getMeasuredOn();
    }
}
