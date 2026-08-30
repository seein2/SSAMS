package com.ssams.schedule.repository;

import com.ssams.schedule.domain.HolidaySyncState;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface HolidaySyncStateRepository extends JpaRepository<HolidaySyncState, Integer> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT state
            FROM HolidaySyncState state
            WHERE state.syncYear = :syncYear
            """)
    Optional<HolidaySyncState> findBySyncYearForUpdate(
            @Param("syncYear") int syncYear
    );
}
