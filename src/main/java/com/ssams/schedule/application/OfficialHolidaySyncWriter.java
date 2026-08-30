package com.ssams.schedule.application;

import com.ssams.schedule.application.KasiHolidayClient.OfficialHoliday;
import com.ssams.schedule.domain.FacilityClosure;
import com.ssams.schedule.domain.HolidaySyncState;
import com.ssams.schedule.domain.HolidaySyncState.FailureCode;
import com.ssams.schedule.repository.FacilityClosureRepository;
import com.ssams.schedule.repository.HolidaySyncStateRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.Month;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class OfficialHolidaySyncWriter {

    private final FacilityClosureRepository closureRepository;
    private final HolidaySyncStateRepository syncStateRepository;

    public OfficialHolidaySyncWriter(
            FacilityClosureRepository closureRepository,
            HolidaySyncStateRepository syncStateRepository
    ) {
        this.closureRepository = closureRepository;
        this.syncStateRepository = syncStateRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordAttempt(int year, Instant attemptedAt) {
        HolidaySyncState state = syncStateRepository.findBySyncYearForUpdate(year)
                .orElseGet(() -> HolidaySyncState.start(year, attemptedAt));
        state.recordAttempt(attemptedAt);
        syncStateRepository.save(state);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void synchronizeYear(
            int year,
            List<OfficialHoliday> holidays,
            Instant syncedAt
    ) {
        HolidaySyncState.requireYear(year);
        if (holidays == null || holidays.isEmpty() || syncedAt == null) {
            throw new IllegalArgumentException("complete holiday snapshot is required");
        }

        Map<LocalDate, OfficialHoliday> incomingByDate = new HashMap<>();
        for (OfficialHoliday holiday : holidays) {
            if (holiday == null
                    || holiday.date() == null
                    || holiday.date().getYear() != year
                    || incomingByDate.putIfAbsent(holiday.date(), holiday) != null) {
                throw new IllegalArgumentException("holiday snapshot is invalid");
            }
        }

        LocalDate firstDate = LocalDate.of(year, Month.JANUARY, 1);
        LocalDate lastDate = LocalDate.of(year, Month.DECEMBER, 31);
        List<FacilityClosure> existing = closureRepository.findAllBySourceBetweenForUpdate(
                FacilityClosure.Source.OFFICIAL,
                firstDate,
                lastDate
        );
        Set<LocalDate> synchronizedDates = new HashSet<>();
        for (FacilityClosure closure : existing) {
            OfficialHoliday holiday = incomingByDate.get(closure.getClosureDate());
            if (holiday == null) {
                closure.markOfficialMissing(syncedAt);
            } else {
                closure.syncOfficial(holiday.name(), syncedAt);
                synchronizedDates.add(holiday.date());
            }
        }

        List<FacilityClosure> additions = new ArrayList<>();
        for (OfficialHoliday holiday : holidays) {
            if (!synchronizedDates.contains(holiday.date())) {
                additions.add(FacilityClosure.createOfficial(
                        holiday.date(),
                        holiday.name(),
                        syncedAt
                ));
            }
        }
        closureRepository.saveAll(additions);

        HolidaySyncState state = syncStateRepository.findBySyncYearForUpdate(year)
                .orElseThrow(() -> new IllegalStateException("sync attempt state is missing"));
        state.recordSuccess(syncedAt);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(int year, FailureCode failureCode) {
        HolidaySyncState state = syncStateRepository.findBySyncYearForUpdate(year)
                .orElseThrow(() -> new IllegalStateException("sync attempt state is missing"));
        state.recordFailure(failureCode);
    }
}
