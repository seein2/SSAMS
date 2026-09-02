package com.ssams.schedule.application;

import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonOccurrence;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonAttendanceRepository;
import com.ssams.schedule.repository.RecurringLessonOccurrenceRepository;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.ssams.schedule.application.ScheduleValidationException.Reason.ENDED_RULE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.ATTENDANCE_EXISTS;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_OCCURRENCE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_RULE;

@Service
public class RecurringLessonOccurrenceService {

    private static final long MAX_QUERY_DAYS = 366;

    private final RecurringLessonRepository lessonRepository;
    private final RecurringLessonParticipationRepository participationRepository;
    private final RecurringLessonOccurrenceRepository occurrenceRepository;
    private final RecurringLessonAttendanceRepository attendanceRepository;
    private final FacilityClosureService closureService;

    public RecurringLessonOccurrenceService(
            RecurringLessonRepository lessonRepository,
            RecurringLessonParticipationRepository participationRepository,
            RecurringLessonOccurrenceRepository occurrenceRepository,
            RecurringLessonAttendanceRepository attendanceRepository,
            FacilityClosureService closureService
    ) {
        this.lessonRepository = lessonRepository;
        this.participationRepository = participationRepository;
        this.occurrenceRepository = occurrenceRepository;
        this.attendanceRepository = attendanceRepository;
        this.closureService = closureService;
    }

    @Transactional
    public void cancel(long lessonId, LocalDate lessonDate) {
        RecurringLesson lesson = lockActiveLesson(lessonId);
        requireScheduledDate(lesson, lessonDate);
        RecurringLessonOccurrence occurrence = findOrCreate(lesson, lessonDate);
        if (hasAttendance(occurrence)) {
            throw new ScheduleValidationException(ATTENDANCE_EXISTS);
        }
        occurrence.cancel();
        occurrenceRepository.save(occurrence);
    }

    @Transactional
    public void changeTime(
            long lessonId,
            LocalDate lessonDate,
            LocalTime changedStartTime
    ) {
        RecurringLesson lesson = lockActiveLesson(lessonId);
        requireScheduledDate(lesson, lessonDate);
        LocalTime requiredStartTime = requireStartTime(changedStartTime);
        if (lesson.getStartTime().equals(requiredStartTime)) {
            restoreOrDelete(lessonId, lessonDate);
            return;
        }
        RecurringLessonOccurrence occurrence = findOrCreate(lesson, lessonDate);
        occurrence.changeStartTime(requiredStartTime);
        occurrenceRepository.save(occurrence);
    }

    @Transactional
    public void restore(long lessonId, LocalDate lessonDate) {
        RecurringLesson lesson = lockActiveLesson(lessonId);
        requireScheduledDate(lesson, lessonDate);
        restoreOrDelete(lessonId, lessonDate);
    }

    @Transactional(readOnly = true)
    public List<LessonOccurrence> findAll(LocalDate fromDate, LocalDate toDate) {
        Set<LocalDate> closureDates = activeClosureDates(fromDate, toDate);
        return findAllIncludingExceptions(fromDate, toDate).stream()
                .filter(occurrence -> occurrence.status()
                        != RecurringLessonOccurrence.Status.CANCELLED)
                .filter(occurrence -> !closureDates.contains(occurrence.lessonDate()))
                .map(AdminLessonOccurrence::toEffectiveOccurrence)
                .sorted(LessonOccurrence.ORDER)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<AdminLessonOccurrence> findAllIncludingExceptions(
            LocalDate fromDate,
            LocalDate toDate
    ) {
        requireRange(fromDate, toDate);
        List<RecurringLesson> lessons = lessonRepository.findAllOverlapping(fromDate, toDate);
        Map<OccurrenceKey, RecurringLessonOccurrence> exceptions = findExceptions(
                lessons,
                fromDate,
                toDate
        );
        return lessons
                .stream()
                .flatMap(lesson -> calculate(lesson, fromDate, toDate).stream()
                        .map(occurrence -> toAdminOccurrence(occurrence, exceptions.get(
                                new OccurrenceKey(
                                        occurrence.lessonId(),
                                        occurrence.lessonDate()
                                )
                        ))))
                .sorted(AdminLessonOccurrence.ORDER)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<LessonOccurrence> findForChild(
            long childId,
            LocalDate fromDate,
            LocalDate toDate
    ) {
        return findForChildWithRule(childId, fromDate, toDate).stream()
                .map(ChildLessonOccurrence::toLessonOccurrence)
                .toList();
    }

    List<ChildLessonOccurrence> findForChildWithRule(
            long childId,
            LocalDate fromDate,
            LocalDate toDate
    ) {
        return findForChildWithRule(
                childId,
                fromDate,
                toDate,
                activeClosureDates(fromDate, toDate)
        );
    }

    List<ChildLessonOccurrence> findForChildWithRule(
            long childId,
            LocalDate fromDate,
            LocalDate toDate,
            Set<LocalDate> closureDates
    ) {
        requireRange(fromDate, toDate);
        Set<LocalDate> requiredClosureDates = Set.copyOf(closureDates);
        List<RecurringLessonParticipation> participations = participationRepository
                .findAllForChildOverlapping(childId, fromDate, toDate);
        Map<Long, List<RecurringLessonParticipation>> byLesson = participations.stream()
                .collect(Collectors.groupingBy(period -> period.getRecurringLesson().getId()));
        List<RecurringLesson> lessons = byLesson.values().stream()
                .map(List::getFirst)
                .map(RecurringLessonParticipation::getRecurringLesson)
                .toList();
        Map<OccurrenceKey, RecurringLessonOccurrence> exceptions = findExceptions(
                lessons,
                fromDate,
                toDate
        );
        List<ChildLessonOccurrence> result = new ArrayList<>();
        for (List<RecurringLessonParticipation> periods : byLesson.values()) {
            RecurringLesson lesson = periods.getFirst().getRecurringLesson();
            for (LessonOccurrence occurrence : calculate(lesson, fromDate, toDate)) {
                RecurringLessonOccurrence exception = exceptions.get(new OccurrenceKey(
                        occurrence.lessonId(),
                        occurrence.lessonDate()
                ));
                if ((exception == null
                        || exception.getStatus()
                        != RecurringLessonOccurrence.Status.CANCELLED)
                        && !requiredClosureDates.contains(occurrence.lessonDate())
                        && periods.stream().anyMatch(
                                period -> period.includes(occurrence.lessonDate())
                        )) {
                    LessonOccurrence effective = toEffectiveOccurrence(
                            occurrence,
                            exception
                    );
                    result.add(new ChildLessonOccurrence(
                            effective.lessonId(),
                            effective.lessonDate(),
                            effective.startTime(),
                            lesson.getWeekdays().stream()
                                    .sorted(Comparator.comparingInt(DayOfWeek::getValue))
                                    .toList()
                    ));
                }
            }
        }
        result.sort(ChildLessonOccurrence.ORDER);
        return List.copyOf(result);
    }

    private Set<LocalDate> activeClosureDates(LocalDate fromDate, LocalDate toDate) {
        requireRange(fromDate, toDate);
        return closureService.findActiveBetween(fromDate, toDate)
                .stream()
                .map(FacilityClosureService.ActiveClosure::closureDate)
                .collect(Collectors.toCollection(HashSet::new));
    }

    private RecurringLesson lockActiveLesson(long lessonId) {
        RecurringLesson lesson = lessonRepository.findByIdForUpdate(lessonId)
                .orElseThrow(ScheduleNotFoundException::new);
        lesson.getWeekdays().size();
        if (lesson.getEndDate() != null) {
            throw new ScheduleValidationException(ENDED_RULE);
        }
        return lesson;
    }

    private RecurringLessonOccurrence findOrCreate(
            RecurringLesson lesson,
            LocalDate lessonDate
    ) {
        return occurrenceRepository.findByLessonAndDateForUpdate(
                lesson.getId(),
                lessonDate
        ).orElseGet(() -> RecurringLessonOccurrence.create(lesson, lessonDate));
    }

    private void restoreOrDelete(long lessonId, LocalDate lessonDate) {
        occurrenceRepository.findByLessonAndDateForUpdate(lessonId, lessonDate)
                .ifPresent(occurrence -> {
                    if (hasAttendance(occurrence)
                            || occurrence.getAttendanceRevision() > 0) {
                        occurrence.restore();
                        return;
                    }
                    occurrenceRepository.delete(occurrence);
                });
    }

    private boolean hasAttendance(RecurringLessonOccurrence occurrence) {
        return occurrence.getId() != null
                && attendanceRepository.existsByOccurrence_Id(occurrence.getId());
    }

    private static List<LessonOccurrence> calculate(
            RecurringLesson lesson,
            LocalDate fromDate,
            LocalDate toDate
    ) {
        LocalDate firstDate = fromDate.isAfter(lesson.getStartDate())
                ? fromDate
                : lesson.getStartDate();
        LocalDate lastDate = lesson.getEndDate() == null || toDate.isBefore(lesson.getEndDate())
                ? toDate
                : lesson.getEndDate();
        if (firstDate.isAfter(lastDate)) {
            return List.of();
        }
        List<LessonOccurrence> result = new ArrayList<>();
        for (LocalDate date = firstDate; !date.isAfter(lastDate); date = date.plusDays(1)) {
            if (lesson.occursOn(date)) {
                result.add(new LessonOccurrence(
                        lesson.getId(),
                        date,
                        lesson.getStartTime()
                ));
            }
        }
        return result;
    }

    private Map<OccurrenceKey, RecurringLessonOccurrence> findExceptions(
            List<RecurringLesson> lessons,
            LocalDate fromDate,
            LocalDate toDate
    ) {
        if (lessons.isEmpty()) {
            return Map.of();
        }
        return occurrenceRepository.findAllForLessonsInRange(
                        lessons.stream().map(RecurringLesson::getId).toList(),
                        fromDate,
                        toDate
                ).stream()
                .collect(Collectors.toMap(
                        occurrence -> new OccurrenceKey(
                                occurrence.getRecurringLesson().getId(),
                                occurrence.getLessonDate()
                        ),
                        occurrence -> occurrence
                ));
    }

    private static AdminLessonOccurrence toAdminOccurrence(
            LessonOccurrence calculated,
            RecurringLessonOccurrence exception
    ) {
        if (exception == null) {
            return new AdminLessonOccurrence(
                    calculated.lessonId(),
                    calculated.lessonDate(),
                    calculated.startTime(),
                    calculated.startTime(),
                    RecurringLessonOccurrence.Status.NORMAL
            );
        }
        return new AdminLessonOccurrence(
                calculated.lessonId(),
                calculated.lessonDate(),
                calculated.startTime(),
                exception.effectiveStartTime(calculated.startTime()),
                exception.getStatus()
        );
    }

    private static LessonOccurrence toEffectiveOccurrence(
            LessonOccurrence calculated,
            RecurringLessonOccurrence exception
    ) {
        if (exception == null
                || exception.getStatus() == RecurringLessonOccurrence.Status.NORMAL) {
            return calculated;
        }
        return new LessonOccurrence(
                calculated.lessonId(),
                calculated.lessonDate(),
                exception.effectiveStartTime(calculated.startTime())
        );
    }

    static void requireRange(LocalDate fromDate, LocalDate toDate) {
        if (fromDate == null
                || toDate == null
                || toDate.isBefore(fromDate)
                || ChronoUnit.DAYS.between(fromDate, toDate) > MAX_QUERY_DAYS) {
            throw new ScheduleValidationException(INVALID_RULE);
        }
    }

    private static void requireScheduledDate(
            RecurringLesson lesson,
            LocalDate lessonDate
    ) {
        if (lessonDate == null || !lesson.occursOn(lessonDate)) {
            throw new ScheduleValidationException(INVALID_OCCURRENCE);
        }
    }

    private static LocalTime requireStartTime(LocalTime startTime) {
        if (startTime == null
                || startTime.getSecond() != 0
                || startTime.getNano() != 0) {
            throw new ScheduleValidationException(INVALID_OCCURRENCE);
        }
        return startTime;
    }

    public record LessonOccurrence(long lessonId, LocalDate lessonDate, LocalTime startTime) {

        private static final Comparator<LessonOccurrence> ORDER = Comparator
                .comparing(LessonOccurrence::lessonDate)
                .thenComparing(LessonOccurrence::startTime)
                .thenComparingLong(LessonOccurrence::lessonId);
    }

    record ChildLessonOccurrence(
            long lessonId,
            LocalDate lessonDate,
            LocalTime startTime,
            List<DayOfWeek> weekdays
    ) {

        private static final Comparator<ChildLessonOccurrence> ORDER = Comparator
                .comparing(ChildLessonOccurrence::lessonDate)
                .thenComparing(ChildLessonOccurrence::startTime)
                .thenComparingLong(ChildLessonOccurrence::lessonId);

        public ChildLessonOccurrence {
            weekdays = List.copyOf(weekdays);
        }

        private LessonOccurrence toLessonOccurrence() {
            return new LessonOccurrence(lessonId, lessonDate, startTime);
        }
    }

    public record AdminLessonOccurrence(
            long lessonId,
            LocalDate lessonDate,
            LocalTime originalStartTime,
            LocalTime effectiveStartTime,
            RecurringLessonOccurrence.Status status
    ) {

        private static final Comparator<AdminLessonOccurrence> ORDER = Comparator
                .comparing(AdminLessonOccurrence::lessonDate)
                .thenComparing(
                        occurrence -> occurrence.effectiveStartTime() == null
                                ? occurrence.originalStartTime()
                                : occurrence.effectiveStartTime()
                )
                .thenComparingLong(AdminLessonOccurrence::lessonId);

        private LessonOccurrence toEffectiveOccurrence() {
            return new LessonOccurrence(lessonId, lessonDate, effectiveStartTime);
        }
    }

    private record OccurrenceKey(long lessonId, LocalDate lessonDate) {
    }
}
