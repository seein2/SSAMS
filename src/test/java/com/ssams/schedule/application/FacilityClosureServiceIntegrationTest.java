package com.ssams.schedule.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.schedule.application.FacilityClosureService.ActiveClosure;
import com.ssams.schedule.domain.FacilityClosure;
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

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static com.ssams.schedule.application.ScheduleValidationException.Reason.DUPLICATE_CUSTOM_DATE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({
        TestcontainersConfiguration.class,
        FacilityClosureServiceIntegrationTest.FixedClockConfiguration.class
})
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class FacilityClosureServiceIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-08-30T00:00:00Z");

    @Autowired
    FacilityClosureService facilityClosureService;

    @Autowired
    FacilityClosureRepository closureRepository;

    @Autowired
    HolidaySyncStateRepository syncStateRepository;

    @BeforeEach
    void cleanDatabase() {
        closureRepository.deleteAllInBatch();
        syncStateRepository.deleteAllInBatch();
    }

    @Test
    void customClosureCanBeManagedWithoutLosingInactiveHistory() {
        // given: 앞뒤 공백이 있는 이름으로 과거 자체 휴관일을 등록
        LocalDate originalDate = LocalDate.of(2026, 8, 15);
        long closureId = facilityClosureService.createCustom(originalDate, "  시설 정비  ");

        // when: 이름과 날짜를 바꾸고 비활성화한 뒤 같은 날짜로 다시 등록
        LocalDate changedDate = LocalDate.of(2026, 8, 16);
        facilityClosureService.updateCustom(closureId, changedDate, "여과기 정비");
        facilityClosureService.deactivateCustom(closureId);
        long reactivatedId = facilityClosureService.createCustom(
                changedDate,
                "재개장 전 점검"
        );
        FacilityClosure stored = closureRepository.findById(closureId).orElseThrow();

        // then: 물리 삭제 없이 같은 행을 재활성화하고 정규화한 최신 값과 이력을 유지
        assertThat(reactivatedId).isEqualTo(closureId);
        assertThat(stored.getClosureDate()).isEqualTo(changedDate);
        assertThat(stored.getName()).isEqualTo("재개장 전 점검");
        assertThat(stored.getStatus()).isEqualTo(FacilityClosure.Status.ACTIVE);
        assertThat(closureRepository.count()).isEqualTo(1);
    }

    @Test
    void activeDuplicateAndUpdateDateConflictAreRejected() {
        // given: 서로 다른 날짜에 등록된 ACTIVE 자체 휴관일 두 건
        LocalDate firstDate = LocalDate.of(2026, 9, 1);
        LocalDate secondDate = LocalDate.of(2026, 9, 2);
        long firstId = facilityClosureService.createCustom(firstDate, "첫 휴관");
        facilityClosureService.createCustom(secondDate, "둘째 휴관");

        // when: 첫 날짜를 중복 등록하고 첫 행을 둘째 날짜로 이동
        // then: 두 경로 모두 source/date 유일성 계약으로 거부하고 기존 값은 유지
        assertThatThrownBy(() -> facilityClosureService.createCustom(firstDate, "중복 휴관"))
                .isInstanceOfSatisfying(
                        ScheduleValidationException.class,
                        exception -> assertThat(exception.getReason())
                                .isEqualTo(DUPLICATE_CUSTOM_DATE)
                );
        assertThatThrownBy(() -> facilityClosureService.updateCustom(
                firstId,
                secondDate,
                "충돌 이동"
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(DUPLICATE_CUSTOM_DATE)
        );
        assertThat(closureRepository.findById(firstId).orElseThrow().getClosureDate())
                .isEqualTo(firstDate);
    }

    @Test
    void officialAndCustomClosuresCoexistAndRangeQueriesUseOnlyActiveCache() {
        // given: 같은 날 공식·자체 ACTIVE 휴관, 다음 날 INACTIVE 자체 휴관
        LocalDate sharedDate = LocalDate.of(2026, 10, 3);
        FacilityClosure official = closureRepository.save(FacilityClosure.createOfficial(
                sharedDate,
                "개천절",
                NOW
        ));
        long customId = facilityClosureService.createCustom(sharedDate, "시설 전체 점검");
        long inactiveId = facilityClosureService.createCustom(
                sharedDate.plusDays(1),
                "취소된 점검"
        );
        facilityClosureService.deactivateCustom(inactiveId);

        // when: 해당 날짜, 범위, 쓰기 잠금 경로에서 휴관일 캐시를 조회
        List<ActiveClosure> onDate = facilityClosureService.findActiveOn(sharedDate);
        List<ActiveClosure> inRange = facilityClosureService.findActiveBetween(
                sharedDate.minusDays(1),
                sharedDate.plusDays(1)
        );
        List<ActiveClosure> locked = facilityClosureService.findActiveOnForUpdate(sharedDate);

        // then: 외부 호출 없이 두 source를 모두 반환하고 INACTIVE 행은 제외
        assertThat(onDate).extracting(ActiveClosure::id)
                .containsExactly(customId, official.getId());
        assertThat(inRange).isEqualTo(onDate);
        assertThat(locked).isEqualTo(onDate);
        assertThat(onDate).extracting(ActiveClosure::source)
                .containsExactly(FacilityClosure.Source.CUSTOM, FacilityClosure.Source.OFFICIAL);
    }

    @Test
    void customRangeQueryExcludesOfficialAndInactiveClosures() {
        // given: 같은 달에 ACTIVE 자체 휴관·공식 공휴일과 INACTIVE 자체 휴관이 함께 저장됨
        LocalDate customDate = LocalDate.of(2026, 10, 10);
        long customId = facilityClosureService.createCustom(customDate, "시설 점검");
        closureRepository.save(FacilityClosure.createOfficial(
                customDate.plusDays(1),
                "공식 공휴일",
                NOW
        ));
        long inactiveId = facilityClosureService.createCustom(
                customDate.plusDays(2),
                "취소된 점검"
        );
        facilityClosureService.deactivateCustom(inactiveId);

        // when: 전용 관리 화면이 표시할 월 범위의 ACTIVE 자체 휴관만 조회
        List<ActiveClosure> customClosures = facilityClosureService.findActiveCustomBetween(
                LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 31)
        );

        // then: 수정 가능한 ACTIVE 자체 휴관만 날짜순으로 반환
        assertThat(customClosures).extracting(ActiveClosure::id)
                .containsExactly(customId);
        assertThat(customClosures).extracting(ActiveClosure::source)
                .containsOnly(FacilityClosure.Source.CUSTOM);
    }

    @Test
    void officialClosureCannotBeChangedThroughCustomOperations() {
        // given: 공식 API 동기화가 만든 휴관일 한 건
        FacilityClosure official = closureRepository.save(FacilityClosure.createOfficial(
                LocalDate.of(2026, 12, 25),
                "기독탄신일",
                NOW
        ));

        // when: CUSTOM 전용 수정과 비활성화를 공식 휴관일 ID로 요청
        // then: 두 작업 모두 공식 캐시를 변경하지 못하고 공통 일정 미존재로 처리
        assertThatThrownBy(() -> facilityClosureService.updateCustom(
                official.getId(),
                LocalDate.of(2026, 12, 24),
                "변조"
        )).isInstanceOf(ScheduleNotFoundException.class);
        assertThatThrownBy(() -> facilityClosureService.deactivateCustom(official.getId()))
                .isInstanceOf(ScheduleNotFoundException.class);
        assertThat(closureRepository.findById(official.getId()).orElseThrow().isActive()).isTrue();
    }

    @Test
    void staleUpdateCannotReactivateDeactivatedCustomClosure() {
        // given: 관리 화면이 열린 뒤 삭제되어 INACTIVE가 된 자체 휴관일
        LocalDate closureDate = LocalDate.of(2026, 11, 1);
        long closureId = facilityClosureService.createCustom(closureDate, "시설 점검");
        facilityClosureService.deactivateCustom(closureId);

        // when: 삭제 전에 열린 수정 폼으로 날짜와 이름을 변경
        // then: 미존재 처리하며 명시적인 재등록 없이 휴관일을 되살리지 않음
        assertThatThrownBy(() -> facilityClosureService.updateCustom(
                closureId,
                closureDate.plusDays(1),
                "오래된 수정 요청"
        )).isInstanceOf(ScheduleNotFoundException.class);
        FacilityClosure stored = closureRepository.findById(closureId).orElseThrow();
        assertThat(stored.getClosureDate()).isEqualTo(closureDate);
        assertThat(stored.getName()).isEqualTo("시설 점검");
        assertThat(stored.getStatus()).isEqualTo(FacilityClosure.Status.INACTIVE);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedFacilityClosureClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
