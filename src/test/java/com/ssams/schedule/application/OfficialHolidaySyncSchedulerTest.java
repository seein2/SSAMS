package com.ssams.schedule.application;

import com.ssams.schedule.domain.HolidaySyncState.FailureCode;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OfficialHolidaySyncSchedulerTest {

    @Test
    void schedulerAlwaysIncludesCurrentAndNextBusinessYearAndContinuesAfterFailure() {
        // given: UTC로는 전년도지만 KST로는 2027년인 시각과 yearsAhead 최소값 1
        OfficialHolidaySyncService syncService = mock(OfficialHolidaySyncService.class);
        OfficialHolidayProperties properties = new OfficialHolidayProperties();
        properties.setServiceKey("test-key");
        properties.setYearsAhead(1);
        Clock clock = Clock.fixed(
                Instant.parse("2026-12-31T15:30:00Z"),
                ZoneOffset.UTC
        );
        when(syncService.syncYear(2027)).thenThrow(
                new OfficialHolidaySyncException(FailureCode.STORAGE_ERROR)
        );
        OfficialHolidaySyncScheduler scheduler = new OfficialHolidaySyncScheduler(
                syncService,
                properties,
                clock,
                Runnable::run
        );

        // when: 예약 동기화 실행
        scheduler.synchronizeConfiguredYears();

        // then: 현재 연도 실패와 무관하게 다음 연도까지 순서대로 항상 시도
        var ordered = inOrder(syncService);
        ordered.verify(syncService).syncYear(2027);
        ordered.verify(syncService).syncYear(2028);
        ordered.verifyNoMoreInteractions();
    }

    @Test
    void startupSubmitsWorkAndSynchronizesOnlyYearsWithoutSuccessfulCache() {
        // given: 현재 연도는 성공 이력이 없고 다음 연도는 이미 성공한 캐시와 작업을 보관하는 실행기
        OfficialHolidaySyncService syncService = mock(OfficialHolidaySyncService.class);
        OfficialHolidayProperties properties = configuredProperties();
        CapturingTaskExecutor taskExecutor = new CapturingTaskExecutor();
        Clock clock = fixedKstYear2027();
        when(syncService.findStatus(2027)).thenReturn(Optional.empty());
        when(syncService.findStatus(2028)).thenReturn(Optional.of(
                new OfficialHolidaySyncService.HolidaySyncStatus(
                        2028,
                        Instant.parse("2027-01-01T00:00:00Z"),
                        Instant.parse("2027-01-01T00:00:01Z"),
                        null
                )
        ));
        OfficialHolidaySyncScheduler scheduler = new OfficialHolidaySyncScheduler(
                syncService,
                properties,
                clock,
                taskExecutor
        );

        // when: 애플리케이션 준비 완료 동작을 호출한 뒤 제출된 작업을 별도로 실행
        scheduler.synchronizeMissingConfiguredYearsAfterStartup();

        // then: 시작 흐름에서는 DB를 조회하지 않고 작업 실행 후 누락된 현재 연도만 동기화
        verifyNoInteractions(syncService);
        assertThat(taskExecutor.task).isNotNull();
        taskExecutor.task.run();
        verify(syncService).findStatus(2027);
        verify(syncService).findStatus(2028);
        verify(syncService).syncYear(2027);
        verify(syncService, never()).syncYear(2028);
    }

    @Test
    void blankServiceKeySkipsStartupAndDailySynchronization() {
        // given: 공공데이터 인증키가 설정되지 않은 실행 환경
        OfficialHolidaySyncService syncService = mock(OfficialHolidaySyncService.class);
        CapturingTaskExecutor taskExecutor = new CapturingTaskExecutor();
        OfficialHolidaySyncScheduler scheduler = new OfficialHolidaySyncScheduler(
                syncService,
                new OfficialHolidayProperties(),
                fixedKstYear2027(),
                taskExecutor
        );

        // when: 시작 시 초기화와 일일 예약 동기화를 모두 호출
        scheduler.synchronizeMissingConfiguredYearsAfterStartup();
        scheduler.synchronizeConfiguredYears();

        // then: 외부 API 호출이나 동기화 상태 변경을 유발할 작업을 제출하지 않음
        assertThat(taskExecutor.task).isNull();
        verifyNoInteractions(syncService);
    }

    @Test
    void rejectedStartupTaskDoesNotFailApplicationReadyHandling() {
        // given: 애플리케이션 종료 등으로 새 작업을 거부하는 비동기 실행기
        OfficialHolidaySyncService syncService = mock(OfficialHolidaySyncService.class);
        TaskExecutor rejectingExecutor = task -> {
            throw new IllegalStateException("executor is shutting down");
        };
        OfficialHolidaySyncScheduler scheduler = new OfficialHolidaySyncScheduler(
                syncService,
                configuredProperties(),
                fixedKstYear2027(),
                rejectingExecutor
        );

        // when: 애플리케이션 준비 완료 이벤트에서 초기 동기화를 제출하고 예외를 수집
        Throwable thrown = catchThrowable(
                scheduler::synchronizeMissingConfiguredYearsAfterStartup
        );

        // then: 실행기 거부가 서버 시작 흐름으로 전파되지 않음
        assertThat(thrown).isNull();
        verifyNoInteractions(syncService);
    }

    @Test
    void startupContinuesCheckingNextYearWhenCurrentYearStatusLookupFails() {
        // given: 현재 연도 상태 조회는 실패하지만 다음 연도에는 성공 이력이 없는 저장소
        OfficialHolidaySyncService syncService = mock(OfficialHolidaySyncService.class);
        when(syncService.findStatus(2027)).thenThrow(new IllegalStateException("db unavailable"));
        when(syncService.findStatus(2028)).thenReturn(Optional.empty());
        OfficialHolidaySyncScheduler scheduler = new OfficialHolidaySyncScheduler(
                syncService,
                configuredProperties(),
                fixedKstYear2027(),
                Runnable::run
        );

        // when: 시작 후 누락 캐시 동기화를 실행
        scheduler.synchronizeMissingConfiguredYearsAfterStartup();

        // then: 현재 연도 실패가 다음 연도 확인과 동기화를 막지 않음
        verify(syncService).findStatus(2028);
        verify(syncService).syncYear(2028);
    }

    private static OfficialHolidayProperties configuredProperties() {
        OfficialHolidayProperties properties = new OfficialHolidayProperties();
        properties.setServiceKey("test-key");
        properties.setYearsAhead(1);
        return properties;
    }

    private static Clock fixedKstYear2027() {
        return Clock.fixed(
                Instant.parse("2026-12-31T15:30:00Z"),
                ZoneOffset.UTC
        );
    }

    private static final class CapturingTaskExecutor implements TaskExecutor {

        private Runnable task;

        @Override
        public void execute(Runnable task) {
            this.task = task;
        }
    }
}
