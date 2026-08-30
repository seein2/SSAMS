package com.ssams.schedule.application;

import com.ssams.schedule.application.KasiHolidayClient.OfficialHoliday;
import com.ssams.schedule.domain.HolidaySyncState;
import com.ssams.schedule.domain.HolidaySyncState.FailureCode;
import com.ssams.schedule.repository.HolidaySyncStateRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;

import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_YEAR;

@Service
public class OfficialHolidaySyncService {

    private final KasiHolidayClient holidayClient;
    private final OfficialHolidaySyncWriter syncWriter;
    private final HolidaySyncStateRepository syncStateRepository;
    private final Clock clock;
    private final ConcurrentMap<Integer, ReentrantLock> yearLocks = new ConcurrentHashMap<>();

    public OfficialHolidaySyncService(
            KasiHolidayClient holidayClient,
            OfficialHolidaySyncWriter syncWriter,
            HolidaySyncStateRepository syncStateRepository,
            Clock clock
    ) {
        this.holidayClient = holidayClient;
        this.syncWriter = syncWriter;
        this.syncStateRepository = syncStateRepository;
        this.clock = clock;
    }

    public SyncResult syncYear(int year) {
        requireYear(year);
        ReentrantLock yearLock = yearLocks.computeIfAbsent(year, ignored -> new ReentrantLock());
        yearLock.lock();
        try {
            return synchronizeLocked(year);
        } finally {
            yearLock.unlock();
        }
    }

    @Transactional(readOnly = true)
    public Optional<HolidaySyncStatus> findStatus(int year) {
        requireYear(year);
        return syncStateRepository.findById(year).map(OfficialHolidaySyncService::toStatus);
    }

    private SyncResult synchronizeLocked(int year) {
        Instant attemptedAt = clock.instant();
        try {
            syncWriter.recordAttempt(year, attemptedAt);
        } catch (RuntimeException exception) {
            throw new OfficialHolidaySyncException(FailureCode.STORAGE_ERROR);
        }

        List<OfficialHoliday> holidays;
        try {
            holidays = holidayClient.fetchYear(year);
        } catch (KasiHolidayClient.ClientException exception) {
            return fail(year, attemptedAt, exception.failureCode());
        } catch (RuntimeException exception) {
            return fail(year, attemptedAt, FailureCode.UNEXPECTED_ERROR);
        }

        Instant completedAt = clock.instant();
        if (completedAt.isBefore(attemptedAt)) {
            completedAt = attemptedAt;
        }
        try {
            syncWriter.synchronizeYear(year, holidays, completedAt);
            return new SyncResult(year, true, null, holidays.size(), attemptedAt);
        } catch (RuntimeException exception) {
            return fail(year, attemptedAt, FailureCode.STORAGE_ERROR);
        }
    }

    private SyncResult fail(int year, Instant attemptedAt, FailureCode failureCode) {
        try {
            syncWriter.recordFailure(year, failureCode);
        } catch (RuntimeException exception) {
            throw new OfficialHolidaySyncException(FailureCode.STORAGE_ERROR);
        }
        return new SyncResult(year, false, failureCode, 0, attemptedAt);
    }

    private static HolidaySyncStatus toStatus(HolidaySyncState state) {
        return new HolidaySyncStatus(
                state.getSyncYear(),
                state.getLastAttemptAt(),
                state.getLastSuccessAt(),
                state.getLastFailureCode()
        );
    }

    private static void requireYear(int year) {
        try {
            HolidaySyncState.requireYear(year);
        } catch (IllegalArgumentException exception) {
            throw new ScheduleValidationException(INVALID_YEAR);
        }
    }

    public record SyncResult(
            int year,
            boolean successful,
            FailureCode failureCode,
            int activeHolidayCount,
            Instant attemptedAt
    ) {
    }

    public record HolidaySyncStatus(
            int year,
            Instant lastAttemptAt,
            Instant lastSuccessAt,
            FailureCode lastFailureCode
    ) {
    }
}
