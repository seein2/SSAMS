package com.ssams.schedule.application;

import com.ssams.schedule.domain.HolidaySyncState;
import com.ssams.schedule.domain.HolidaySyncState.FailureCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.ZoneId;

@Component
public class OfficialHolidaySyncScheduler {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");
    private static final Logger log = LoggerFactory.getLogger(
            OfficialHolidaySyncScheduler.class
    );

    private final OfficialHolidaySyncService syncService;
    private final OfficialHolidayProperties properties;
    private final Clock clock;
    private final TaskExecutor syncExecutor;

    public OfficialHolidaySyncScheduler(
            OfficialHolidaySyncService syncService,
            OfficialHolidayProperties properties,
            Clock clock,
            @Qualifier(OfficialHolidayConfiguration.SYNC_EXECUTOR)
            TaskExecutor syncExecutor
    ) {
        this.syncService = syncService;
        this.properties = properties;
        this.clock = clock;
        this.syncExecutor = syncExecutor;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void synchronizeMissingConfiguredYearsAfterStartup() {
        if (!isConfigured()) {
            log.warn("Official holiday synchronization is disabled because the service key is missing");
            return;
        }
        try {
            syncExecutor.execute(this::synchronizeMissingConfiguredYears);
        } catch (RuntimeException exception) {
            log.warn("Official holiday startup synchronization could not be scheduled");
        }
    }

    @Scheduled(
            cron = "${ssams.schedule.official-holiday.sync-cron:0 0 3 * * *}",
            zone = "Asia/Seoul"
    )
    public void synchronizeConfiguredYears() {
        if (!isConfigured()) {
            return;
        }
        synchronizeConfiguredYears(false);
    }

    private void synchronizeMissingConfiguredYears() {
        synchronizeConfiguredYears(true);
    }

    private void synchronizeConfiguredYears(boolean onlyMissing) {
        int currentYear = clock.instant().atZone(BUSINESS_ZONE).getYear();
        long configuredLastYear = (long) currentYear + properties.getYearsAhead();
        int lastYear = (int) Math.min(configuredLastYear, HolidaySyncState.MAX_SYNC_YEAR);
        for (int year = currentYear; year <= lastYear; year++) {
            try {
                boolean synchronizedBefore = onlyMissing
                        && syncService.findStatus(year)
                        .map(status -> status.lastSuccessAt() != null)
                        .orElse(false);
                if (!synchronizedBefore) {
                    OfficialHolidaySyncService.SyncResult result = syncService.syncYear(year);
                    if (result == null || !result.successful()) {
                        FailureCode failureCode = result == null || result.failureCode() == null
                                ? FailureCode.UNEXPECTED_ERROR
                                : result.failureCode();
                        log.warn(
                                "Official holiday synchronization failed for year {} with code {}",
                                year,
                                failureCode
                        );
                    }
                }
            } catch (RuntimeException exception) {
                FailureCode failureCode = exception instanceof OfficialHolidaySyncException syncException
                        ? syncException.getFailureCode()
                        : FailureCode.UNEXPECTED_ERROR;
                log.warn(
                        "Official holiday synchronization failed for year {} with code {}",
                        year,
                        failureCode
                );
            }
        }
    }

    private boolean isConfigured() {
        return !properties.getServiceKey().isBlank();
    }

}
