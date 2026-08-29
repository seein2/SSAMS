package com.ssams.schedule.application;

import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_RULE;

@Service
public class RecurringLessonOccurrenceService {

    private static final long MAX_QUERY_DAYS = 366;

    private final RecurringLessonRepository lessonRepository;
    private final RecurringLessonParticipationRepository participationRepository;

    public RecurringLessonOccurrenceService(
            RecurringLessonRepository lessonRepository,
            RecurringLessonParticipationRepository participationRepository
    ) {
        this.lessonRepository = lessonRepository;
        this.participationRepository = participationRepository;
    }

    @Transactional(readOnly = true)
    public List<LessonOccurrence> findAll(LocalDate fromDate, LocalDate toDate) {
        requireRange(fromDate, toDate);
        return lessonRepository.findAllOverlapping(fromDate, toDate)
                .stream()
                .flatMap(lesson -> calculate(lesson, fromDate, toDate).stream())
                .sorted(LessonOccurrence.ORDER)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<LessonOccurrence> findForChild(
            long childId,
            LocalDate fromDate,
            LocalDate toDate
    ) {
        requireRange(fromDate, toDate);
        List<RecurringLessonParticipation> participations = participationRepository
                .findAllForChildOverlapping(childId, fromDate, toDate);
        Map<Long, List<RecurringLessonParticipation>> byLesson = participations.stream()
                .collect(Collectors.groupingBy(period -> period.getRecurringLesson().getId()));
        List<LessonOccurrence> result = new ArrayList<>();
        for (List<RecurringLessonParticipation> periods : byLesson.values()) {
            RecurringLesson lesson = periods.getFirst().getRecurringLesson();
            for (LessonOccurrence occurrence : calculate(lesson, fromDate, toDate)) {
                if (periods.stream().anyMatch(period -> period.includes(occurrence.lessonDate()))) {
                    result.add(occurrence);
                }
            }
        }
        result.sort(LessonOccurrence.ORDER);
        return List.copyOf(result);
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

    private static void requireRange(LocalDate fromDate, LocalDate toDate) {
        if (fromDate == null
                || toDate == null
                || toDate.isBefore(fromDate)
                || ChronoUnit.DAYS.between(fromDate, toDate) > MAX_QUERY_DAYS) {
            throw new ScheduleValidationException(INVALID_RULE);
        }
    }

    public record LessonOccurrence(long lessonId, LocalDate lessonDate, LocalTime startTime) {

        private static final Comparator<LessonOccurrence> ORDER = Comparator
                .comparing(LessonOccurrence::lessonDate)
                .thenComparing(LessonOccurrence::startTime)
                .thenComparingLong(LessonOccurrence::lessonId);
    }
}
