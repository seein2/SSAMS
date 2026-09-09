package com.ssams.schedule.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.schedule.application.KasiHolidayClient.OfficialHoliday;
import com.ssams.schedule.application.OfficialHolidaySyncService.HolidaySyncStatus;
import com.ssams.schedule.application.OfficialHolidaySyncService.SyncResult;
import com.ssams.schedule.domain.FacilityClosure;
import com.ssams.schedule.domain.HolidaySyncState.FailureCode;
import com.ssams.schedule.repository.FacilityClosureRepository;
import com.ssams.schedule.repository.HolidaySyncStateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@Import({
        TestcontainersConfiguration.class,
        OfficialHolidaySyncServiceIntegrationTest.FixedClockConfiguration.class
})
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class OfficialHolidaySyncServiceIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-08-30T01:02:03.123456Z");

    @Autowired
    OfficialHolidaySyncService syncService;

    @Autowired
    FacilityClosureService closureService;

    @Autowired
    FacilityClosureRepository closureRepository;

    @Autowired
    HolidaySyncStateRepository syncStateRepository;

    @MockitoBean
    KasiHolidayClient holidayClient;

    @BeforeEach
    void cleanDatabase() {
        closureRepository.deleteAllInBatch();
        syncStateRepository.deleteAllInBatch();
    }

    @Test
    void completeSnapshotUpsertsOfficialDatesAndDeactivatesOnlyMissingOfficialRows() {
        // given: CUSTOM과 공존하는 첫 공식 스냅샷을 성공적으로 동기화
        LocalDate newYear = LocalDate.of(2026, 1, 1);
        LocalDate marchFirst = LocalDate.of(2026, 3, 1);
        LocalDate childrensDay = LocalDate.of(2026, 5, 5);
        closureService.createCustom(List.of(newYear), "자체 신년 휴관");
        long customId = closureService.findActiveOn(newYear).stream()
                .filter(closure -> closure.source() == FacilityClosure.Source.CUSTOM)
                .findFirst()
                .orElseThrow()
                .id();
        when(holidayClient.fetchYear(2026)).thenReturn(List.of(
                new OfficialHoliday(newYear, "1월 1일"),
                new OfficialHoliday(marchFirst, "삼일절")
        ));
        SyncResult firstResult = syncService.syncYear(2026);

        // when: 이름이 바뀐 기존 날짜와 새 날짜만 포함한 완전한 다음 스냅샷을 동기화
        when(holidayClient.fetchYear(2026)).thenReturn(List.of(
                new OfficialHoliday(newYear, "신정"),
                new OfficialHoliday(childrensDay, "어린이날")
        ));
        SyncResult secondResult = syncService.syncYear(2026);
        List<FacilityClosure> closures = closureRepository.findAll();
        HolidaySyncStatus status = syncService.findStatus(2026).orElseThrow();

        // then: 기존 ID를 upsert하고 누락 OFFICIAL만 비활성화하며 CUSTOM과 성공 상태는 유지
        assertThat(firstResult.successful()).isTrue();
        assertThat(secondResult).isEqualTo(new SyncResult(2026, true, null, 2, NOW));
        assertThat(closures).filteredOn(
                        closure -> closure.getSource() == FacilityClosure.Source.CUSTOM
                )
                .singleElement()
                .satisfies(closure -> {
                    assertThat(closure.getId()).isEqualTo(customId);
                    assertThat(closure.isActive()).isTrue();
                });
        assertThat(closures).filteredOn(
                        closure -> closure.getSource() == FacilityClosure.Source.OFFICIAL
                                && closure.getClosureDate().equals(newYear)
                )
                .singleElement()
                .satisfies(closure -> {
                    assertThat(closure.getName()).isEqualTo("신정");
                    assertThat(closure.isActive()).isTrue();
                    assertThat(closure.getOfficialSyncedAt()).isEqualTo(NOW);
                });
        assertThat(closures).filteredOn(
                        closure -> closure.getSource() == FacilityClosure.Source.OFFICIAL
                                && closure.getClosureDate().equals(marchFirst)
                )
                .singleElement()
                .satisfies(closure -> assertThat(closure.getStatus())
                        .isEqualTo(FacilityClosure.Status.INACTIVE));
        assertThat(closures).filteredOn(
                        closure -> closure.getSource() == FacilityClosure.Source.OFFICIAL
                                && closure.getClosureDate().equals(childrensDay)
                )
                .singleElement()
                .satisfies(closure -> assertThat(closure.isActive()).isTrue());
        assertThat(status).isEqualTo(new HolidaySyncStatus(2026, NOW, NOW, null));
    }

    @Test
    void failedFetchPreservesCachedClosuresAndLastSuccessWhileRecordingSafeCode() {
        // given: 공식 공휴일 캐시와 마지막 성공 시각이 저장된 연도
        LocalDate holidayDate = LocalDate.of(2027, 1, 1);
        when(holidayClient.fetchYear(2027)).thenReturn(List.of(
                new OfficialHoliday(holidayDate, "1월 1일")
        ));
        syncService.syncYear(2027);
        long cachedId = closureRepository.findAll().getFirst().getId();
        when(holidayClient.fetchYear(2027)).thenThrow(
                new KasiHolidayClient.ClientException(FailureCode.NETWORK_ERROR)
        );

        // when: 다음 동기화에서 네트워크 오류가 발생
        SyncResult failed = syncService.syncYear(2027);
        FacilityClosure cached = closureRepository.findById(cachedId).orElseThrow();
        HolidaySyncStatus status = syncService.findStatus(2027).orElseThrow();

        // then: 응답 원문 없이 실패 코드만 기록하고 캐시·마지막 성공은 그대로 유지
        assertThat(failed).isEqualTo(new SyncResult(
                2027,
                false,
                FailureCode.NETWORK_ERROR,
                0,
                NOW
        ));
        assertThat(cached.isActive()).isTrue();
        assertThat(cached.getName()).isEqualTo("1월 1일");
        assertThat(status.lastSuccessAt()).isEqualTo(NOW);
        assertThat(status.lastAttemptAt()).isEqualTo(NOW);
        assertThat(status.lastFailureCode()).isEqualTo(FailureCode.NETWORK_ERROR);
    }

    @Test
    void invalidCompleteSnapshotRollsBackYearReplacementAndRecordsStorageFailure() {
        // given: 한 날짜가 저장된 기존 공식 캐시와 중복 날짜를 가진 잘못된 새 스냅샷
        LocalDate existingDate = LocalDate.of(2028, 1, 1);
        when(holidayClient.fetchYear(2028)).thenReturn(List.of(
                new OfficialHoliday(existingDate, "1월 1일")
        ));
        syncService.syncYear(2028);
        when(holidayClient.fetchYear(2028)).thenReturn(List.of(
                new OfficialHoliday(LocalDate.of(2028, 3, 1), "삼일절"),
                new OfficialHoliday(LocalDate.of(2028, 3, 1), "중복 삼일절")
        ));

        // when: 연도 단위 교체 트랜잭션이 중복 날짜를 발견
        SyncResult failed = syncService.syncYear(2028);

        // then: 교체 전체를 롤백해 기존 캐시를 유지하고 안전한 저장 실패만 기록
        assertThat(failed.failureCode()).isEqualTo(FailureCode.STORAGE_ERROR);
        assertThat(closureRepository.findAll())
                .singleElement()
                .satisfies(closure -> {
                    assertThat(closure.getClosureDate()).isEqualTo(existingDate);
                    assertThat(closure.isActive()).isTrue();
                });
        assertThat(syncService.findStatus(2028).orElseThrow().lastFailureCode())
                .isEqualTo(FailureCode.STORAGE_ERROR);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedOfficialHolidayClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
