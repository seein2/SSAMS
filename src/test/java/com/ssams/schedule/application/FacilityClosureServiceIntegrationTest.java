package com.ssams.schedule.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.schedule.application.FacilityClosureService.ActiveClosure;
import com.ssams.schedule.domain.FacilityClosure;
import com.ssams.schedule.repository.FacilityClosureRepository;
import com.ssams.schedule.repository.HolidaySyncStateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.ssams.schedule.application.ScheduleValidationException.Reason.DUPLICATE_CUSTOM_DATE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_DATE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;

@Import({
        TestcontainersConfiguration.class,
        FacilityClosureServiceIntegrationTest.FixedClockConfiguration.class
})
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class FacilityClosureServiceIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-08-30T00:00:00Z");

    @Autowired
    FacilityClosureService facilityClosureService;

    @MockitoSpyBean
    FacilityClosureRepository closureRepository;

    @Autowired
    HolidaySyncStateRepository syncStateRepository;

    @BeforeEach
    void cleanDatabase() {
        closureRepository.deleteAllInBatch();
        syncStateRepository.deleteAllInBatch();
    }

    @Test
    void scatteredDatesShareOneReasonAndRepeatedDatesAreSavedOnce() {
        // given: 과거 날짜와 다음 달 날짜를 포함하고 한 날짜가 중복된 선택
        LocalDate first = LocalDate.of(2026, 8, 15);
        LocalDate second = LocalDate.of(2026, 9, 3);
        LocalDate third = LocalDate.of(2026, 10, 7);

        // when: 같은 사유로 여러 날짜의 자체 휴관을 한 번에 등록
        int created = facilityClosureService.createCustom(
                List.of(third, first, second, first), "  시설 전체 점검  "
        );

        // then: 중복을 제외한 세 날짜에 정규화한 공통 사유의 ACTIVE CUSTOM만 저장
        assertThat(created).isEqualTo(3);
        assertThat(facilityClosureService.findActiveCustomBetween(first, third))
                .extracting(ActiveClosure::closureDate)
                .containsExactly(first, second, third);
        assertThat(closureRepository.findAll()).hasSize(3).allSatisfy(closure -> {
            assertThat(closure.getName()).isEqualTo("시설 전체 점검");
            assertThat(closure.getSource()).isEqualTo(FacilityClosure.Source.CUSTOM);
            assertThat(closure.isActive()).isTrue();
        });
    }

    @Test
    void activeDateConflictRollsBackNewDatesAndInactiveChanges() {
        // given: 새 날짜 뒤에 비활성 자체 휴관과 이미 활성인 자체 휴관이 있는 요청
        LocalDate newDate = LocalDate.of(2026, 9, 1);
        LocalDate inactiveDate = newDate.plusDays(1);
        LocalDate activeDate = newDate.plusDays(2);
        long inactiveId = createCustom(inactiveDate, "취소한 기존 점검");
        facilityClosureService.deactivateCustom(inactiveId);
        long activeId = createCustom(activeDate, "진행할 기존 점검");

        // when: 세 날짜 모두에 새로운 공통 사유를 적용해 등록
        // then: 활성 날짜 충돌을 알리고 새 행 생성과 비활성 행 변경을 모두 취소
        assertThatThrownBy(() -> facilityClosureService.createCustom(
                List.of(activeDate, newDate, inactiveDate), "새 점검"
        )).isInstanceOfSatisfying(ScheduleValidationException.class, exception -> {
            assertThat(exception.getReason()).isEqualTo(DUPLICATE_CUSTOM_DATE);
            assertThat(exception.getConflictDate()).isEqualTo(activeDate);
        });
        assertThat(closureRepository.count()).isEqualTo(2);
        FacilityClosure inactive = closureRepository.findById(inactiveId).orElseThrow();
        assertThat(inactive.isActive()).isFalse();
        assertThat(inactive.getName()).isEqualTo("취소한 기존 점검");
        assertThat(closureRepository.findById(activeId).orElseThrow().getName())
                .isEqualTo("진행할 기존 점검");
        assertThat(facilityClosureService.findActiveOn(newDate)).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("invalidDateSelections")
    void invalidDateSelectionRejectsEntireRequest(List<LocalDate> dates) {
        // given: 날짜 누락·잘못된 연도·최대 선택 개수 초과 중 하나가 포함된 요청
        String name = "시설 점검";

        // when: 유효하지 않은 날짜 목록으로 자체 휴관을 등록
        // then: 날짜 검증 오류로 요청 전체를 거부하고 휴관 행을 저장하지 않음
        assertThatThrownBy(() -> facilityClosureService.createCustom(dates, name))
                .isInstanceOfSatisfying(ScheduleValidationException.class,
                        exception -> assertThat(exception.getReason()).isEqualTo(INVALID_DATE));
        assertThat(closureRepository.count()).isZero();
    }

    @ParameterizedTest
    @MethodSource("invalidNames")
    void invalidSharedReasonRejectsEntireRequest(String name) {
        // given: 누락·공백·100자 초과 중 하나인 사유와 유효한 두 날짜
        List<LocalDate> dates = List.of(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 3));

        // when: 잘못된 공통 사유로 두 날짜의 자체 휴관을 등록
        // then: 사유 검증 오류로 요청 전체를 거부하고 휴관 행을 저장하지 않음
        assertThatThrownBy(() -> facilityClosureService.createCustom(dates, name))
                .isInstanceOfSatisfying(ScheduleValidationException.class,
                        exception -> assertThat(exception.getReason()).isEqualTo(INVALID_NAME));
        assertThat(closureRepository.count()).isZero();
    }

    @Test
    void storageFailureRollsBackInsertedClosuresAndReactivation() {
        // given: 비활성 행과 새 날짜를 함께 저장한 직후 DB 오류가 발생하는 요청
        LocalDate inactiveDate = LocalDate.of(2026, 9, 1);
        long inactiveId = createCustom(inactiveDate, "취소한 점검");
        facilityClosureService.deactivateCustom(inactiveId);
        var originalAnswer = mockingDetails(closureRepository).getMockCreationSettings().getDefaultAnswer();
        doAnswer(invocation -> {
            originalAnswer.answer(invocation);
            closureRepository.flush();
            throw new DataIntegrityViolationException("simulated closure storage failure");
        }).when(closureRepository).saveAll(any());

        // when: 비활성 휴관을 재활성화하며 새 날짜에도 같은 사유를 저장
        // then: 실제 저장 후 오류가 나도 새 행과 기존 행 변경이 모두 롤백
        assertThatThrownBy(() -> facilityClosureService.createCustom(
                List.of(inactiveDate, inactiveDate.plusDays(1)), "새 점검"
        )).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(closureRepository.count()).isEqualTo(1);
        FacilityClosure inactive = closureRepository.findById(inactiveId).orElseThrow();
        assertThat(inactive.isActive()).isFalse();
        assertThat(inactive.getName()).isEqualTo("취소한 점검");
    }

    @ParameterizedTest
    @MethodSource("overlappingDateRequests")
    void concurrentRequestsSaveOnlyTheCompleteWinningDateSet(List<LocalDate> secondDates)
            throws Exception {
        // given: 같은 첫 날짜를 모두 미등록으로 조회한 동일 또는 일부 날짜가 겹치는 두 요청
        LocalDate sharedDate = LocalDate.of(2026, 9, 1);
        List<LocalDate> firstDates = List.of(sharedDate, sharedDate.plusDays(2));
        CountDownLatch initialReads = new CountDownLatch(2);
        var originalAnswer = mockingDetails(closureRepository).getMockCreationSettings().getDefaultAnswer();
        doAnswer(invocation -> {
            Object result = originalAnswer.answer(invocation);
            initialReads.countDown();
            if (!initialReads.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("concurrent closure requests did not start in time");
            }
            return result;
        }).when(closureRepository).findBySourceAndDateForUpdate(
                eq(FacilityClosure.Source.CUSTOM), eq(sharedDate)
        );
        var executor = Executors.newFixedThreadPool(2);

        // when: 두 트랜잭션이 공통 날짜의 잠금 조회 후 각 날짜 목록을 동시에 등록
        List<Integer> results;
        try {
            var first = executor.submit(() -> createConcurrently(firstDates, "첫 요청"));
            var second = executor.submit(() -> createConcurrently(secondDates, "둘째 요청"));
            results = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        // then: 한 요청만 전체 성공하고 겹친 날짜 중복이나 실패한 요청의 일부 행은 남지 않음
        assertThat(results).containsExactlyInAnyOrder(2, 0);
        List<LocalDate> winningDates = results.getFirst() == 2 ? firstDates : secondDates;
        String winningName = results.getFirst() == 2 ? "첫 요청" : "둘째 요청";
        assertThat(closureRepository.findAll())
                .extracting(FacilityClosure::getClosureDate)
                .containsExactlyInAnyOrderElementsOf(winningDates);
        assertThat(closureRepository.findAll()).allSatisfy(closure -> {
            assertThat(closure.getName()).isEqualTo(winningName);
            assertThat(closure.getSource()).isEqualTo(FacilityClosure.Source.CUSTOM);
            assertThat(closure.isActive()).isTrue();
        });
    }

    @Test
    void customClosureCanBeManagedWithoutLosingInactiveHistory() {
        // given: 앞뒤 공백이 있는 이름으로 과거 자체 휴관일을 등록
        LocalDate originalDate = LocalDate.of(2026, 8, 15);
        long closureId = createCustom(originalDate, "  시설 정비  ");

        // when: 이름과 날짜를 바꾸고 비활성화한 뒤 같은 날짜로 다시 등록
        LocalDate changedDate = LocalDate.of(2026, 8, 16);
        facilityClosureService.updateCustom(closureId, changedDate, "여과기 정비");
        facilityClosureService.deactivateCustom(closureId);
        long reactivatedId = createCustom(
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
        long firstId = createCustom(firstDate, "첫 휴관");
        createCustom(secondDate, "둘째 휴관");

        // when: 첫 날짜를 중복 등록하고 첫 행을 둘째 날짜로 이동
        // then: 두 경로 모두 source/date 유일성 계약으로 거부하고 기존 값은 유지
        assertThatThrownBy(() -> createCustom(firstDate, "중복 휴관"))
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
        long customId = createCustom(sharedDate, "시설 전체 점검");
        long inactiveId = createCustom(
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
        long customId = createCustom(customDate, "시설 점검");
        closureRepository.save(FacilityClosure.createOfficial(
                customDate.plusDays(1),
                "공식 공휴일",
                NOW
        ));
        long inactiveId = createCustom(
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
        long closureId = createCustom(closureDate, "시설 점검");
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

    private static Stream<Arguments> invalidDateSelections() {
        LocalDate date = LocalDate.of(2026, 9, 1);
        return Stream.of(
                Arguments.of((Object) null),
                Arguments.of(List.of()),
                Arguments.of(Arrays.asList(date, null)),
                Arguments.of(List.of(date, LocalDate.of(999, 12, 31))),
                Arguments.of(List.of(date, LocalDate.of(10000, 1, 1))),
                Arguments.of(IntStream.rangeClosed(0, FacilityClosureService.MAX_CLOSURE_DATES)
                        .mapToObj(date::plusDays).toList())
        );
    }

    private static Stream<String> invalidNames() {
        return Stream.of(null, "   ", "가".repeat(101));
    }

    private static Stream<List<LocalDate>> overlappingDateRequests() {
        LocalDate sharedDate = LocalDate.of(2026, 9, 1);
        return Stream.of(
                List.of(sharedDate.plusDays(2), sharedDate),
                List.of(sharedDate.plusDays(4), sharedDate)
        );
    }

    private int createConcurrently(List<LocalDate> dates, String name) {
        try {
            return facilityClosureService.createCustom(dates, name);
        } catch (ScheduleValidationException exception) {
            assertThat(exception.getReason()).isEqualTo(DUPLICATE_CUSTOM_DATE);
            return 0;
        } catch (DataIntegrityViolationException | PessimisticLockingFailureException exception) {
            return 0;
        }
    }

    private long createCustom(LocalDate date, String name) {
        assertThat(facilityClosureService.createCustom(List.of(date), name)).isEqualTo(1);
        return facilityClosureService.findActiveOn(date).stream()
                .filter(closure -> closure.source() == FacilityClosure.Source.CUSTOM)
                .findFirst()
                .orElseThrow()
                .id();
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
