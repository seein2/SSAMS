package com.ssams.schedule.repository;

import com.ssams.schedule.domain.ScheduleEvent;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ScheduleEventRepository extends JpaRepository<ScheduleEvent, Long> {

    List<ScheduleEvent> findAllByStatusOrderByStartAtDescIdDesc(
            ScheduleEvent.Status status
    );

    @EntityGraph(attributePaths = "selectedChildIds")
    Optional<ScheduleEvent> findByIdAndStatus(Long eventId, ScheduleEvent.Status status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT event FROM ScheduleEvent event WHERE event.id = :eventId")
    Optional<ScheduleEvent> findByIdForUpdate(@Param("eventId") Long eventId);

    @EntityGraph(attributePaths = "selectedChildIds")
    @Query("""
            SELECT DISTINCT event
            FROM ScheduleEvent event
            WHERE event.status = :status
              AND event.startAt >= :fromInclusive
              AND event.startAt < :toExclusive
            ORDER BY event.startAt, event.id
            """)
    List<ScheduleEvent> findAllInRange(
            @Param("fromInclusive") Instant fromInclusive,
            @Param("toExclusive") Instant toExclusive,
            @Param("status") ScheduleEvent.Status status
    );

    @EntityGraph(attributePaths = "selectedChildIds")
    @Query("""
            SELECT DISTINCT event
            FROM ScheduleEvent event
            WHERE event.status = :status
              AND event.startAt >= :fromInclusive
            ORDER BY event.startAt, event.id
            """)
    List<ScheduleEvent> findAllStartingAtOrAfter(
            @Param("fromInclusive") Instant fromInclusive,
            @Param("status") ScheduleEvent.Status status
    );
}
