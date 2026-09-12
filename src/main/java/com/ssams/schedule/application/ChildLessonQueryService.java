package com.ssams.schedule.application;

import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class ChildLessonQueryService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");

    private final RecurringLessonParticipationRepository participationRepository;
    private final RecurringLessonRepository lessonRepository;
    private final RecurringLessonOccurrenceService occurrenceService;
    private final Clock clock;

    public ChildLessonQueryService(
            RecurringLessonParticipationRepository participationRepository,
            RecurringLessonRepository lessonRepository,
            RecurringLessonOccurrenceService occurrenceService,
            Clock clock
    ) {
        this.participationRepository = participationRepository;
        this.lessonRepository = lessonRepository;
        this.occurrenceService = occurrenceService;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Set<Long> findChildIdsWithEffectiveLessonOn(LocalDate date) {
        List<Long> lessonIds = occurrenceService.findAll(date, date).stream()
                .map(RecurringLessonOccurrenceService.LessonOccurrence::lessonId)
                .toList();
        if (lessonIds.isEmpty()) {
            return Set.of();
        }
        return participationRepository.findAllForLessonsOnDate(lessonIds, date).stream()
                .map(RecurringLessonParticipation::getChildId)
                .collect(Collectors.toUnmodifiableSet());
    }

    @Transactional(readOnly = true)
    public LessonManagement findLessonManagement(long childId) {
        LocalDate today = businessToday();
        List<RecurringLessonParticipation> participations = participationRepository
                .findAllForChild(childId);
        List<LessonParticipation> lessons = participations.stream()
                .map(participation -> toParticipation(participation, today))
                .toList();
        Set<Long> historicalLessonIds = participations.stream()
                .map(participation -> participation.getRecurringLesson().getId())
                .collect(Collectors.toUnmodifiableSet());
        List<LessonCandidate> candidates = lessonRepository.findAssignableForChild(childId)
                .stream()
                .map(lesson -> toCandidate(
                        lesson,
                        historicalLessonIds.contains(lesson.getId())
                ))
                .toList();
        return new LessonManagement(
                lessons.stream()
                        .filter(lesson -> lesson.lifecycle() == ParticipationLifecycle.ACTIVE)
                        .toList(),
                lessons.stream()
                        .filter(lesson -> lesson.lifecycle() == ParticipationLifecycle.PLANNED)
                        .toList(),
                lessons.stream()
                        .filter(lesson -> lesson.lifecycle() == ParticipationLifecycle.ENDED)
                        .toList(),
                candidates
        );
    }

    private LocalDate businessToday() {
        return LocalDate.now(clock.withZone(BUSINESS_ZONE));
    }

    private static LessonParticipation toParticipation(
            RecurringLessonParticipation participation,
            LocalDate today
    ) {
        RecurringLesson lesson = participation.getRecurringLesson();
        LocalDate effectiveEndDate = earlier(
                participation.getEndDate(),
                lesson.getEndDate()
        );
        LocalDate defaultEndDate = today.isAfter(participation.getStartDate())
                ? today
                : participation.getStartDate();
        if (lesson.getEndDate() != null && defaultEndDate.isAfter(lesson.getEndDate())) {
            defaultEndDate = lesson.getEndDate();
        }
        return new LessonParticipation(
                participation.getId(),
                lesson.getId(),
                sortedWeekdays(lesson),
                lesson.getStartTime(),
                participation.getStartDate(),
                participation.getEndDate(),
                effectiveEndDate,
                defaultEndDate,
                ParticipationLifecycle.resolve(
                        participation.getStartDate(),
                        effectiveEndDate,
                        today
                ),
                lesson.getEndDate() == null
        );
    }

    private static LessonCandidate toCandidate(
            RecurringLesson lesson,
            boolean rejoining
    ) {
        return new LessonCandidate(
                lesson.getId(),
                sortedWeekdays(lesson),
                lesson.getStartTime(),
                lesson.getStartDate(),
                rejoining
        );
    }

    private static List<DayOfWeek> sortedWeekdays(RecurringLesson lesson) {
        return lesson.getWeekdays().stream()
                .sorted(Comparator.comparingInt(DayOfWeek::getValue))
                .toList();
    }

    private static LocalDate earlier(LocalDate first, LocalDate second) {
        if (first == null) {
            return second;
        }
        if (second == null) {
            return first;
        }
        return first.isBefore(second) ? first : second;
    }

    public record LessonManagement(
            List<LessonParticipation> activeLessons,
            List<LessonParticipation> plannedLessons,
            List<LessonParticipation> endedLessons,
            List<LessonCandidate> candidates
    ) {

        public LessonManagement {
            activeLessons = List.copyOf(activeLessons);
            plannedLessons = List.copyOf(plannedLessons);
            endedLessons = List.copyOf(endedLessons);
            candidates = List.copyOf(candidates);
        }

        @Override
        public String toString() {
            return "LessonManagement{participations=[REDACTED], candidates=[REDACTED]}";
        }
    }

    public record LessonParticipation(
            long participationId,
            long lessonId,
            List<DayOfWeek> weekdays,
            LocalTime startTime,
            LocalDate startDate,
            LocalDate endDate,
            LocalDate effectiveEndDate,
            LocalDate defaultEndDate,
            ParticipationLifecycle lifecycle,
            boolean lessonActive
    ) {

        public LessonParticipation {
            weekdays = List.copyOf(weekdays);
        }

        @Override
        public String toString() {
            return "LessonParticipation{participationId=" + participationId
                    + ", lessonId=" + lessonId
                    + ", period=[REDACTED], lifecycle=" + lifecycle + '}';
        }
    }

    public record LessonCandidate(
            long lessonId,
            List<DayOfWeek> weekdays,
            LocalTime startTime,
            LocalDate startDate,
            boolean rejoining
    ) {

        public LessonCandidate {
            weekdays = List.copyOf(weekdays);
        }

        @Override
        public String toString() {
            return "LessonCandidate{lessonId=" + lessonId
                    + ", period=[REDACTED], rejoining=" + rejoining + '}';
        }
    }
}
