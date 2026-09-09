package com.ssams.schedule.application;

import com.ssams.schedule.domain.FacilityClosure;
import com.ssams.schedule.repository.FacilityClosureRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static com.ssams.schedule.application.ScheduleValidationException.Reason.DUPLICATE_CUSTOM_DATE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_DATE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_NAME;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_RANGE;

@Service
public class FacilityClosureService {

    public static final int MAX_CLOSURE_DATES = 100;

    private final FacilityClosureRepository closureRepository;

    public FacilityClosureService(FacilityClosureRepository closureRepository) {
        this.closureRepository = closureRepository;
    }

    @Transactional
    public int createCustom(List<LocalDate> closureDates, String name) {
        if (closureDates == null || closureDates.isEmpty()) {
            throw new ScheduleValidationException(INVALID_DATE);
        }
        List<LocalDate> requiredDates = closureDates.stream()
                .map(FacilityClosureService::requireDate)
                .distinct()
                .sorted()
                .toList();
        if (requiredDates.size() > MAX_CLOSURE_DATES) {
            throw new ScheduleValidationException(INVALID_DATE);
        }
        String normalizedName = normalizeName(name);
        List<FacilityClosure> closures = new ArrayList<>();
        for (LocalDate requiredDate : requiredDates) {
            FacilityClosure existing = closureRepository.findBySourceAndDateForUpdate(
                    FacilityClosure.Source.CUSTOM,
                    requiredDate
            ).orElse(null);
            if (existing == null) {
                closures.add(FacilityClosure.createCustom(requiredDate, normalizedName));
            } else {
                if (existing.isActive()) {
                    throw new ScheduleValidationException(DUPLICATE_CUSTOM_DATE, requiredDate);
                }
                existing.changeCustom(requiredDate, normalizedName);
                closures.add(existing);
            }
        }
        closureRepository.saveAll(closures);
        return closures.size();
    }

    @Transactional
    public void updateCustom(long closureId, LocalDate closureDate, String name) {
        LocalDate requiredDate = requireDate(closureDate);
        String normalizedName = normalizeName(name);
        FacilityClosure closure = lockCustom(closureId);
        if (!closure.isActive()) {
            throw new ScheduleNotFoundException();
        }
        FacilityClosure dateOwner = closureRepository.findBySourceAndDateForUpdate(
                FacilityClosure.Source.CUSTOM,
                requiredDate
        ).orElse(null);
        if (dateOwner != null && !dateOwner.getId().equals(closure.getId())) {
            throw new ScheduleValidationException(DUPLICATE_CUSTOM_DATE);
        }
        closure.changeCustom(requiredDate, normalizedName);
    }

    @Transactional
    public void deactivateCustom(long closureId) {
        lockCustom(closureId).deactivateCustom();
    }

    @Transactional(readOnly = true)
    public List<ActiveClosure> findActiveOn(LocalDate closureDate) {
        LocalDate requiredDate = requireDate(closureDate);
        return closureRepository.findAllByDateAndStatus(
                        requiredDate,
                        FacilityClosure.Status.ACTIVE
                )
                .stream()
                .map(FacilityClosureService::toActiveClosure)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ActiveClosure> findActiveBetween(
            LocalDate fromInclusive,
            LocalDate toInclusive
    ) {
        LocalDate requiredFrom = requireDate(fromInclusive);
        LocalDate requiredTo = requireDate(toInclusive);
        if (requiredTo.isBefore(requiredFrom)) {
            throw new ScheduleValidationException(INVALID_RANGE);
        }
        return closureRepository.findAllBetweenAndStatus(
                        requiredFrom,
                        requiredTo,
                        FacilityClosure.Status.ACTIVE
                )
                .stream()
                .map(FacilityClosureService::toActiveClosure)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ActiveClosure> findActiveCustomBetween(
            LocalDate fromInclusive,
            LocalDate toInclusive
    ) {
        return findActiveBetween(fromInclusive, toInclusive).stream()
                .filter(closure -> closure.source() == FacilityClosure.Source.CUSTOM)
                .toList();
    }

    @Transactional
    public List<ActiveClosure> findActiveOnForUpdate(LocalDate closureDate) {
        LocalDate requiredDate = requireDate(closureDate);
        return closureRepository.findAllOnDateForUpdate(requiredDate)
                .stream()
                .filter(FacilityClosure::isActive)
                .map(FacilityClosureService::toActiveClosure)
                .toList();
    }

    private static ActiveClosure toActiveClosure(FacilityClosure closure) {
        return new ActiveClosure(
                closure.getId(),
                closure.getClosureDate(),
                closure.getSource(),
                closure.getName()
        );
    }

    private FacilityClosure lockCustom(long closureId) {
        if (closureId <= 0) {
            throw new ScheduleNotFoundException();
        }
        return closureRepository.findByIdAndSourceForUpdate(
                        closureId,
                        FacilityClosure.Source.CUSTOM
                )
                .orElseThrow(ScheduleNotFoundException::new);
    }

    private static LocalDate requireDate(LocalDate date) {
        if (date == null || date.getYear() < 1000 || date.getYear() > 9999) {
            throw new ScheduleValidationException(INVALID_DATE);
        }
        return date;
    }

    private static String normalizeName(String name) {
        if (name == null) {
            throw new ScheduleValidationException(INVALID_NAME);
        }
        String normalized = name.strip();
        if (normalized.isEmpty() || normalized.length() > 100) {
            throw new ScheduleValidationException(INVALID_NAME);
        }
        return normalized;
    }

    public record ActiveClosure(
            long id,
            LocalDate closureDate,
            FacilityClosure.Source source,
            String name
    ) {
    }

}
