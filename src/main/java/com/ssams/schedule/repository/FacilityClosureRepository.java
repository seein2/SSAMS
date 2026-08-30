package com.ssams.schedule.repository;

import com.ssams.schedule.domain.FacilityClosure;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface FacilityClosureRepository extends JpaRepository<FacilityClosure, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT closure
            FROM FacilityClosure closure
            WHERE closure.id = :closureId
              AND closure.source = :source
            """)
    Optional<FacilityClosure> findByIdAndSourceForUpdate(
            @Param("closureId") Long closureId,
            @Param("source") FacilityClosure.Source source
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT closure
            FROM FacilityClosure closure
            WHERE closure.source = :source
              AND closure.closureDate = :closureDate
            """)
    Optional<FacilityClosure> findBySourceAndDateForUpdate(
            @Param("source") FacilityClosure.Source source,
            @Param("closureDate") LocalDate closureDate
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT closure
            FROM FacilityClosure closure
            WHERE closure.closureDate = :closureDate
            ORDER BY closure.source, closure.id
            """)
    List<FacilityClosure> findAllOnDateForUpdate(
            @Param("closureDate") LocalDate closureDate
    );

    @Query("""
            SELECT closure
            FROM FacilityClosure closure
            WHERE closure.status = :status
              AND closure.closureDate = :closureDate
            ORDER BY closure.source, closure.id
            """)
    List<FacilityClosure> findAllByDateAndStatus(
            @Param("closureDate") LocalDate closureDate,
            @Param("status") FacilityClosure.Status status
    );

    @Query("""
            SELECT closure
            FROM FacilityClosure closure
            WHERE closure.status = :status
              AND closure.closureDate >= :fromInclusive
              AND closure.closureDate <= :toInclusive
            ORDER BY closure.closureDate, closure.source, closure.id
            """)
    List<FacilityClosure> findAllBetweenAndStatus(
            @Param("fromInclusive") LocalDate fromInclusive,
            @Param("toInclusive") LocalDate toInclusive,
            @Param("status") FacilityClosure.Status status
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT closure
            FROM FacilityClosure closure
            WHERE closure.source = :source
              AND closure.closureDate >= :fromInclusive
              AND closure.closureDate <= :toInclusive
            ORDER BY closure.closureDate, closure.id
            """)
    List<FacilityClosure> findAllBySourceBetweenForUpdate(
            @Param("source") FacilityClosure.Source source,
            @Param("fromInclusive") LocalDate fromInclusive,
            @Param("toInclusive") LocalDate toInclusive
    );
}
