package com.ssams.swim.repository;

import com.ssams.swim.domain.IntervalRecord;
import com.ssams.swim.domain.IntervalStroke;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Optional;

public interface IntervalRecordRepository extends JpaRepository<IntervalRecord, Long> {

    @Query("""
            SELECT record FROM IntervalRecord record
            WHERE (:performedOn IS NULL OR record.performedOn = :performedOn)
              AND (:distanceM IS NULL OR record.distanceM = :distanceM)
              AND (:stroke IS NULL OR record.stroke = :stroke)
              AND (:namePattern IS NULL OR EXISTS (
                  SELECT child.id FROM Child child
                  WHERE child.id = record.childId AND child.name LIKE :namePattern ESCAPE '!'
              ))
            """)
    Page<IntervalRecord> findHistory(@Param("performedOn") LocalDate performedOn,
                                     @Param("namePattern") String namePattern,
                                     @Param("distanceM") Integer distanceM,
                                     @Param("stroke") IntervalStroke stroke,
                                     Pageable pageable);

    @Query("SELECT record FROM IntervalRecord record WHERE record.childId = :childId")
    Page<IntervalRecord> findChildHistory(@Param("childId") long childId, Pageable pageable);

    @Query("SELECT record.childId FROM IntervalRecord record WHERE record.id = :id")
    Optional<Long> findChildIdById(@Param("id") long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT record FROM IntervalRecord record WHERE record.id = :id")
    Optional<IntervalRecord> findByIdForUpdate(@Param("id") long id);
}
