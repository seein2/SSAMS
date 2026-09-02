package com.ssams.schedule.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.application.ChildDashboardNotFoundException;
import com.ssams.child.application.UnavailableParentAccountException;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.application.ParentScheduleCalendarService.CalendarEntry;
import com.ssams.schedule.application.ParentScheduleCalendarService.EntryKind;
import com.ssams.schedule.application.ParentScheduleCalendarService.NextSchedule;
import com.ssams.schedule.domain.FacilityClosure;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonOccurrence;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.domain.ScheduleEvent;
import com.ssams.schedule.repository.FacilityClosureRepository;
import com.ssams.schedule.repository.RecurringLessonOccurrenceRepository;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import com.ssams.schedule.repository.ScheduleEventRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;

@Import({
        TestcontainersConfiguration.class,
        ParentNextScheduleServiceIntegrationTest.TestClockConfiguration.class
})
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "ssams.schedule.official-holiday.service-key="
})
@DisplayName("학부모 다음 일정 조회 통합 테스트")
class ParentNextScheduleServiceIntegrationTest {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");
    private static final Instant NOW = Instant.parse("2026-08-31T15:30:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 9, 1);

    @Autowired
    ParentScheduleCalendarService calendarService;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    RecurringLessonRepository lessonRepository;

    @Autowired
    RecurringLessonParticipationRepository participationRepository;

    @Autowired
    RecurringLessonOccurrenceRepository occurrenceRepository;

    @Autowired
    FacilityClosureRepository closureRepository;

    @Autowired
    ScheduleEventRepository eventRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    EntityManagerFactory entityManagerFactory;

    @Autowired
    TestClock clock;

    @MockitoBean
    KasiHolidayClient holidayClient;

    @BeforeEach
    void cleanDatabase() {
        clock.setInstant(NOW);
        jdbcTemplate.update("DELETE FROM schedule_event_target");
        jdbcTemplate.update("DELETE FROM schedule_event");
        jdbcTemplate.update("DELETE FROM facility_closure");
        jdbcTemplate.update("DELETE FROM holiday_sync_state");
        jdbcTemplate.update("DELETE FROM recurring_lesson_attendance");
        jdbcTemplate.update("DELETE FROM recurring_lesson_occurrence");
        jdbcTemplate.update("DELETE FROM recurring_lesson_participation");
        jdbcTemplate.update("DELETE FROM recurring_lesson_weekday");
        jdbcTemplate.update("DELETE FROM recurring_lesson");
        jdbcTemplate.update("DELETE FROM account_invitation");
        jdbcTemplate.update("DELETE FROM child");
        jdbcTemplate.update("DELETE FROM app_user");
    }

    @ParameterizedTest(name = "{0}, 시작 후 {1}ns")
    @CsvSource({
            "REGULAR, 0",
            "REGULAR, 1",
            "REGULAR, 1000000000",
            "EVENT, 0",
            "EVENT, 1",
            "EVENT, 1000000000"
    })
    @DisplayName("KST 시작 정각은 포함하고 1나노초라도 지난 수업과 일정은 제외한다")
    void usesKoreanDateAndExactInstantBoundary(EntryKind kind, long elapsedNanos) {
        // given: UTC와 KST의 날짜가 다른 정각에 시작하는 수업 또는 일정과 내일의 대체 일정
        AppUser parent = saveParent("parent.boundary");
        Child child = saveChild(parent, "경계 학생", ChildStatus.ACTIVE);
        if (kind == EntryKind.REGULAR) {
            saveLesson(child, Set.of(DayOfWeek.TUESDAY), LocalTime.of(0, 30), TODAY, TODAY);
        } else {
            saveSelectedEvent("정각 일정", TODAY, LocalTime.of(0, 30), child);
        }
        saveSelectedEvent("내일 일정", TODAY.plusDays(1), LocalTime.of(9, 0), child);
        clock.setInstant(NOW.plusNanos(elapsedNanos));
        clock.clearReads();

        // when: 현재 시각을 기준으로 선택 자녀의 다음 일정 한 건을 조회
        NextSchedule next = calendarService.findNext(parent.getId(), child.getId());

        // then: KST 오늘과 단일 현재 시각을 사용하며 정각만 오늘 일정을 반환하고 직후에는 내일로 넘어감
        assertThat(next.today()).isEqualTo(TODAY);
        assertThat(clock.reads()).isEqualTo(1);
        assertThat(next.entry()).isNotNull();
        assertThat(next.entry().date()).isEqualTo(elapsedNanos == 0 ? TODAY : TODAY.plusDays(1));
        assertThat(next.entry().kind()).isEqualTo(elapsedNanos == 0 ? kind : EntryKind.EVENT);
        assertThat(next.entry().time()).isEqualTo(
                elapsedNanos == 0 ? LocalTime.of(0, 30) : LocalTime.of(9, 0)
        );
    }

    @Test
    @DisplayName("시작 시간이 같으면 먼저 생성된 개별 일정보다 정규수업을 우선한다")
    void regularLessonWinsTieWithEvent() {
        // given: 같은 날짜와 시간의 개별 일정을 먼저 저장하고 정규수업을 나중에 등록함
        AppUser parent = saveParent("parent.kind-order");
        Child child = saveChild(parent, "종류 정렬 학생", ChildStatus.ACTIVE);
        saveSelectedEvent("같은 시각 행사", TODAY, LocalTime.of(9, 0), child);
        saveLesson(child, Set.of(DayOfWeek.TUESDAY), LocalTime.of(9, 0), TODAY, null);

        // when: 종류가 다른 동일 시작 시각 후보의 다음 일정을 조회
        CalendarEntry entry = calendarService.findNext(parent.getId(), child.getId()).entry();

        // then: 생성 순서와 무관하게 정규수업을 우선하고 개별 일정의 제목은 섞지 않음
        assertThat(entry.kind()).isEqualTo(EntryKind.REGULAR);
        assertThat(entry.title()).isNull();
        assertThat(entry.lessonLabel().weekdays()).containsExactly(DayOfWeek.TUESDAY);
    }

    @Test
    @DisplayName("같은 시작 시각의 정규수업은 원본 수업 ID가 작은 규칙을 선택한다")
    void lowerLessonIdWinsTieBetweenRegularLessons() {
        // given: 참여 자녀·시각은 같고 요일 구성만 다른 두 규칙을 순서대로 저장함
        AppUser parent = saveParent("parent.lesson-order");
        Child child = saveChild(parent, "수업 정렬 학생", ChildStatus.ACTIVE);
        RecurringLesson first = saveLesson(
                child, Set.of(DayOfWeek.TUESDAY, DayOfWeek.FRIDAY), LocalTime.of(9, 0), TODAY, null
        );
        RecurringLesson second = saveLesson(
                child, Set.of(DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY), LocalTime.of(9, 0), TODAY, null
        );

        // when: 동일 시작 시각의 정규수업 중 다음 한 건을 조회
        CalendarEntry entry = calendarService.findNext(parent.getId(), child.getId()).entry();

        // then: 원본 ID가 작은 규칙의 요일이 반환되어 정렬 결과가 결정적임
        assertThat(first.getId()).isLessThan(second.getId());
        assertThat(entry.kind()).isEqualTo(EntryKind.REGULAR);
        assertThat(entry.lessonLabel().weekdays())
                .containsExactly(DayOfWeek.TUESDAY, DayOfWeek.FRIDAY);
    }

    @Test
    @DisplayName("같은 시작 시각의 개별 일정은 제목이 아니라 원본 일정 ID 순으로 선택한다")
    void lowerEventIdWinsTieBetweenEvents() {
        // given: 제목 사전순과 반대로 저장한 동일 시각의 선택 일정 두 건
        AppUser parent = saveParent("parent.event-order");
        Child child = saveChild(parent, "일정 정렬 학생", ChildStatus.ACTIVE);
        ScheduleEvent first = saveSelectedEvent("하 먼저 저장", TODAY, LocalTime.of(9, 0), child);
        ScheduleEvent second = saveSelectedEvent("가 나중 저장", TODAY, LocalTime.of(9, 0), child);

        // when: 동일 시작 시각의 개별 일정 중 다음 한 건을 조회
        CalendarEntry entry = calendarService.findNext(parent.getId(), child.getId()).entry();

        // then: 제목 정렬 대신 원본 ID가 작은 일정 한 건을 반환함
        assertThat(first.getId()).isLessThan(second.getId());
        assertThat(entry.kind()).isEqualTo(EntryKind.EVENT);
        assertThat(entry.title()).isEqualTo("하 먼저 저장");
    }

    @Test
    @DisplayName("휴강과 휴관 수업을 건너뛰고 시간 변경을 월간 달력과 동일하게 적용한다")
    void effectiveLessonMatchesCalendarAfterCancellationClosureAndTimeChange() {
        // given: 화·수·목 수업의 오늘은 휴강, 내일은 공식 휴관이고 모레 수업의 시간이 변경됨
        AppUser parent = saveParent("parent.exceptions");
        Child child = saveChild(parent, "예외 학생", ChildStatus.ACTIVE);
        RecurringLesson lesson = saveLesson(
                child,
                Set.of(DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY),
                LocalTime.of(9, 0),
                TODAY,
                null
        );
        saveCancellation(lesson, TODAY);
        closureRepository.saveAndFlush(FacilityClosure.createOfficial(TODAY.plusDays(1), "공식 휴관", NOW));
        saveTimeChange(lesson, TODAY.plusDays(1), LocalTime.of(6, 0));
        saveTimeChange(lesson, TODAY.plusDays(2), LocalTime.of(10, 30));

        // when: 다음 일정과 해당 날짜를 포함한 월간 달력을 각각 조회
        CalendarEntry next = calendarService.findNext(parent.getId(), child.getId()).entry();
        List<CalendarEntry> calendarEntries = calendarService.findMonth(
                parent.getId(), child.getId(), TODAY.plusDays(2)
        ).focusedDay().entries();

        // then: 휴관일의 시간 변경도 무시하고 모레 변경된 수업을 달력과 같은 데이터로 반환함
        assertThat(next.date()).isEqualTo(TODAY.plusDays(2));
        assertThat(next.time()).isEqualTo(LocalTime.of(10, 30));
        assertThat(calendarEntries).containsExactly(next);
        assertThat(occurrenceRepository.count()).isEqualTo(3);
        verifyNoInteractions(holidayClient);
    }

    @Test
    @DisplayName("휴관 자체와 숨김 일정은 후보가 아니지만 휴관일에 등록된 개별 일정은 유지한다")
    void closureDayEventRemainsVisibleWhileClosureAndHiddenEventDoNot() {
        // given: 오늘 휴관·정규수업과 숨김 일정이 있으며 휴관일 공개 선택 일정도 존재함
        AppUser parent = saveParent("parent.closure-event");
        Child child = saveChild(parent, "휴관 일정 학생", ChildStatus.ACTIVE);
        saveLesson(child, Set.of(DayOfWeek.TUESDAY), LocalTime.of(8, 0), TODAY, null);
        closureRepository.saveAndFlush(FacilityClosure.createCustom(TODAY, "시설 점검"));
        ScheduleEvent hidden = saveSelectedEvent("숨긴 일정", TODAY, LocalTime.of(7, 0), child);
        hidden.hide();
        eventRepository.saveAndFlush(hidden);
        saveSelectedEvent("휴관일 대회", TODAY, LocalTime.of(10, 0), child);

        // when: 휴관일에 선택 자녀의 다음 일정을 조회
        CalendarEntry next = calendarService.findNext(parent.getId(), child.getId()).entry();

        // then: 휴관·숨김 일정·취소된 정규수업 대신 실제 공개 개별 일정을 반환함
        assertThat(next.kind()).isEqualTo(EntryKind.EVENT);
        assertThat(next.title()).isEqualTo("휴관일 대회");
        assertThat(next.date()).isEqualTo(TODAY);
        assertThat(next.time()).isEqualTo(LocalTime.of(10, 0));
    }

    @ParameterizedTest(name = "자녀 상태 {0}")
    @EnumSource(ChildStatus.class)
    @DisplayName("정각 ALL 일정은 현재 자녀 상태와 관계없이 등록 시각 경계를 포함한다")
    void exactNowAllEventIncludesActiveAndInactiveChildren(ChildStatus status) {
        // given: 현재 시각에 등록된 자녀와 같은 시각에 시작하는 ALL 일정
        AppUser parent = saveParent("parent.all-now");
        Child child = saveChild(parent, "정각 전체 일정 학생", status);
        saveAllEvent("정각 전체 일정", NOW);

        // when: ALL 일정의 시작 정각에 다음 일정을 조회
        CalendarEntry next = calendarService.findNext(parent.getId(), child.getId()).entry();

        // then: 등록 시각과 시작 시각이 같으면 INACTIVE 자녀도 정각 일정에 포함됨
        assertThat(child.getCreatedAt()).isEqualTo(NOW);
        assertThat(next).isNotNull();
        assertThat(next.title()).isEqualTo("정각 전체 일정");
        assertThat(next.time()).isEqualTo(LocalTime.of(0, 30));
    }

    @ParameterizedTest(name = "자녀 상태 {0}")
    @EnumSource(ChildStatus.class)
    @DisplayName("미래 ALL은 ACTIVE만 노출하고 SELECTED 관계는 INACTIVE여도 유지한다")
    void futureAllRequiresActiveChildButSelectedDoesNot(ChildStatus status) {
        // given: 정각 이후 ALL 일정과 그보다 늦은 명시적 SELECTED 일정이 있는 자녀
        AppUser parent = saveParent("parent.all-future");
        Child child = saveChild(parent, "미래 대상 학생", status);
        saveAllEvent("미래 전체 일정", NOW.plusSeconds(60));
        saveSelectedEvent("명시적 선택 일정", TODAY, LocalTime.of(0, 32), child);

        // when: 시작 시각 전 자녀 상태에 따라 다음 일정을 조회
        CalendarEntry next = calendarService.findNext(parent.getId(), child.getId()).entry();

        // then: ACTIVE는 더 이른 ALL을, INACTIVE는 ALL을 건너뛰고 SELECTED를 반환함
        assertThat(next.title()).isEqualTo(
                status == ChildStatus.ACTIVE ? "미래 전체 일정" : "명시적 선택 일정"
        );
    }

    @ParameterizedTest(name = "일정 시작보다 {0}초 뒤 등록")
    @ValueSource(longs = {0, 1})
    @DisplayName("ALL의 자녀 등록 시각은 시작 정각까지 허용하고 그 이후 등록이면 제외한다")
    void allEventRequiresChildCreationAtOrBeforeStart(long createdSecondsAfterStart) {
        // given: ALL 시작 정각 또는 1초 뒤에 등록된 ACTIVE 자녀와 그 뒤의 선택 일정
        AppUser parent = saveParent("parent.registration");
        Instant eventStart = NOW.plusSeconds(60);
        clock.setInstant(eventStart.plusSeconds(createdSecondsAfterStart));
        Child child = saveChild(parent, "등록 경계 학생", ChildStatus.ACTIVE);
        saveAllEvent("등록 경계 전체 일정", eventStart);
        saveSelectedEvent("대체 선택 일정", TODAY, LocalTime.of(0, 35), child);
        clock.setInstant(NOW);

        // when: 등록 시각 정보가 있는 자녀의 다음 일정을 현재 시각 기준으로 조회
        CalendarEntry next = calendarService.findNext(parent.getId(), child.getId()).entry();

        // then: 등록 정각은 포함하고 시작 이후 등록이면 ALL을 제외해 명시적 선택 일정으로 넘어감
        assertThat(next.title()).isEqualTo(
                createdSecondsAfterStart == 0 ? "등록 경계 전체 일정" : "대체 선택 일정"
        );
    }

    @Test
    @DisplayName("INACTIVE 자녀도 정규수업의 명시적 참여 기간 안에서는 다음 수업을 조회한다")
    void inactiveChildKeepsExplicitLessonParticipation() {
        // given: INACTIVE 자녀의 유효 참여 기간에 포함된 미래 정규수업
        AppUser parent = saveParent("parent.inactive-participation");
        Child child = saveChild(parent, "비활성 참여 학생", ChildStatus.INACTIVE);
        saveLesson(child, Set.of(DayOfWeek.TUESDAY), LocalTime.of(9, 0), TODAY, null);

        // when: 비활성 자녀의 다음 일정을 조회
        CalendarEntry next = calendarService.findNext(parent.getId(), child.getId()).entry();

        // then: 자녀 현재 상태를 임의의 참여 종료로 취급하지 않고 정규수업을 반환함
        assertThat(next).isNotNull();
        assertThat(next.kind()).isEqualTo(EntryKind.REGULAR);
        assertThat(next.date()).isEqualTo(TODAY);
    }

    @Test
    @DisplayName("학부모가 자녀를 바꾸면 선택 관계에 맞춰 서로 다른 다음 일정을 조회한다")
    void changingChildUsesOnlySelectedChildSchedule() {
        // given: 같은 학부모에게 속한 두 자녀가 서로 다른 수업과 선택 일정을 가짐
        AppUser parent = saveParent("parent.siblings");
        Child firstChild = saveChild(parent, "첫째", ChildStatus.ACTIVE);
        Child secondChild = saveChild(parent, "둘째", ChildStatus.ACTIVE);
        saveSelectedEvent("첫째 행사", TODAY, LocalTime.of(8, 0), firstChild);
        saveLesson(secondChild, Set.of(DayOfWeek.TUESDAY), LocalTime.of(9, 0), TODAY, null);

        // when: 동일 학부모가 선택 자녀를 첫째에서 둘째로 변경해 각각 조회
        CalendarEntry first = calendarService.findNext(parent.getId(), firstChild.getId()).entry();
        CalendarEntry second = calendarService.findNext(parent.getId(), secondChild.getId()).entry();

        // then: 다른 자녀의 더 이른 일정이 섞이지 않고 각 자녀에게 배정된 일정만 반환함
        assertThat(first.kind()).isEqualTo(EntryKind.EVENT);
        assertThat(first.title()).isEqualTo("첫째 행사");
        assertThat(second.kind()).isEqualTo(EntryKind.REGULAR);
        assertThat(second.time()).isEqualTo(LocalTime.of(9, 0));
    }

    @Test
    @DisplayName("다음 개별 일정이 1년보다 멀어도 임의의 검색 기간으로 누락하지 않는다")
    void nextEventBeyondOneYearRemainsEligible() {
        // given: 가까운 수업·일정은 없고 3년 뒤에 선택 자녀의 공개 일정만 존재함
        AppUser parent = saveParent("parent.distant-event");
        Child child = saveChild(parent, "먼 미래 일정 학생", ChildStatus.ACTIVE);
        LocalDate futureDate = TODAY.plusYears(3);
        saveSelectedEvent("먼 미래 대회", futureDate, LocalTime.of(10, 0), child);

        // when: 별도 조회 기간 없이 선택 자녀의 다음 일정을 요청
        NextSchedule next = calendarService.findNext(parent.getId(), child.getId());

        // then: 현재 저장된 정보로 3년 뒤 실제 일정을 반환하고 공휴일 데이터를 외부에서 가져오지 않음
        assertThat(next.entry()).isNotNull();
        assertThat(next.entry().title()).isEqualTo("먼 미래 대회");
        assertThat(next.entry().date()).isEqualTo(futureDate);
        assertThat(next.today()).isEqualTo(TODAY);
        verifyNoInteractions(holidayClient);
    }

    @ParameterizedTest(name = "존재하지 않는 자녀 여부 {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("다른 학부모의 자녀와 존재하지 않는 자녀는 동일한 404 예외로 거부한다")
    void unauthorizedAndMissingChildrenUseSameNotFoundException(boolean missing) {
        // given: 요청 학부모와 다른 학부모에게 속하며 비공개 일정이 있는 자녀
        AppUser requester = saveParent("parent.requester");
        AppUser owner = saveParent("parent.owner");
        Child child = saveChild(owner, "소유권 학생", ChildStatus.ACTIVE);
        saveSelectedEvent("노출 금지 일정", TODAY, LocalTime.of(9, 0), child);
        long requestedChildId = missing ? Long.MAX_VALUE : child.getId();

        // when: 요청 학부모가 소유하지 않은 자녀의 다음 일정을 조회
        // then: 존재 여부나 일정 내용을 구분해 노출하지 않고 같은 소유권 404 예외로 거부함
        assertThatThrownBy(() -> calendarService.findNext(requester.getId(), requestedChildId))
                .isInstanceOf(ChildDashboardNotFoundException.class);
    }

    @Test
    @DisplayName("정지된 학부모는 본인 자녀라도 다음 일정 조회를 거부한다")
    void suspendedParentCannotReadOwnChildSchedule() {
        // given: 자녀와 일정이 있지만 계정이 정지된 학부모
        AppUser parent = saveParent("parent.suspended");
        Child child = saveChild(parent, "정지 계정 학생", ChildStatus.ACTIVE);
        saveSelectedEvent("보호 일정", TODAY, LocalTime.of(9, 0), child);
        parent.suspend();
        appUserRepository.saveAndFlush(parent);

        // when: 정지된 학부모가 본인 자녀의 다음 일정을 조회
        // then: 기존 학부모 대시보드의 활성 계정 정책과 같은 예외로 차단함
        assertThatThrownBy(() -> calendarService.findNext(parent.getId(), child.getId()))
                .isInstanceOf(UnavailableParentAccountException.class);
    }

    @Test
    @DisplayName("공휴일과 휴관 정보만 있고 유효한 일정이 없으면 빈 다음 일정을 반환한다")
    void closuresAloneDoNotBecomeNextSchedule() {
        // given: 선택 자녀는 존재하지만 공개 수업·일정은 없고 공식·사용자 휴관만 존재함
        AppUser parent = saveParent("parent.empty");
        Child child = saveChild(parent, "일정 없는 학생", ChildStatus.ACTIVE);
        closureRepository.saveAndFlush(FacilityClosure.createOfficial(TODAY, "공휴일", NOW));
        closureRepository.saveAndFlush(FacilityClosure.createCustom(TODAY.plusDays(1), "임시 휴관"));

        // when: 휴관 정보를 가진 자녀의 다음 일정을 조회
        NextSchedule next = calendarService.findNext(parent.getId(), child.getId());

        // then: 휴관을 대신 표시하지 않고 빈 결과와 KST 오늘만 반환하며 외부 공휴일 API도 호출하지 않음
        assertThat(next.today()).isEqualTo(TODAY);
        assertThat(next.entry()).isNull();
        assertThat(occurrenceRepository.count()).isZero();
        verifyNoInteractions(holidayClient);
    }

    @Test
    @DisplayName("규칙·예외·휴관·일정이 1건에서 10건으로 늘어도 SQL 수가 증가하거나 미래 행을 생성하지 않는다")
    void dataGrowthKeepsQueryCountConstantAndDoesNotMaterializeFutureOccurrences() {
        // given: 선택 자녀의 규칙·예외·휴관·선택 일정이 각 한 건이며 SQL 통계를 수집함
        AppUser parent = saveParent("parent.queries");
        Child child = saveChild(parent, "쿼리 학생", ChildStatus.ACTIVE);
        seedCandidateData(child, 0);
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        // when: 1건의 다음 일정을 조회한 뒤 각 종류를 10건으로 늘려 다음 일정을 다시 조회
        NextSchedule single = calendarService.findNext(parent.getId(), child.getId());
        long singleStatements = statistics.getPrepareStatementCount();
        IntStream.range(1, 10).forEach(index -> seedCandidateData(child, index));
        statistics.clear();
        NextSchedule ten = calendarService.findNext(parent.getId(), child.getId());
        long tenStatements = statistics.getPrepareStatementCount();

        // then: 조회 SQL 수와 가장 이른 결과가 동일하며 사전 등록한 예외 외 미래 회차나 출석 행은 만들지 않음
        assertThat(single.entry()).isNotNull();
        assertThat(ten.entry()).isEqualTo(single.entry());
        assertThat(singleStatements).isPositive();
        assertThat(tenStatements).isEqualTo(singleStatements);
        assertThat(occurrenceRepository.count()).isEqualTo(10);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM recurring_lesson_attendance", Long.class
        )).isZero();
        verifyNoInteractions(holidayClient);
    }

    private AppUser saveParent(String loginId) {
        AppUser parent = AppUser.createInvitedParent("다음 일정 학부모", null, null);
        parent.completeInvitation(loginId, "{noop}parent-password");
        return appUserRepository.saveAndFlush(parent);
    }

    private Child saveChild(AppUser parent, String name, ChildStatus status) {
        return childRepository.saveAndFlush(Child.create(parent, name, status, SwimLevel.UNASSESSED));
    }

    private RecurringLesson saveLesson(
            Child child,
            Set<DayOfWeek> weekdays,
            LocalTime startTime,
            LocalDate startDate,
            LocalDate endDate
    ) {
        RecurringLesson lesson = RecurringLesson.create(startDate, startTime, weekdays);
        if (endDate != null) {
            lesson.closeOn(endDate);
        }
        lessonRepository.saveAndFlush(lesson);
        participationRepository.saveAndFlush(RecurringLessonParticipation.create(
                lesson, child.getId(), startDate, endDate
        ));
        return lesson;
    }

    private ScheduleEvent saveSelectedEvent(String title, LocalDate date, LocalTime time, Child child) {
        return eventRepository.saveAndFlush(ScheduleEvent.create(
                title,
                ScheduleEvent.TargetScope.SELECTED,
                date.atTime(time).atZone(BUSINESS_ZONE).toInstant(),
                List.of(child.getId())
        ));
    }

    private void saveAllEvent(String title, Instant startAt) {
        eventRepository.saveAndFlush(ScheduleEvent.create(
                title, ScheduleEvent.TargetScope.ALL, startAt, List.of()
        ));
    }

    private void saveCancellation(RecurringLesson lesson, LocalDate date) {
        RecurringLessonOccurrence occurrence = RecurringLessonOccurrence.create(lesson, date);
        occurrence.cancel();
        occurrenceRepository.saveAndFlush(occurrence);
    }

    private void saveTimeChange(RecurringLesson lesson, LocalDate date, LocalTime changedTime) {
        RecurringLessonOccurrence occurrence = RecurringLessonOccurrence.create(lesson, date);
        occurrence.changeStartTime(changedTime);
        occurrenceRepository.saveAndFlush(occurrence);
    }

    private void seedCandidateData(Child child, int index) {
        RecurringLesson lesson = saveLesson(
                child, Set.of(DayOfWeek.TUESDAY), LocalTime.of(1, index), TODAY, null
        );
        saveTimeChange(lesson, TODAY, LocalTime.of(2, index));
        closureRepository.saveAndFlush(FacilityClosure.createCustom(
                TODAY.plusDays(index + 1), "쿼리 휴관 " + index
        ));
        saveSelectedEvent("쿼리 일정 " + index, TODAY, LocalTime.of(3, index), child);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestClockConfiguration {

        @Bean
        @Primary
        TestClock nextScheduleClock() {
            return new TestClock();
        }
    }

    static class TestClock extends Clock {

        private Instant current = NOW;
        private int reads;

        void setInstant(Instant instant) {
            current = instant;
        }

        void clearReads() {
            reads = 0;
        }

        int reads() {
            return reads;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(current, zone);
        }

        @Override
        public Instant instant() {
            reads++;
            return current;
        }
    }
}
