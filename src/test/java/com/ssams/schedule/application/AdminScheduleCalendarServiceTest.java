package com.ssams.schedule.application;

import com.ssams.schedule.application.AdminScheduleCalendarService.CalendarDay;
import com.ssams.schedule.application.AdminScheduleCalendarService.CalendarEntry;
import com.ssams.schedule.application.AdminScheduleCalendarService.EntryKind;
import com.ssams.schedule.application.RecurringLessonOccurrenceService.AdminLessonOccurrence;
import com.ssams.schedule.application.ScheduleEventService.EventSummary;
import com.ssams.schedule.domain.FacilityClosure;
import com.ssams.schedule.domain.RecurringLessonOccurrence;
import com.ssams.schedule.domain.ScheduleEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminScheduleCalendarServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 1);

    @Mock
    RecurringLessonOccurrenceService lessonOccurrenceService;

    @Mock
    ScheduleEventService eventService;

    @Mock
    FacilityClosureService closureService;

    @Test
    void todayIncludesLessonsEventsAndClosuresInDisplayOrder() {
        // given: 서울 기준 오늘에 수업·특별 일정·휴관이 모두 등록됨
        when(closureService.findActiveBetween(TODAY, TODAY)).thenReturn(List.of(
                new FacilityClosureService.ActiveClosure(
                        31L,
                        TODAY,
                        FacilityClosure.Source.CUSTOM,
                        "시설 점검"
                )
        ));
        when(lessonOccurrenceService.findAllIncludingExceptions(TODAY, TODAY)).thenReturn(List.of(
                new AdminLessonOccurrence(
                        11L,
                        TODAY,
                        LocalTime.of(16, 0),
                        LocalTime.of(17, 0),
                        RecurringLessonOccurrence.Status.TIME_CHANGED
                )
        ));
        when(eventService.findInRange(TODAY, TODAY)).thenReturn(List.of(
                new EventSummary(
                        21L,
                        "승급 평가",
                        TODAY,
                        LocalTime.of(15, 0),
                        ScheduleEvent.TargetScope.ALL,
                        true
                )
        ));
        AdminScheduleCalendarService service = new AdminScheduleCalendarService(
                lessonOccurrenceService,
                eventService,
                closureService,
                Clock.fixed(Instant.parse("2026-08-31T15:30:00Z"), ZoneOffset.UTC)
        );

        // when: 관리자 홈용 오늘 일정을 조회
        CalendarDay today = service.findToday();

        // then: 오늘 하루만 조회하고 휴관·특별 일정·수업 순으로 기존 달력 정보를 반환
        assertThat(today.date()).isEqualTo(TODAY);
        assertThat(today.today()).isTrue();
        assertThat(today.focused()).isTrue();
        assertThat(today.closureDay()).isTrue();
        assertThat(today.entries())
                .extracting(CalendarEntry::kind)
                .containsExactly(EntryKind.CLOSURE, EntryKind.EVENT, EntryKind.LESSON);
        assertThat(today.entries())
                .filteredOn(entry -> entry.kind() == EntryKind.LESSON)
                .singleElement()
                .satisfies(entry -> {
                    assertThat(entry.time()).isEqualTo(LocalTime.of(17, 0));
                    assertThat(entry.originalTime()).isEqualTo(LocalTime.of(16, 0));
                    assertThat(entry.closureExcluded()).isTrue();
                });
        verify(closureService).findActiveBetween(TODAY, TODAY);
        verify(lessonOccurrenceService).findAllIncludingExceptions(TODAY, TODAY);
        verify(eventService).findInRange(TODAY, TODAY);
    }
}
