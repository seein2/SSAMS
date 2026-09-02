package com.ssams.schedule.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.application.ChildDashboardNotFoundException;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.application.ParentScheduleCalendarService.CalendarDay;
import com.ssams.schedule.application.ParentScheduleCalendarService.CalendarEntry;
import com.ssams.schedule.application.ParentScheduleCalendarService.CalendarMonth;
import com.ssams.schedule.domain.FacilityClosure;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonAttendance;
import com.ssams.schedule.domain.RecurringLessonOccurrence;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.domain.ScheduleEvent;
import com.ssams.schedule.repository.FacilityClosureRepository;
import com.ssams.schedule.repository.RecurringLessonAttendanceRepository;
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
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.Mockito.verifyNoInteractions;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_RULE;

@Import({
        TestcontainersConfiguration.class,
        ParentScheduleCalendarServiceIntegrationTest.FixedClockConfiguration.class
})
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "ssams.schedule.official-holiday.service-key="
})
@DisplayName("학부모 월간 일정 조회 통합 테스트")
class ParentScheduleCalendarServiceIntegrationTest {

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
    RecurringLessonAttendanceRepository attendanceRepository;

    @Autowired
    FacilityClosureRepository closureRepository;

    @Autowired
    ScheduleEventRepository eventRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    EntityManagerFactory entityManagerFactory;

    @MockitoBean
    KasiHolidayClient holidayClient;

    @BeforeEach
    void cleanDatabase() {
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

    @Test
    @DisplayName("날짜가 없으면 KST 오늘을 열고 종료일 없는 수업을 미래 월에도 계산한다")
    void missingDateUsesKoreanTodayAndOpenLessonContinuesIntoFutureMonth() {
        // given: UTC로는 8월이지만 KST로는 9월 1일인 시각과 종료일 없는 화요일 수업
        AppUser parent = saveActiveParent("parent.default", "기본 날짜 학부모");
        Child child = saveChild(parent, "기본 날짜 학생", ChildStatus.ACTIVE);
        RecurringLesson lesson = saveLesson(
                child,
                Set.of(DayOfWeek.TUESDAY),
                LocalTime.of(9, 0),
                LocalDate.of(2026, 8, 1),
                null,
                LocalDate.of(2026, 8, 1),
                null
        );

        // when: 날짜를 생략한 현재 달과 명시적으로 선택한 다음 달을 조회
        CalendarMonth currentMonth = calendarService.findMonth(
                parent.getId(),
                child.getId(),
                null
        );
        CalendarMonth futureMonth = calendarService.findMonth(
                parent.getId(),
                child.getId(),
                LocalDate.of(2026, 10, 15)
        );

        // then: KST 오늘과 월을 사용하고 양쪽 월의 회차를 계산하되 정상 회차 행은 저장하지 않음
        assertThat(currentMonth.focusDate()).isEqualTo(TODAY);
        assertThat(currentMonth.today()).isEqualTo(TODAY);
        assertThat(currentMonth.displayMonth()).isEqualTo(YearMonth.of(2026, 9));
        assertThat(currentMonth.previousMonthDate()).isEqualTo(LocalDate.of(2026, 8, 1));
        assertThat(currentMonth.nextMonthDate()).isEqualTo(LocalDate.of(2026, 10, 1));
        assertThat(regularEntries(currentMonth))
                .extracting(CalendarEntry::date, CalendarEntry::time)
                .containsExactly(
                        tuple(LocalDate.of(2026, 9, 1), LocalTime.of(9, 0)),
                        tuple(LocalDate.of(2026, 9, 8), LocalTime.of(9, 0)),
                        tuple(LocalDate.of(2026, 9, 15), LocalTime.of(9, 0)),
                        tuple(LocalDate.of(2026, 9, 22), LocalTime.of(9, 0)),
                        tuple(LocalDate.of(2026, 9, 29), LocalTime.of(9, 0))
                );
        assertThat(futureMonth.focusDate()).isEqualTo(LocalDate.of(2026, 10, 15));
        assertThat(futureMonth.today()).isEqualTo(TODAY);
        assertThat(regularEntries(futureMonth))
                .extracting(CalendarEntry::date, CalendarEntry::time)
                .containsExactly(
                        tuple(LocalDate.of(2026, 10, 6), LocalTime.of(9, 0)),
                        tuple(LocalDate.of(2026, 10, 13), LocalTime.of(9, 0)),
                        tuple(LocalDate.of(2026, 10, 20), LocalTime.of(9, 0)),
                        tuple(LocalDate.of(2026, 10, 27), LocalTime.of(9, 0))
                );
        assertThat(outsideMonthDays(currentMonth))
                .allSatisfy(day -> {
                    assertThat(day.entries()).isEmpty();
                    assertThat(day.closures()).isEmpty();
                });
        assertThat(occurrenceRepository.count()).isZero();
        assertThat(lessonRepository.findById(lesson.getId())).isPresent();
    }

    @Test
    @DisplayName("예외와 휴관을 반영하고 휴관일 일정과 두 휴관 출처를 보존해 안정 정렬한다")
    void mergesEffectiveLessonsEventsAndClosuresInStableOrder() {
        // given: 화요일·일요일 수업, 휴강·시간 변경, 같은 날 두 휴관과 여러 선택 일정
        AppUser parent = saveActiveParent("parent.merge", "병합 학부모");
        Child child = saveChild(parent, "병합 학생", ChildStatus.ACTIVE);
        RecurringLesson tuesdayLesson = saveLesson(
                child,
                Set.of(DayOfWeek.TUESDAY),
                LocalTime.of(10, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 29),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 29)
        );
        saveLesson(
                child,
                Set.of(DayOfWeek.SUNDAY),
                LocalTime.of(9, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30)
        );
        saveTimeChange(tuesdayLesson, LocalDate.of(2026, 9, 8), LocalTime.of(12, 0));
        saveCancellation(tuesdayLesson, LocalDate.of(2026, 9, 15));
        saveTimeChange(tuesdayLesson, LocalDate.of(2026, 9, 22), LocalTime.of(13, 30));
        closureRepository.saveAndFlush(FacilityClosure.createOfficial(
                LocalDate.of(2026, 9, 22),
                "추석 공식 휴관",
                NOW
        ));
        closureRepository.saveAndFlush(FacilityClosure.createCustom(
                LocalDate.of(2026, 9, 22),
                "시설 점검"
        ));
        saveSelectedEvent("시간 변경과 같은 시각 일정", LocalDate.of(2026, 9, 8),
                LocalTime.of(12, 0), child.getId(), false);
        saveSelectedEvent("휴관일 행사", LocalDate.of(2026, 9, 22),
                LocalTime.of(9, 0), child.getId(), false);
        ScheduleEvent firstSameTimeEvent = saveSelectedEvent(
                "같은 시각 첫 일정",
                LocalDate.of(2026, 9, 29),
                LocalTime.of(10, 0),
                child.getId(),
                false
        );
        ScheduleEvent secondSameTimeEvent = saveSelectedEvent(
                "같은 시각 둘째 일정",
                LocalDate.of(2026, 9, 29),
                LocalTime.of(10, 0),
                child.getId(),
                false
        );
        saveSelectedEvent("숨긴 일정", LocalDate.of(2026, 9, 29),
                LocalTime.of(8, 0), child.getId(), true);

        // when: 두 휴관이 겹치는 9월 22일을 선택해 월간 일정을 조회
        CalendarMonth calendar = calendarService.findMonth(
                parent.getId(),
                child.getId(),
                LocalDate.of(2026, 9, 22)
        );
        List<CalendarEntry> reusableEntries = calendarService.findEntriesForChild(
                parent.getId(),
                child.getId(),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30)
        );

        // then: 휴관·예외 우선순위와 일정 유지 규칙을 적용하고 같은 시간은 수업·일정·ID 순서임
        assertThat(day(calendar, LocalDate.of(2026, 9, 6)).entries())
                .singleElement()
                .satisfies(entry -> {
                    assertThat(entry.kind().name()).isEqualTo("REGULAR");
                    assertThat(entry.time()).isEqualTo(LocalTime.of(9, 0));
                });
        assertThat(day(calendar, LocalDate.of(2026, 9, 8)).entries())
                .extracting(entry -> entry.kind().name(), CalendarEntry::title, CalendarEntry::time)
                .containsExactly(
                        tuple("REGULAR", null, LocalTime.of(12, 0)),
                        tuple("EVENT", "시간 변경과 같은 시각 일정", LocalTime.of(12, 0))
                );
        CalendarEntry changedLesson = day(calendar, LocalDate.of(2026, 9, 8))
                .entries().getFirst();
        assertThat(changedLesson.lessonLabel().weekdays())
                .containsExactly(DayOfWeek.TUESDAY);
        assertThat(day(calendar, LocalDate.of(2026, 9, 15)).entries()).isEmpty();
        assertThat(calendar.focusedDay().date()).isEqualTo(LocalDate.of(2026, 9, 22));
        assertThat(calendar.focusedDay().closures())
                .extracting(ParentScheduleCalendarService.Closure::name)
                .containsExactlyInAnyOrder("추석 공식 휴관", "시설 점검");
        assertThat(calendar.focusedDay().entries())
                .singleElement()
                .extracting(CalendarEntry::title, CalendarEntry::time)
                .containsExactly("휴관일 행사", LocalTime.of(9, 0));
        assertThat(occurrenceRepository.findAllForLessonsInRange(
                List.of(tuesdayLesson.getId()),
                LocalDate.of(2026, 9, 22),
                LocalDate.of(2026, 9, 22)
        )).singleElement().satisfies(occurrence -> {
            assertThat(occurrence.getStatus())
                    .isEqualTo(RecurringLessonOccurrence.Status.TIME_CHANGED);
            assertThat(occurrence.getChangedStartTime()).isEqualTo(LocalTime.of(13, 30));
        });
        assertThat(day(calendar, LocalDate.of(2026, 9, 29)).entries())
                .extracting(entry -> entry.kind().name(), CalendarEntry::title)
                .containsExactly(
                        tuple("REGULAR", null),
                        tuple("EVENT", "같은 시각 첫 일정"),
                        tuple("EVENT", "같은 시각 둘째 일정")
                );
        assertThat(reusableEntries).containsExactlyElementsOf(allEntries(calendar));
        assertThat(entriesOn(reusableEntries, LocalDate.of(2026, 9, 29)))
                .extracting(
                        entry -> entry.kind().name(),
                        CalendarEntry::title,
                        CalendarEntry::lessonLabel,
                        CalendarEntry::date,
                        CalendarEntry::time
                )
                .containsExactly(
                        tuple(
                                "REGULAR",
                                null,
                                day(calendar, LocalDate.of(2026, 9, 29))
                                        .entries().getFirst().lessonLabel(),
                                LocalDate.of(2026, 9, 29),
                                LocalTime.of(10, 0)
                        ),
                        tuple(
                                "EVENT",
                                "같은 시각 첫 일정",
                                null,
                                LocalDate.of(2026, 9, 29),
                                LocalTime.of(10, 0)
                        ),
                        tuple(
                                "EVENT",
                                "같은 시각 둘째 일정",
                                null,
                                LocalDate.of(2026, 9, 29),
                                LocalTime.of(10, 0)
                        )
                );
        assertThat(entriesOn(reusableEntries, LocalDate.of(2026, 9, 22)))
                .singleElement()
                .satisfies(entry -> {
                    assertThat(entry.kind().name()).isEqualTo("EVENT");
                    assertThat(entry.title()).isEqualTo("휴관일 행사");
                    assertThat(entry.lessonLabel()).isNull();
                });
        assertThat(firstSameTimeEvent.getId()).isLessThan(secondSameTimeEvent.getId());
        assertThat(allEntries(calendar)).extracting(CalendarEntry::title)
                .doesNotContain("숨긴 일정");
        verifyNoInteractions(holidayClient);
    }

    @Test
    @DisplayName("SELECTED는 명시 관계를 유지하고 ALL만 미래 상태와 등록 시각 경계를 적용한다")
    void appliesSelectedAndAllVisibilityAtExactStartBoundary() {
        // given: 현재 INACTIVE이며 정각에 등록됐지만 반복수업 참여 중인 자녀와 SELECTED·ALL 일정
        AppUser parent = saveActiveParent("parent.visibility", "노출 경계 학부모");
        Child child = saveChild(parent, "노출 경계 학생", ChildStatus.INACTIVE);
        saveLesson(
                child,
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(16, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30)
        );
        saveSelectedEvent("미래 선택 일정", LocalDate.of(2026, 9, 20),
                LocalTime.of(10, 0), child.getId(), false);
        saveAllEvent("미래 전체 일정", LocalDate.of(2026, 9, 21),
                LocalTime.of(10, 0), false);
        saveAllEvent("등록 정각 시작 일정", TODAY, LocalTime.of(0, 30), false);
        saveAllEvent("등록 전 시작 일정", TODAY, LocalTime.of(0, 29), false);
        saveSelectedEvent("숨긴 선택 일정", LocalDate.of(2026, 9, 25),
                LocalTime.of(10, 0), child.getId(), true);

        // when: 고정 Clock의 정확한 시작 시각을 포함하는 9월 달력을 조회
        CalendarMonth calendar = calendarService.findMonth(
                parent.getId(),
                child.getId(),
                LocalDate.of(2026, 9, 10)
        );

        // then: 반복 참여·미래 SELECTED·정각 ALL은 보이고 미래 ALL·소급 ALL·HIDDEN은 제외됨
        assertThat(child.getCreatedAt()).isEqualTo(NOW);
        assertThat(regularEntries(calendar))
                .extracting(CalendarEntry::date, CalendarEntry::time)
                .containsExactly(
                        tuple(LocalDate.of(2026, 9, 7), LocalTime.of(16, 0)),
                        tuple(LocalDate.of(2026, 9, 14), LocalTime.of(16, 0)),
                        tuple(LocalDate.of(2026, 9, 21), LocalTime.of(16, 0)),
                        tuple(LocalDate.of(2026, 9, 28), LocalTime.of(16, 0))
                );
        assertThat(eventEntries(calendar)).extracting(CalendarEntry::title)
                .containsExactly(
                        "등록 정각 시작 일정",
                        "미래 선택 일정"
                )
                .doesNotContain(
                        "미래 전체 일정",
                        "등록 전 시작 일정",
                        "숨긴 선택 일정"
                );
    }

    @Test
    @DisplayName("정규수업에는 선택 자녀의 출석 상태만 병합하고 개별 일정은 제외한다")
    void regularLessonsExposeOnlySelectedChildAttendance() {
        // given: 같은 정규수업의 선택 자녀는 출석, 형제 자녀는 결석이고 선택 자녀의 개별 일정도 존재함
        AppUser parent = saveActiveParent("parent.attendance", "출석 조회 학부모");
        Child selectedChild = saveChild(parent, "선택 학생", ChildStatus.ACTIVE);
        Child sibling = saveChild(parent, "형제 학생", ChildStatus.ACTIVE);
        RecurringLesson lesson = saveLesson(
                selectedChild,
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30)
        );
        participationRepository.saveAndFlush(RecurringLessonParticipation.create(
                lesson,
                sibling.getId(),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30)
        ));
        LocalDate attendedDate = LocalDate.of(2026, 9, 7);
        RecurringLessonOccurrence occurrence = occurrenceRepository.saveAndFlush(
                RecurringLessonOccurrence.create(lesson, attendedDate)
        );
        attendanceRepository.saveAndFlush(RecurringLessonAttendance.create(
                occurrence,
                selectedChild.getId(),
                RecurringLessonAttendance.Status.PRESENT
        ));
        attendanceRepository.saveAndFlush(RecurringLessonAttendance.create(
                occurrence,
                sibling.getId(),
                RecurringLessonAttendance.Status.ABSENT
        ));
        saveSelectedEvent(
                "출석 비대상 일정",
                attendedDate,
                LocalTime.of(19, 0),
                selectedChild.getId(),
                false
        );

        // when: 학부모가 선택 자녀의 9월 일정을 조회
        CalendarMonth calendar = calendarService.findMonth(
                parent.getId(),
                selectedChild.getId(),
                attendedDate
        );

        // then: 해당 수업은 출석, 다음 수업은 미입력이고 형제의 결석과 개별 일정에는 출석 상태가 노출되지 않음
        assertThat(day(calendar, attendedDate).entries())
                .extracting(CalendarEntry::kind, CalendarEntry::attendanceState)
                .containsExactly(
                        tuple(ParentScheduleCalendarService.EntryKind.REGULAR,
                                AttendanceState.PRESENT),
                        tuple(ParentScheduleCalendarService.EntryKind.EVENT, null)
                );
        assertThat(day(calendar, LocalDate.of(2026, 9, 14)).entries())
                .singleElement()
                .extracting(CalendarEntry::attendanceState)
                .isEqualTo(AttendanceState.UNRECORDED);
        assertThat(allEntries(calendar))
                .extracting(CalendarEntry::attendanceState)
                .doesNotContain(AttendanceState.ABSENT);
    }

    @Test
    @DisplayName("월 범위 데이터가 1건에서 10건으로 늘어도 조회 SQL 수가 증가하지 않는다")
    void monthlyDataGrowthDoesNotIncreaseQueryCount() {
        // given: 한 자녀에게 규칙·참여·예외·휴관·선택 일정이 각각 한 건인 월간 데이터
        AppUser parent = saveActiveParent("parent.queries", "쿼리 학부모");
        Child child = saveChild(parent, "쿼리 학생", ChildStatus.ACTIVE);
        seedMonthlyData(child, 0);
        Statistics statistics = entityManagerFactory
                .unwrap(SessionFactory.class)
                .getStatistics();
        statistics.clear();

        // when: 1건 달력을 조회한 뒤 각 데이터 종류를 10건으로 늘려 같은 달을 다시 조회
        CalendarMonth singleDataCalendar = calendarService.findMonth(
                parent.getId(),
                child.getId(),
                LocalDate.of(2026, 9, 10)
        );
        long singleDataStatements = statistics.getPrepareStatementCount();
        IntStream.range(1, 10).forEach(index -> seedMonthlyData(child, index));
        statistics.clear();
        CalendarMonth tenDataCalendar = calendarService.findMonth(
                parent.getId(),
                child.getId(),
                LocalDate.of(2026, 9, 10)
        );
        long tenDataStatements = statistics.getPrepareStatementCount();

        // then: 반환 일정·휴관 수는 증가하지만 반복 규칙과 대상 관계를 포함한 SQL 수는 동일함
        assertThat(eventEntries(singleDataCalendar)).hasSize(1);
        assertThat(eventEntries(tenDataCalendar)).hasSize(10);
        assertThat(allClosures(singleDataCalendar)).hasSize(1);
        assertThat(allClosures(tenDataCalendar)).hasSize(10);
        assertThat(regularEntries(tenDataCalendar).size())
                .isGreaterThan(regularEntries(singleDataCalendar).size());
        assertThat(singleDataStatements).isPositive();
        assertThat(tenDataStatements).isEqualTo(singleDataStatements);
    }

    @Test
    @DisplayName("다음 일정 재사용 조회는 366일을 초과하는 범위를 거부한다")
    void reusableEntryQueryRejectsRangeLongerThanThreeHundredSixtySixDays() {
        // given: 시작일부터 367일 뒤까지인 공개 일정 조회 범위
        LocalDate fromDate = LocalDate.of(2026, 1, 1);
        LocalDate toDate = LocalDate.of(2027, 1, 3);

        // when: #29에서 재사용할 자녀 일정 조회로 상한을 넘는 범위를 요청
        // then: 저장소를 조회하지 않고 공통 INVALID_RULE 검증 오류로 거부함
        assertThatThrownBy(() -> calendarService.findEntriesForChild(
                1L,
                1L,
                fromDate,
                toDate
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(INVALID_RULE)
        );
    }

    @Test
    @DisplayName("다음 일정 재사용 조회도 학부모의 자녀 소유권을 확인한다")
    void reusableEntryQueryRejectsAnotherParentsChild() {
        // given: 서로 다른 학부모와 첫 번째 학부모에게만 연결된 자녀
        AppUser owner = saveActiveParent("parent.owner", "자녀 소유 학부모");
        Child child = saveChild(owner, "소유권 확인 학생", ChildStatus.ACTIVE);
        AppUser anotherParent = saveActiveParent("parent.other", "다른 학부모");

        // when: 다른 학부모가 해당 자녀의 재사용 일정 범위를 조회
        // then: 일정 데이터를 반환하지 않고 기존 자녀 소유권 정책과 같은 404 예외로 거부함
        assertThatThrownBy(() -> calendarService.findEntriesForChild(
                anotherParent.getId(),
                child.getId(),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30)
        )).isInstanceOf(ChildDashboardNotFoundException.class);
    }

    private AppUser saveActiveParent(String loginId, String name) {
        AppUser parent = AppUser.createInvitedParent(name, null, null);
        parent.completeInvitation(loginId, "{noop}parent-password");
        return appUserRepository.saveAndFlush(parent);
    }

    private Child saveChild(AppUser parent, String name, ChildStatus status) {
        return childRepository.saveAndFlush(Child.create(
                parent,
                name,
                status,
                SwimLevel.UNASSESSED
        ));
    }

    private RecurringLesson saveLesson(
            Child child,
            Set<DayOfWeek> weekdays,
            LocalTime startTime,
            LocalDate lessonStartDate,
            LocalDate lessonEndDate,
            LocalDate participationStartDate,
            LocalDate participationEndDate
    ) {
        RecurringLesson lesson = RecurringLesson.create(
                lessonStartDate,
                startTime,
                weekdays
        );
        if (lessonEndDate != null) {
            lesson.closeOn(lessonEndDate);
        }
        lessonRepository.saveAndFlush(lesson);
        participationRepository.saveAndFlush(RecurringLessonParticipation.create(
                lesson,
                child.getId(),
                participationStartDate,
                participationEndDate
        ));
        return lesson;
    }

    private void saveTimeChange(
            RecurringLesson lesson,
            LocalDate date,
            LocalTime changedTime
    ) {
        RecurringLessonOccurrence occurrence = RecurringLessonOccurrence.create(lesson, date);
        occurrence.changeStartTime(changedTime);
        occurrenceRepository.saveAndFlush(occurrence);
    }

    private void saveCancellation(RecurringLesson lesson, LocalDate date) {
        RecurringLessonOccurrence occurrence = RecurringLessonOccurrence.create(lesson, date);
        occurrence.cancel();
        occurrenceRepository.saveAndFlush(occurrence);
    }

    private ScheduleEvent saveSelectedEvent(
            String title,
            LocalDate date,
            LocalTime time,
            long childId,
            boolean hidden
    ) {
        ScheduleEvent event = ScheduleEvent.create(
                title,
                ScheduleEvent.TargetScope.SELECTED,
                businessInstant(date, time),
                List.of(childId)
        );
        if (hidden) {
            event.hide();
        }
        return eventRepository.saveAndFlush(event);
    }

    private ScheduleEvent saveAllEvent(
            String title,
            LocalDate date,
            LocalTime time,
            boolean hidden
    ) {
        ScheduleEvent event = ScheduleEvent.create(
                title,
                ScheduleEvent.TargetScope.ALL,
                businessInstant(date, time),
                List.of()
        );
        if (hidden) {
            event.hide();
        }
        return eventRepository.saveAndFlush(event);
    }

    private void seedMonthlyData(Child child, int index) {
        LocalTime lessonTime = LocalTime.of(6 + index, 0);
        RecurringLesson lesson = saveLesson(
                child,
                Set.of(DayOfWeek.WEDNESDAY),
                lessonTime,
                LocalDate.of(2026, 8, 1),
                null,
                LocalDate.of(2026, 8, 1),
                null
        );
        saveTimeChange(
                lesson,
                LocalDate.of(2026, 9, 2),
                lessonTime.plusMinutes(30)
        );
        closureRepository.saveAndFlush(FacilityClosure.createCustom(
                LocalDate.of(2026, 9, 10 + index),
                "쿼리 휴관 " + index
        ));
        saveSelectedEvent(
                "쿼리 일정 " + index,
                LocalDate.of(2026, 9, 18 + index),
                LocalTime.of(20, index),
                child.getId(),
                false
        );
    }

    private static Instant businessInstant(LocalDate date, LocalTime time) {
        return ZonedDateTime.of(date, time, BUSINESS_ZONE).toInstant();
    }

    private static CalendarDay day(CalendarMonth calendar, LocalDate date) {
        return calendar.weeks().stream()
                .flatMap(week -> week.days().stream())
                .filter(candidate -> candidate.date().equals(date))
                .findFirst()
                .orElseThrow();
    }

    private static List<CalendarDay> outsideMonthDays(CalendarMonth calendar) {
        return calendar.weeks().stream()
                .flatMap(week -> week.days().stream())
                .filter(day -> !day.inDisplayMonth())
                .toList();
    }

    private static List<CalendarEntry> allEntries(CalendarMonth calendar) {
        return calendar.weeks().stream()
                .flatMap(week -> week.days().stream())
                .flatMap(day -> day.entries().stream())
                .toList();
    }

    private static List<CalendarEntry> regularEntries(CalendarMonth calendar) {
        return allEntries(calendar).stream()
                .filter(entry -> entry.kind().name().equals("REGULAR"))
                .toList();
    }

    private static List<CalendarEntry> eventEntries(CalendarMonth calendar) {
        return allEntries(calendar).stream()
                .filter(entry -> entry.kind().name().equals("EVENT"))
                .toList();
    }

    private static List<CalendarEntry> entriesOn(
            List<CalendarEntry> entries,
            LocalDate date
    ) {
        return entries.stream()
                .filter(entry -> entry.date().equals(date))
                .toList();
    }

    private static List<ParentScheduleCalendarService.Closure> allClosures(
            CalendarMonth calendar
    ) {
        return calendar.weeks().stream()
                .flatMap(week -> week.days().stream())
                .flatMap(day -> day.closures().stream())
                .toList();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedParentScheduleClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
