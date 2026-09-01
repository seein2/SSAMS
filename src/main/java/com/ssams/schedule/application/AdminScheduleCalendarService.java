package com.ssams.schedule.application;

import com.ssams.schedule.domain.FacilityClosure;
import com.ssams.schedule.domain.RecurringLessonOccurrence;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.DayOfWeek;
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

import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_RULE;

@Service
public class AdminScheduleCalendarService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");
    private static final LocalDate MIN_SUPPORTED_DATE = LocalDate.of(1000, 1, 1);
    private static final LocalDate MAX_SUPPORTED_DATE = LocalDate.of(9999, 12, 31);

    private final RecurringLessonOccurrenceService lessonOccurrenceService;
    private final ScheduleEventService eventService;
    private final FacilityClosureService closureService;
    private final Clock clock;

    public AdminScheduleCalendarService(
            RecurringLessonOccurrenceService lessonOccurrenceService,
            ScheduleEventService eventService,
            FacilityClosureService closureService,
            Clock clock
    ) {
        this.lessonOccurrenceService = lessonOccurrenceService;
        this.eventService = eventService;
        this.closureService = closureService;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public CalendarDay findToday() {
        LocalDate today = currentDate();
        Map<LocalDate, List<CalendarEntry>> entriesByDate = findEntriesByDate(today, today);
        List<CalendarEntry> entries = List.copyOf(entriesByDate.getOrDefault(today, List.of()));
        return new CalendarDay(
                today,
                true,
                true,
                true,
                entries.stream().anyMatch(entry -> entry.kind() == EntryKind.CLOSURE),
                entries
        );
    }

    @Transactional(readOnly = true)
    public CalendarMonth findMonth(LocalDate requestedDate) {
        LocalDate today = currentDate();
        LocalDate focusDate = requestedDate == null ? today : requestedDate;
        requireSupportedDate(focusDate);

        YearMonth displayMonth = YearMonth.from(focusDate);
        LocalDate rangeStart = clampSupported(displayMonth.atDay(1)
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY)));
        LocalDate rangeEnd = clampSupported(displayMonth.atEndOfMonth()
                .with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY)));

        Map<LocalDate, List<CalendarEntry>> entriesByDate = findEntriesByDate(
                rangeStart,
                rangeEnd
        );

        return new CalendarMonth(
                focusDate,
                today,
                displayMonth,
                adjacentMonthDate(displayMonth, -1),
                adjacentMonthDate(displayMonth, 1),
                buildWeeks(
                        rangeStart,
                        rangeEnd,
                        focusDate,
                        today,
                        displayMonth,
                        entriesByDate
                )
        );
    }

    private Map<LocalDate, List<CalendarEntry>> findEntriesByDate(
            LocalDate rangeStart,
            LocalDate rangeEnd
    ) {
        List<FacilityClosureService.ActiveClosure> activeClosures =
                closureService.findActiveBetween(rangeStart, rangeEnd);
        Set<LocalDate> closureDates = activeClosures.stream()
                .map(FacilityClosureService.ActiveClosure::closureDate)
                .collect(java.util.stream.Collectors.toCollection(HashSet::new));

        Map<LocalDate, List<CalendarEntry>> entriesByDate = new HashMap<>();
        activeClosures.forEach(closure -> addEntry(
                entriesByDate,
                CalendarEntry.closure(closure)
        ));
        lessonOccurrenceService.findAllIncludingExceptions(rangeStart, rangeEnd)
                .forEach(occurrence -> addEntry(
                        entriesByDate,
                        CalendarEntry.lesson(
                                occurrence,
                                closureDates.contains(occurrence.lessonDate())
                        )
                ));
        eventService.findInRange(rangeStart, rangeEnd)
                .forEach(event -> addEntry(entriesByDate, CalendarEntry.event(event)));
        entriesByDate.values().forEach(entries -> entries.sort(CalendarEntry.ORDER));
        return entriesByDate;
    }

    private LocalDate currentDate() {
        return LocalDate.now(clock.withZone(BUSINESS_ZONE));
    }

    private static List<CalendarWeek> buildWeeks(
            LocalDate rangeStart,
            LocalDate rangeEnd,
            LocalDate focusDate,
            LocalDate today,
            YearMonth displayMonth,
            Map<LocalDate, List<CalendarEntry>> entriesByDate
    ) {
        List<CalendarWeek> weeks = new ArrayList<>();
        List<CalendarDay> currentWeek = new ArrayList<>(7);
        for (LocalDate day = rangeStart; !day.isAfter(rangeEnd); day = day.plusDays(1)) {
            List<CalendarEntry> entries = List.copyOf(
                    entriesByDate.getOrDefault(day, List.of())
            );
            currentWeek.add(new CalendarDay(
                    day,
                    YearMonth.from(day).equals(displayMonth),
                    day.equals(today),
                    day.equals(focusDate),
                    entries.stream().anyMatch(entry -> entry.kind() == EntryKind.CLOSURE),
                    entries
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

    private static void addEntry(
            Map<LocalDate, List<CalendarEntry>> entriesByDate,
            CalendarEntry entry
    ) {
        entriesByDate.computeIfAbsent(entry.date(), ignored -> new ArrayList<>()).add(entry);
    }

    private static LocalDate adjacentMonthDate(YearMonth displayMonth, long months) {
        try {
            return displayMonth.plusMonths(months).atDay(1);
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

    public record CalendarMonth(
            LocalDate focusDate,
            LocalDate today,
            YearMonth displayMonth,
            LocalDate previousMonthDate,
            LocalDate nextMonthDate,
            List<CalendarWeek> weeks
    ) {

        public CalendarMonth {
            weeks = List.copyOf(weeks);
        }

        public CalendarEntry focusedLesson(Long lessonId) {
            if (lessonId == null || lessonId <= 0) {
                return null;
            }
            return weeks.stream()
                    .flatMap(week -> week.days().stream())
                    .filter(day -> day.date().equals(focusDate))
                    .flatMap(day -> day.entries().stream())
                    .filter(entry -> entry.kind() == EntryKind.LESSON)
                    .filter(entry -> entry.resourceId() == lessonId)
                    .findFirst()
                    .orElse(null);
        }
    }

    public record CalendarWeek(List<CalendarDay> days) {

        public CalendarWeek {
            days = List.copyOf(days);
        }
    }

    public record CalendarDay(
            LocalDate date,
            boolean inDisplayMonth,
            boolean today,
            boolean focused,
            boolean closureDay,
            List<CalendarEntry> entries
    ) {

        public CalendarDay {
            entries = List.copyOf(entries);
        }
    }

    public record CalendarEntry(
            EntryKind kind,
            EntryState state,
            FacilityClosure.Source source,
            String title,
            LocalDate date,
            LocalTime time,
            LocalTime originalTime,
            long resourceId,
            boolean closureExcluded
    ) {

        private static final Comparator<CalendarEntry> ORDER = Comparator
                .comparingInt((CalendarEntry entry) -> entry.kind == EntryKind.CLOSURE ? 0 : 1)
                .thenComparing(entry -> entry.time, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(entry -> entry.kind)
                .thenComparing(entry -> entry.title, Comparator.nullsFirst(Comparator.naturalOrder()));

        private static CalendarEntry closure(FacilityClosureService.ActiveClosure closure) {
            return new CalendarEntry(
                    EntryKind.CLOSURE,
                    EntryState.NORMAL,
                    closure.source(),
                    closure.name(),
                    closure.closureDate(),
                    null,
                    null,
                    closure.id(),
                    false
            );
        }

        private static CalendarEntry lesson(
                RecurringLessonOccurrenceService.AdminLessonOccurrence occurrence,
                boolean closureExcluded
        ) {
            LocalTime changedTime = occurrence.effectiveStartTime();
            return new CalendarEntry(
                    EntryKind.LESSON,
                    entryState(occurrence.status()),
                    null,
                    null,
                    occurrence.lessonDate(),
                    changedTime == null ? occurrence.originalStartTime() : changedTime,
                    occurrence.originalStartTime(),
                    occurrence.lessonId(),
                    closureExcluded
            );
        }

        private static CalendarEntry event(ScheduleEventService.EventSummary event) {
            return new CalendarEntry(
                    EntryKind.EVENT,
                    EntryState.NORMAL,
                    null,
                    event.title(),
                    event.eventDate(),
                    event.startTime(),
                    null,
                    event.id(),
                    false
            );
        }

        public LocalTime effectiveTime() {
            return state == EntryState.CANCELLED ? null : time;
        }

        private static EntryState entryState(
                RecurringLessonOccurrence.Status status
        ) {
            return switch (status) {
                case NORMAL -> EntryState.NORMAL;
                case TIME_CHANGED -> EntryState.TIME_CHANGED;
                case CANCELLED -> EntryState.CANCELLED;
            };
        }
    }

    public enum EntryKind {
        LESSON,
        EVENT,
        CLOSURE
    }

    public enum EntryState {
        NORMAL,
        TIME_CHANGED,
        CANCELLED
    }
}
