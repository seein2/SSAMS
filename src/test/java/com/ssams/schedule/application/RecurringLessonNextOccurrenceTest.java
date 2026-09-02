package com.ssams.schedule.application;

import com.ssams.schedule.application.RecurringLessonOccurrenceService.ChildLessonOccurrence;
import com.ssams.schedule.domain.FacilityClosure;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonOccurrence;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonAttendanceRepository;
import com.ssams.schedule.repository.RecurringLessonOccurrenceRepository;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RecurringLessonNextOccurrenceTest {

    private static final long CHILD_ID = 101L;
    private static final LocalDate TODAY = LocalDate.of(2026, 9, 2);
    private static final LocalDate LAST_DATE = LocalDate.of(9999, 12, 31);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Set<DayOfWeek> MON_WED_FRI = Set.of(
            DayOfWeek.MONDAY,
            DayOfWeek.WEDNESDAY,
            DayOfWeek.FRIDAY
    );

    @Mock
    RecurringLessonRepository lessonRepository;

    @Mock
    RecurringLessonParticipationRepository participationRepository;

    @Mock
    RecurringLessonOccurrenceRepository occurrenceRepository;

    @Mock
    RecurringLessonAttendanceRepository attendanceRepository;

    @Mock
    FacilityClosureService closureService;

    RecurringLessonOccurrenceService service;

    @BeforeEach
    void setUp() {
        service = new RecurringLessonOccurrenceService(
                lessonRepository,
                participationRepository,
                occurrenceRepository,
                attendanceRepository,
                closureService
        );
    }

    @ParameterizedTest
    @CsvSource({
            "2026-09-02T08:00:00Z, 2026-09-02",
            "2026-09-02T08:00:00.000000001Z, 2026-09-04"
    })
    @DisplayName("정확히 시작 시각인 수업은 포함하고 시작 직후에는 다음 설정 요일을 선택한다")
    void includesExactStartButSkipsStartedOccurrence(String now, LocalDate expectedDate) {
        // given: 오늘 17시에 시작하는 무기한 월수금 수업에 참여 중인 학생
        RecurringLesson lesson = lesson(1L, TODAY, LocalTime.of(17, 0), MON_WED_FRI);
        givenParticipations(TODAY, List.of(participation(lesson, TODAY, null)));

        // when: 시작 정각 또는 1나노초 뒤의 다음 수업을 조회
        Optional<ChildLessonOccurrence> result = service.findNextForChild(
                CHILD_ID,
                Instant.parse(now)
        );

        // then: 정각은 오늘 회차이며 시작 직후에는 금요일 회차를 반환
        assertThat(result).hasValueSatisfying(next -> {
            assertThat(next.lessonDate()).isEqualTo(expectedDate);
            assertThat(next.startTime()).isEqualTo(LocalTime.of(17, 0));
            assertThat(next.weekdays()).containsExactly(
                    DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY
            );
        });
    }

    @Test
    @DisplayName("UTC가 전날이어도 서울 일요일 자정의 수업을 오늘 후보로 포함한다")
    void usesSeoulDateAndDoesNotExcludeSunday() {
        // given: UTC 토요일 15시는 서울 일요일 자정이고 휴관이 없는 일요일 수업
        LocalDate sunday = LocalDate.of(2026, 9, 6);
        RecurringLesson lesson = lesson(
                1L, TODAY, LocalTime.MIDNIGHT, Set.of(DayOfWeek.SUNDAY)
        );
        givenParticipations(sunday, List.of(participation(lesson, TODAY, null)));

        // when: 서울 자정과 정확히 같은 Instant로 다음 수업을 조회
        Optional<ChildLessonOccurrence> result = service.findNextForChild(
                CHILD_ID,
                Instant.parse("2026-09-05T15:00:00Z")
        );

        // then: 일요일 자체는 제외 사유가 아니며 서울 날짜로 조회하고 반환
        assertThat(result).hasValueSatisfying(next ->
                assertThat(next.lessonDate()).isEqualTo(sunday));
        verify(participationRepository).findAllForChildOverlapping(CHILD_ID, sunday, LAST_DATE);
    }

    @ParameterizedTest
    @CsvSource({
            "2026-09-09, 2026-09-01",
            "2026-09-01, 2026-09-09"
    })
    @DisplayName("규칙 시작일과 참여 시작일 중 늦은 날짜 이전에는 수업을 노출하지 않는다")
    void startsFromLatestApplicableStart(LocalDate lessonStart, LocalDate participationStart) {
        // given: 수업 또는 학생 참여가 다음 주 수요일에 시작하는 월수금 수업
        RecurringLesson lesson = lesson(1L, lessonStart, LocalTime.of(17, 0), MON_WED_FRI);
        givenParticipations(TODAY, List.of(participation(lesson, participationStart, null)));

        // when: 이번 주 수요일에 다음 수업을 조회
        Optional<ChildLessonOccurrence> result = service.findNextForChild(
                CHILD_ID,
                at(TODAY, LocalTime.of(9, 0))
        );

        // then: 두 기간을 모두 만족하는 다음 주 수요일을 반환
        assertThat(result).hasValueSatisfying(next ->
                assertThat(next.lessonDate()).isEqualTo(LocalDate.of(2026, 9, 9)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("규칙 종료일과 참여 마지막 수강일은 해당 날짜의 수업을 포함한다")
    void includesEitherPeriodEndDate(boolean ruleEnds) {
        // given: 규칙 또는 참여기간의 마지막 날이 오늘인 월수금 수업
        RecurringLesson lesson = lesson(1L, TODAY, LocalTime.of(17, 0), MON_WED_FRI);
        if (ruleEnds) {
            lesson.closeOn(TODAY);
        }
        givenParticipations(TODAY, List.of(participation(
                lesson,
                TODAY,
                ruleEnds ? null : TODAY
        )));

        // when: 마지막 수업의 시작 전 다음 수업을 조회
        Optional<ChildLessonOccurrence> result = service.findNextForChild(
                CHILD_ID,
                at(TODAY, LocalTime.of(9, 0))
        );

        // then: 종료일과 같은 오늘 수업을 제외하지 않음
        assertThat(result).hasValueSatisfying(next ->
                assertThat(next.lessonDate()).isEqualTo(TODAY));
    }

    @Test
    @DisplayName("다음 반복 요일이 참여 마지막 수강일 이후라면 후보가 없다")
    void stopsBeforeNextWeekdayOutsideParticipation() {
        // given: 목요일 수업에 수요일 하루만 참여하도록 제한된 학생
        RecurringLesson lesson = lesson(
                1L, TODAY, LocalTime.of(17, 0), Set.of(DayOfWeek.THURSDAY)
        );
        givenParticipations(TODAY, List.of(participation(lesson, TODAY, TODAY)));

        // when: 수요일에 다음 수업을 조회
        Optional<ChildLessonOccurrence> result = service.findNextForChild(
                CHILD_ID,
                at(TODAY, LocalTime.of(9, 0))
        );

        // then: 참여가 끝난 뒤인 목요일 수업을 선택하지 않음
        assertThat(result).isEmpty();
    }

    @Test
    @DisplayName("규칙 종료일 뒤에 시작하는 참여기간에는 다음 회차가 없다")
    void excludesParticipationAfterRuleEnd() {
        // given: 오늘 종료된 수업에 내일부터 시작하는 참여기간이 남아 있음
        RecurringLesson lesson = lesson(1L, TODAY, LocalTime.of(17, 0), MON_WED_FRI);
        lesson.closeOn(TODAY);
        givenParticipations(TODAY, List.of(participation(lesson, TODAY.plusDays(1), null)));

        // when: 남은 참여기간을 포함해 다음 수업을 조회
        Optional<ChildLessonOccurrence> result = service.findNextForChild(
                CHILD_ID,
                at(TODAY, LocalTime.of(9, 0))
        );

        // then: 규칙과 참여기간의 교집합이 없으므로 후보를 반환하지 않음
        assertThat(result).isEmpty();
    }

    @Test
    @DisplayName("다음 참여가 366일보다 먼 미래여도 날짜별 탐색 없이 첫 수업을 찾는다")
    void findsFarFutureParticipationWithoutArtificialHorizon() {
        // given: 무기한 월수금 수업 참여가 2년 뒤 월요일에 시작됨
        LocalDate futureStart = LocalDate.of(2028, 9, 4);
        RecurringLesson lesson = lesson(1L, TODAY, LocalTime.of(17, 0), MON_WED_FRI);
        givenParticipations(TODAY, List.of(participation(lesson, futureStart, null)));

        // when: 현재 시각에서 제한 없는 다음 회차를 조회
        Optional<ChildLessonOccurrence> result = service.findNextForChild(
                CHILD_ID,
                at(TODAY, LocalTime.of(9, 0))
        );

        // then: 임의의 1년 제한 없이 참여 시작일의 수업을 반환
        assertThat(result).hasValueSatisfying(next ->
                assertThat(next.lessonDate()).isEqualTo(futureStart));
    }

    @Test
    @DisplayName("재참여 사이의 공백에는 수업을 노출하지 않고 다음 참여기간으로 이동한다")
    void skipsGapBeforeRejoiningSameLesson() {
        // given: 목요일 수업 참여가 오늘 끝나고 다음 달 목요일에 재개됨
        RecurringLesson lesson = lesson(
                1L, TODAY, LocalTime.of(17, 0), Set.of(DayOfWeek.THURSDAY)
        );
        LocalDate rejoinDate = LocalDate.of(2026, 10, 1);
        givenParticipations(TODAY, List.of(
                participation(lesson, TODAY, TODAY),
                participation(lesson, rejoinDate, null)
        ));

        // when: 종료된 기간과 미래 재참여 기간을 함께 조회
        Optional<ChildLessonOccurrence> result = service.findNextForChild(
                CHILD_ID,
                at(TODAY, LocalTime.of(9, 0))
        );

        // then: 내일 수업이 아니라 실제 재참여하는 다음 달 첫 회차를 반환
        assertThat(result).hasValueSatisfying(next ->
                assertThat(next.lessonDate()).isEqualTo(rejoinDate));
    }

    @ParameterizedTest
    @CsvSource({
            "16:00, 18:00, 2026-09-02, 18:00",
            "18:00, 16:00, 2026-09-04, 18:00"
    })
    @DisplayName("오늘의 변경 시간이 현재 경계를 넘으면 변경 시간으로 다음 회차를 판단한다")
    void usesChangedTimeForCurrentBoundary(
            LocalTime originalTime,
            LocalTime changedTime,
            LocalDate expectedDate,
            LocalTime expectedTime
    ) {
        // given: 오늘 월수금 수업의 시간만 현재 17시 전후로 변경됨
        RecurringLesson lesson = lesson(1L, TODAY, originalTime, MON_WED_FRI);
        givenParticipations(TODAY, List.of(participation(lesson, TODAY, null)));
        RecurringLessonOccurrence changed = RecurringLessonOccurrence.create(lesson, TODAY);
        changed.changeStartTime(changedTime);
        givenExceptions(TODAY, List.of(changed));

        // when: 원래 시간이 아니라 실제 변경 시각을 반영해 다음 수업을 조회
        Optional<ChildLessonOccurrence> result = service.findNextForChild(
                CHILD_ID,
                at(TODAY, LocalTime.of(17, 0))
        );

        // then: 늦춰진 수업은 오늘 선택하고 이미 끝난 시작 시각이면 금요일로 이동
        assertThat(result).hasValueSatisfying(next -> {
            assertThat(next.lessonDate()).isEqualTo(expectedDate);
            assertThat(next.startTime()).isEqualTo(expectedTime);
        });
    }

    @Test
    @DisplayName("공식·자체 휴관이 겹치면 시간 변경 회차도 제외하고 다음 일요일을 선택한다")
    void closuresOverrideChangedTimeWithoutExcludingOtherSundays() {
        // given: 오늘 일요일 회차가 시간 변경되었지만 공식·자체 휴관이 동시에 있음
        LocalDate sunday = LocalDate.of(2026, 9, 6);
        RecurringLesson lesson = lesson(
                1L, TODAY, LocalTime.of(10, 0), Set.of(DayOfWeek.SUNDAY)
        );
        givenParticipations(sunday, List.of(participation(lesson, TODAY, null)));
        RecurringLessonOccurrence changed = RecurringLessonOccurrence.create(lesson, sunday);
        changed.changeStartTime(LocalTime.of(11, 0));
        givenExceptions(sunday, List.of(changed));
        when(closureService.findActiveBetween(sunday, LAST_DATE)).thenReturn(List.of(
                closure(1L, sunday, FacilityClosure.Source.OFFICIAL),
                closure(2L, sunday, FacilityClosure.Source.CUSTOM)
        ));

        // when: 시간 변경된 회차 이전인 오전 9시에 다음 수업을 조회
        Optional<ChildLessonOccurrence> result = service.findNextForChild(
                CHILD_ID,
                at(sunday, LocalTime.of(9, 0))
        );

        // then: 중복 휴관 날짜는 제외하되 휴관이 아닌 다음 일요일은 정상 노출
        assertThat(result).hasValueSatisfying(next -> {
            assertThat(next.lessonDate()).isEqualTo(sunday.plusWeeks(1));
            assertThat(next.startTime()).isEqualTo(LocalTime.of(10, 0));
        });
    }

    @Test
    @DisplayName("무기한 수업의 연속된 1천 회차 휴강·휴관을 고정 조회로 건너뛰고 저장하지 않는다")
    void finiteStoredExceptionsBoundOpenEndedSearchWithoutPerOccurrenceQueries() {
        // given: 무기한 수요일 수업의 첫 1천 회차가 번갈아 휴강 또는 자체 휴관
        RecurringLesson lesson = lesson(
                1L, TODAY, LocalTime.of(17, 0), Set.of(DayOfWeek.WEDNESDAY)
        );
        givenParticipations(TODAY, List.of(participation(lesson, TODAY, null)));
        List<RecurringLessonOccurrence> cancelled = new ArrayList<>();
        List<FacilityClosureService.ActiveClosure> closures = new ArrayList<>();
        for (int index = 0; index < 1_000; index++) {
            LocalDate date = TODAY.plusWeeks(index);
            if (index % 2 == 0) {
                RecurringLessonOccurrence occurrence = RecurringLessonOccurrence.create(lesson, date);
                occurrence.cancel();
                cancelled.add(occurrence);
            } else {
                closures.add(closure(index, date, FacilityClosure.Source.CUSTOM));
            }
        }
        givenExceptions(TODAY, cancelled);
        when(closureService.findActiveBetween(TODAY, LAST_DATE)).thenReturn(closures);

        // when: 연속 예외 뒤의 첫 유효 회차를 제한 시간 안에 조회
        Optional<ChildLessonOccurrence> result = assertTimeout(
                Duration.ofSeconds(2),
                () -> service.findNextForChild(CHILD_ID, at(TODAY, LocalTime.of(9, 0)))
        );

        // then: 1천 주 뒤 수업을 반환하고 참여·예외·휴관 각각 한 번의 조회만 수행
        assertThat(result).hasValueSatisfying(next ->
                assertThat(next.lessonDate()).isEqualTo(TODAY.plusWeeks(1_000)));
        verify(participationRepository).findAllForChildOverlapping(CHILD_ID, TODAY, LAST_DATE);
        verify(occurrenceRepository).findAllForLessonsInRange(List.of(1L), TODAY, LAST_DATE);
        verify(closureService).findActiveBetween(TODAY, LAST_DATE);
        verifyNoMoreInteractions(participationRepository, occurrenceRepository, closureService);
        verifyNoInteractions(lessonRepository, attendanceRepository);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 10})
    @DisplayName("참여 수업 수가 늘어나도 회차별 조회 없이 일괄 조회로 가장 이른 원본 ID를 선택한다")
    void batchesMultipleLessonsAndBreaksSameTimeTiesByOriginalId(int count) {
        // given: 같은 시작 시각의 수업을 원본 ID 내림차순으로 반환하는 참여 조회
        List<RecurringLessonParticipation> periods = LongStream.rangeClosed(1, count)
                .map(id -> count - id + 1)
                .mapToObj(id -> participation(
                        lesson(id, TODAY, LocalTime.of(17, 0), MON_WED_FRI), TODAY, null
                ))
                .toList();
        givenParticipations(TODAY, periods);

        // when: 한 개 또는 열 개 수업의 다음 회차를 조회
        Optional<ChildLessonOccurrence> result = service.findNextForChild(
                CHILD_ID,
                at(TODAY, LocalTime.of(9, 0))
        );

        // then: 같은 시간의 원본 ID 1을 선택하고 데이터 수와 무관하게 각 조회는 한 번
        assertThat(result).hasValueSatisfying(next -> assertThat(next.lessonId()).isEqualTo(1L));
        verify(participationRepository).findAllForChildOverlapping(CHILD_ID, TODAY, LAST_DATE);
        verify(occurrenceRepository).findAllForLessonsInRange(
                periods.stream().map(period -> period.getRecurringLesson().getId()).toList(),
                TODAY,
                LAST_DATE
        );
        verify(closureService).findActiveBetween(TODAY, LAST_DATE);
        verifyNoMoreInteractions(participationRepository, occurrenceRepository, closureService);
    }

    @Test
    @DisplayName("지원 마지막 날짜의 수업이 이미 시작됐으면 날짜 범위를 넘기지 않고 종료한다")
    void stopsSafelyAtLastSupportedDate() {
        // given: 9999년 마지막 날에 시작 시간이 이미 지난 무기한 수업
        RecurringLesson lesson = lesson(
                1L, LAST_DATE, LocalTime.of(17, 0), Set.of(LAST_DATE.getDayOfWeek())
        );
        givenParticipations(LAST_DATE, List.of(participation(lesson, LAST_DATE, null)));

        // when: 마지막 지원 날짜의 시작 직후 다음 수업을 조회
        Optional<ChildLessonOccurrence> result = service.findNextForChild(
                CHILD_ID,
                at(LAST_DATE, LocalTime.of(18, 0))
        );

        // then: 10000년으로 넘어가거나 무한 탐색하지 않고 빈 결과로 종료
        assertThat(result).isEmpty();
    }

    @Test
    @DisplayName("참여 수업이 없으면 빈 결과를 반환하고 예외·휴관 조회나 회차 저장을 하지 않는다")
    void returnsEmptyWithoutAdditionalQueriesWhenChildHasNoParticipation() {
        // given: 별도 사전 조건 없이 학생의 반복수업 참여 조회 결과가 없음

        // when: 해당 학생의 다음 수업을 조회
        Optional<ChildLessonOccurrence> result = service.findNextForChild(
                CHILD_ID,
                at(TODAY, LocalTime.of(9, 0))
        );

        // then: 다음 회차가 없고 참여 조회 이외의 데이터 접근은 없음
        assertThat(result).isEmpty();
        verify(participationRepository).findAllForChildOverlapping(CHILD_ID, TODAY, LAST_DATE);
        verifyNoInteractions(occurrenceRepository, closureService, lessonRepository, attendanceRepository);
    }

    private void givenParticipations(LocalDate today, List<RecurringLessonParticipation> periods) {
        when(participationRepository.findAllForChildOverlapping(CHILD_ID, today, LAST_DATE))
                .thenReturn(periods);
    }

    private void givenExceptions(LocalDate today, List<RecurringLessonOccurrence> exceptions) {
        when(occurrenceRepository.findAllForLessonsInRange(
                anyCollection(), eq(today), eq(LAST_DATE)
        )).thenReturn(exceptions);
    }

    private static RecurringLesson lesson(
            long id,
            LocalDate startDate,
            LocalTime startTime,
            Set<DayOfWeek> weekdays
    ) {
        RecurringLesson lesson = RecurringLesson.create(startDate, startTime, weekdays);
        ReflectionTestUtils.setField(lesson, "id", id);
        return lesson;
    }

    private static RecurringLessonParticipation participation(
            RecurringLesson lesson,
            LocalDate startDate,
            LocalDate endDate
    ) {
        return RecurringLessonParticipation.create(lesson, CHILD_ID, startDate, endDate);
    }

    private static FacilityClosureService.ActiveClosure closure(
            long id,
            LocalDate date,
            FacilityClosure.Source source
    ) {
        return new FacilityClosureService.ActiveClosure(id, date, source, "휴관");
    }

    private static Instant at(LocalDate date, LocalTime time) {
        return date.atTime(time).atZone(SEOUL).toInstant();
    }
}
