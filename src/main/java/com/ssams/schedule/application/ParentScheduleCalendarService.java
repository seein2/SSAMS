package com.ssams.schedule.application;

import com.ssams.child.application.MyChildSummary;
import com.ssams.child.application.ParentChildDashboard;
import com.ssams.child.application.ParentChildDashboardService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_RULE;

@Service
public class ParentScheduleCalendarService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");
    private static final LocalDate MIN_SUPPORTED_DATE = LocalDate.of(1000, 1, 1);
    private static final LocalDate MAX_SUPPORTED_DATE = LocalDate.of(9999, 12, 31);

    private final ParentChildDashboardService dashboardService;
    private final RecurringLessonOccurrenceService lessonOccurrenceService;
    private final RecurringLessonAttendanceService attendanceService;
    private final ScheduleEventService eventService;
    private final FacilityClosureService closureService;
    private final Clock clock;

    public ParentScheduleCalendarService(
            ParentChildDashboardService dashboardService,
            RecurringLessonOccurrenceService lessonOccurrenceService,
            RecurringLessonAttendanceService attendanceService,
            ScheduleEventService eventService,
            FacilityClosureService closureService,
            Clock clock
    ) {
        this.dashboardService = dashboardService;
        this.lessonOccurrenceService = lessonOccurrenceService;
        this.attendanceService = attendanceService;
        this.eventService = eventService;
        this.closureService = closureService;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public CalendarMonth findMonth(
            Long parentId,
            Long childId,
            LocalDate requestedDate
    ) {
        Instant now = clock.instant();
        LocalDate today = now.atZone(BUSINESS_ZONE).toLocalDate();
        LocalDate focusDate = requestedDate == null ? today : requestedDate;
        requireSupportedDate(focusDate);
        ParentChildDashboard dashboard = dashboardService.findDashboard(parentId, childId);

        YearMonth displayMonth = YearMonth.from(focusDate);
        LocalDate monthStart = displayMonth.atDay(1);
        LocalDate monthEnd = displayMonth.atEndOfMonth();
        RangeSchedule rangeSchedule = findRangeSchedule(
                childId.longValue(),
                monthStart,
                monthEnd,
                now
        );
        Map<LocalDate, List<Closure>> closuresByDate = closuresByDate(
                rangeSchedule.activeClosures()
        );
        Map<LocalDate, List<CalendarEntry>> entriesByDate = entriesByDate(
                rangeSchedule.entries()
        );
        LocalDate gridStart = clampSupported(monthStart.with(
                TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY)
        ));
        LocalDate gridEnd = clampSupported(monthEnd.with(
                TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY)
        ));

        return new CalendarMonth(
                childId,
                dashboard.selectableChildren(),
                focusDate,
                today,
                displayMonth,
                adjacentMonthDate(displayMonth, -1),
                adjacentMonthDate(displayMonth, 1),
                buildWeeks(
                        gridStart,
                        gridEnd,
                        focusDate,
                        today,
                        displayMonth,
                        closuresByDate,
                        entriesByDate
                )
        );
    }

    @Transactional(readOnly = true)
    public List<CalendarEntry> findEntriesForChild(
            Long parentId,
            Long childId,
            LocalDate fromDate,
            LocalDate toDate
    ) {
        RecurringLessonOccurrenceService.requireRange(fromDate, toDate);
        Instant now = clock.instant();
        dashboardService.findDashboard(parentId, childId);
        return findRangeSchedule(childId.longValue(), fromDate, toDate, now).entries();
    }

    @Transactional(readOnly = true)
    public NextSchedule findNext(Long parentId, Long childId) {
        Instant now = clock.instant();
        LocalDate today = now.atZone(BUSINESS_ZONE).toLocalDate();
        requireSupportedDate(today);
        dashboardService.findDashboard(parentId, childId);

        Stream<SortableEntry> lessons = lessonOccurrenceService.findNextForChild(childId, now)
                .stream()
                .map(occurrence -> SortableEntry.regular(occurrence, AttendanceState.UNRECORDED));
        Stream<SortableEntry> events = eventService.findNextForChild(childId, now)
                .stream()
                .map(SortableEntry::event);
        CalendarEntry entry = Stream.concat(lessons, events)
                .min(SortableEntry.ORDER)
                .map(SortableEntry::toCalendarEntry)
                .orElse(null);
        return new NextSchedule(today, entry);
    }

    private RangeSchedule findRangeSchedule(
            long childId,
            LocalDate fromDate,
            LocalDate toDate,
            Instant now
    ) {
        RecurringLessonOccurrenceService.requireRange(fromDate, toDate);
        List<FacilityClosureService.ActiveClosure> activeClosures =
                closureService.findActiveBetween(fromDate, toDate);
        Set<LocalDate> closureDates = activeClosures.stream()
                .map(FacilityClosureService.ActiveClosure::closureDate)
                .collect(java.util.stream.Collectors.toCollection(HashSet::new));
        Map<RecurringLessonAttendanceService.LessonDateKey, AttendanceState>
                attendanceByLessonDate = attendanceService.findForChild(
                        childId,
                        fromDate,
                        toDate
                );

        List<SortableEntry> entries = new ArrayList<>();
        lessonOccurrenceService.findForChildWithRule(
                        childId,
                        fromDate,
                        toDate,
                        closureDates
                )
                .forEach(occurrence -> entries.add(SortableEntry.regular(
                        occurrence,
                        attendanceByLessonDate.getOrDefault(
                                new RecurringLessonAttendanceService.LessonDateKey(
                                        occurrence.lessonId(),
                                        occurrence.lessonDate()
                                ),
                                AttendanceState.UNRECORDED
                        )
                )));
        eventService.findForChild(childId, fromDate, toDate, now)
                .forEach(event -> entries.add(SortableEntry.event(event)));
        entries.sort(SortableEntry.ORDER);
        return new RangeSchedule(
                activeClosures,
                entries.stream().map(SortableEntry::toCalendarEntry).toList()
        );
    }

    private static Map<LocalDate, List<CalendarEntry>> entriesByDate(
            List<CalendarEntry> entries
    ) {
        Map<LocalDate, List<CalendarEntry>> result = new HashMap<>();
        entries.forEach(entry -> result.computeIfAbsent(
                entry.date(),
                ignored -> new ArrayList<>()
        ).add(entry));
        result.replaceAll((ignored, dateEntries) -> List.copyOf(dateEntries));
        return Map.copyOf(result);
    }

    private static Map<LocalDate, List<Closure>> closuresByDate(
            List<FacilityClosureService.ActiveClosure> activeClosures
    ) {
        Map<LocalDate, List<Closure>> result = new HashMap<>();
        activeClosures.forEach(closure -> result.computeIfAbsent(
                closure.closureDate(),
                ignored -> new ArrayList<>()
        ).add(new Closure(closure.name())));
        result.replaceAll((ignored, closures) -> List.copyOf(closures));
        return Map.copyOf(result);
    }

    private static List<CalendarWeek> buildWeeks(
            LocalDate gridStart,
            LocalDate gridEnd,
            LocalDate focusDate,
            LocalDate today,
            YearMonth displayMonth,
            Map<LocalDate, List<Closure>> closuresByDate,
            Map<LocalDate, List<CalendarEntry>> entriesByDate
    ) {
        List<CalendarWeek> weeks = new ArrayList<>();
        List<CalendarDay> currentWeek = new ArrayList<>(7);
        for (LocalDate date = gridStart; !date.isAfter(gridEnd); date = date.plusDays(1)) {
            boolean inDisplayMonth = YearMonth.from(date).equals(displayMonth);
            currentWeek.add(new CalendarDay(
                    date,
                    inDisplayMonth,
                    date.equals(today),
                    date.equals(focusDate),
                    inDisplayMonth
                            ? closuresByDate.getOrDefault(date, List.of())
                            : List.of(),
                    inDisplayMonth
                            ? entriesByDate.getOrDefault(date, List.of())
                            : List.of()
            ));
            if (currentWeek.size() == 7) {
                weeks.add(new CalendarWeek(List.copyOf(currentWeek)));
                currentWeek.clear();
            }
        }
        if (!currentWeek.isEmpty()) {
            weeks.add(new CalendarWeek(List.copyOf(currentWeek)));
        }
        return List.copyOf(weeks);
    }

    private static LocalDate adjacentMonthDate(YearMonth displayMonth, long months) {
        try {
            LocalDate adjacent = displayMonth.plusMonths(months).atDay(1);
            if (adjacent.isBefore(MIN_SUPPORTED_DATE)
                    || adjacent.isAfter(MAX_SUPPORTED_DATE)) {
                return displayMonth.atDay(1);
            }
            return adjacent;
        } catch (DateTimeException exception) {
            return displayMonth.atDay(1);
        }
    }

    private static void requireSupportedDate(LocalDate date) {
        if (date.getYear() < 1000 || date.getYear() > 9999) {
            throw new ScheduleValidationException(INVALID_RULE);
        }
    }

    private static LocalDate clampSupported(LocalDate date) {
        if (date.isBefore(MIN_SUPPORTED_DATE)) {
            return MIN_SUPPORTED_DATE;
        }
        if (date.isAfter(MAX_SUPPORTED_DATE)) {
            return MAX_SUPPORTED_DATE;
        }
        return date;
    }

    public record NextSchedule(LocalDate today, CalendarEntry entry) {

        @Override
        public String toString() {
            return "NextSchedule{today=" + today + ", entry=[REDACTED]}";
        }
    }

    public record CalendarMonth(
            long selectedChildId,
            List<MyChildSummary> selectableChildren,
            LocalDate focusDate,
            LocalDate today,
            YearMonth displayMonth,
            LocalDate previousMonthDate,
            LocalDate nextMonthDate,
            List<CalendarWeek> weeks
    ) {

        public CalendarMonth {
            selectableChildren = List.copyOf(selectableChildren);
            weeks = List.copyOf(weeks);
        }

        public CalendarDay focusedDay() {
            return weeks.stream()
                    .flatMap(week -> week.days().stream())
                    .filter(CalendarDay::focused)
                    .findFirst()
                    .orElseThrow();
        }

        @Override
        public String toString() {
            return "CalendarMonth{child=[REDACTED], focusDate=" + focusDate
                    + ", displayMonth=" + displayMonth + ", weeks=[REDACTED]}";
        }
    }

    public record CalendarWeek(List<CalendarDay> days) {

        public CalendarWeek {
            days = List.copyOf(days);
        }

        @Override
        public String toString() {
            return "CalendarWeek{days=[REDACTED]}";
        }
    }

    public record CalendarDay(
            LocalDate date,
            boolean inDisplayMonth,
            boolean today,
            boolean focused,
            List<Closure> closures,
            List<CalendarEntry> entries
    ) {

        public CalendarDay {
            closures = List.copyOf(closures);
            entries = List.copyOf(entries);
        }

        public boolean closureDay() {
            return !closures.isEmpty();
        }

        @Override
        public String toString() {
            return "CalendarDay{date=" + date + ", entries=[REDACTED]}";
        }
    }

    public record Closure(String name) {

        @Override
        public String toString() {
            return "Closure{name=[REDACTED]}";
        }
    }

    public record CalendarEntry(
            EntryKind kind,
            String title,
            LessonLabel lessonLabel,
            LocalDate date,
            LocalTime time,
            AttendanceState attendanceState
    ) {

        @Override
        public String toString() {
            return "CalendarEntry{kind=" + kind + ", title=[REDACTED], date="
                    + date + ", time=" + time + '}';
        }
    }

    public record LessonLabel(List<DayOfWeek> weekdays) {

        public LessonLabel {
            weekdays = List.copyOf(weekdays);
        }
    }

    public enum EntryKind {
        REGULAR,
        EVENT
    }

    private record SortableEntry(
            EntryKind kind,
            String title,
            LessonLabel lessonLabel,
            LocalDate date,
            LocalTime time,
            long sourceId,
            AttendanceState attendanceState
    ) {

        private static final Comparator<SortableEntry> ORDER = Comparator
                .comparing(SortableEntry::date)
                .thenComparing(SortableEntry::time)
                .thenComparing(SortableEntry::kind)
                .thenComparingLong(SortableEntry::sourceId);

        private static SortableEntry regular(
                RecurringLessonOccurrenceService.ChildLessonOccurrence occurrence,
                AttendanceState attendanceState
        ) {
            return new SortableEntry(
                    EntryKind.REGULAR,
                    null,
                    new LessonLabel(occurrence.weekdays()),
                    occurrence.lessonDate(),
                    occurrence.startTime(),
                    occurrence.lessonId(),
                    attendanceState
            );
        }

        private static SortableEntry event(ScheduleEventService.EventSummary event) {
            return new SortableEntry(
                    EntryKind.EVENT,
                    event.title(),
                    null,
                    event.eventDate(),
                    event.startTime(),
                    event.id(),
                    null
            );
        }

        private CalendarEntry toCalendarEntry() {
            return new CalendarEntry(
                    kind,
                    title,
                    lessonLabel,
                    date,
                    time,
                    attendanceState
            );
        }
    }

    private record RangeSchedule(
            List<FacilityClosureService.ActiveClosure> activeClosures,
            List<CalendarEntry> entries
    ) {

        private RangeSchedule {
            activeClosures = List.copyOf(activeClosures);
            entries = List.copyOf(entries);
        }
    }
}
