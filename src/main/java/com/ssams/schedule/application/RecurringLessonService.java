package com.ssams.schedule.application;

import com.ssams.child.application.ChildScheduleOption;
import com.ssams.child.application.ChildScheduleSelectionService;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonOccurrenceRepository;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.ssams.schedule.application.ScheduleValidationException.Reason.CHILD_NOT_ACTIVE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.DUPLICATE_LESSON_SLOT;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.ENDED_RULE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_LESSON_END_DATE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_LESSON_START_DATE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_RULE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.OCCURRENCE_CONFLICTS_WITH_LESSON_END;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_ALREADY_ENDED;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_CONFLICTS_WITH_LESSON_END;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_NOT_STARTED;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_NOT_PLANNED;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_OUTSIDE_RULE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_OVERLAP;

@Service
public class RecurringLessonService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");

    private final RecurringLessonRepository lessonRepository;
    private final RecurringLessonParticipationRepository participationRepository;
    private final RecurringLessonOccurrenceRepository occurrenceRepository;
    private final ChildScheduleSelectionService childSelectionService;
    private final Clock clock;

    public RecurringLessonService(
            RecurringLessonRepository lessonRepository,
            RecurringLessonParticipationRepository participationRepository,
            RecurringLessonOccurrenceRepository occurrenceRepository,
            ChildScheduleSelectionService childSelectionService,
            Clock clock
    ) {
        this.lessonRepository = lessonRepository;
        this.participationRepository = participationRepository;
        this.occurrenceRepository = occurrenceRepository;
        this.childSelectionService = childSelectionService;
        this.clock = clock;
    }

    @Transactional
    public long create(RecurringLessonCommand command) {
        RecurringLesson lesson = createLesson(command);
        if (lesson.getStartDate().isAfter(businessToday())) {
            throw new ScheduleValidationException(INVALID_LESSON_START_DATE);
        }
        lockConflictGuard();
        rejectSlotConflict(lesson);
        return lessonRepository.save(lesson).getId();
    }

    @Transactional(readOnly = true)
    public List<RecurringLessonSummary> findAllLessons() {
        return lessonRepository.findAllByOrderByStartDateDescIdDesc()
                .stream()
                .map(RecurringLessonService::toSummary)
                .toList();
    }

    @Transactional(readOnly = true)
    public RecurringLessonDetail findDetail(long lessonId) {
        RecurringLesson lesson = lessonRepository.findByIdWithWeekdays(lessonId)
                .orElseThrow(ScheduleNotFoundException::new);
        List<RecurringLessonParticipation> participations = participationRepository
                .findAllByRecurringLesson_IdOrderByStartDateAscIdAsc(lessonId);
        Map<Long, ChildScheduleOption> childrenById = childSelectionService.findChildrenById(
                participations.stream()
                        .map(RecurringLessonParticipation::getChildId)
                        .collect(java.util.stream.Collectors.toSet())
        );
        LocalDate today = businessToday();
        List<ParticipationPeriod> periods = participations.stream()
                .map(participation -> toPeriod(
                        participation,
                        lesson,
                        childrenById.get(participation.getChildId()),
                        today
                ))
                .toList();
        List<ParticipationCandidate> candidates = findCandidates(lesson, participations);
        LessonLifecycle lessonLifecycle = lifecycle(lesson);
        return new RecurringLessonDetail(
                lesson.getId(),
                sortedWeekdays(lesson.getWeekdays()),
                lesson.getStartTime(),
                lesson.getStartDate(),
                lesson.getEndDate(),
                lessonLifecycle,
                periods,
                candidates
        );
    }

    @Transactional
    public long enroll(long lessonId, Long childId, LocalDate startDate) {
        RecurringLesson lesson = lockMutableLesson(lessonId);
        ChildScheduleOption child = childSelectionService.findActiveChildForUpdate(childId);
        if (child == null) {
            throw new ScheduleValidationException(CHILD_NOT_ACTIVE);
        }
        requireDateInsideRule(lesson, startDate, null);
        List<RecurringLessonParticipation> existing = participationRepository
                .findAllByRecurringLesson_IdAndChildIdOrderByStartDateAscIdAsc(
                        lessonId,
                        child.id()
                );
        if (existing.stream().anyMatch(period -> period.overlaps(startDate, null))) {
            throw new ScheduleValidationException(PARTICIPATION_OVERLAP);
        }
        RecurringLessonParticipation participation = RecurringLessonParticipation.create(
                lesson,
                child.id(),
                startDate,
                null
        );
        return participationRepository.save(participation).getId();
    }

    @Transactional
    public void endParticipation(
            long lessonId,
            long participationId
    ) {
        endParticipation(lessonId, participationId, null);
    }

    @Transactional
    public void endParticipationForChild(
            long childId,
            long lessonId,
            long participationId
    ) {
        endParticipation(lessonId, participationId, childId);
    }

    private void endParticipation(
            long lessonId,
            long participationId,
            Long expectedChildId
    ) {
        RecurringLesson lesson = lockMutableLesson(lessonId);
        RecurringLessonParticipation participation = participationRepository
                .findByIdAndLessonIdForUpdate(participationId, lessonId)
                .orElseThrow(ScheduleNotFoundException::new);
        requireParticipationChild(participation, expectedChildId);
        if (participation.getEndDate() != null) {
            throw new ScheduleValidationException(PARTICIPATION_ALREADY_ENDED);
        }
        LocalDate today = businessToday();
        if (participation.getStartDate().isAfter(today)) {
            throw new ScheduleValidationException(PARTICIPATION_NOT_STARTED);
        }
        requireDateInsideRule(lesson, participation.getStartDate(), today);
        try {
            participation.endOn(today);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new ScheduleValidationException(PARTICIPATION_OUTSIDE_RULE);
        }
    }

    @Transactional
    public void cancelPlannedParticipation(long lessonId, long participationId) {
        RecurringLesson lesson = lockLesson(lessonId);
        RecurringLessonParticipation participation = participationRepository
                .findByIdAndLessonIdForUpdate(participationId, lessonId)
                .orElseThrow(ScheduleNotFoundException::new);
        LocalDate today = businessToday();
        if (!participation.getStartDate().isAfter(today)) {
            throw new ScheduleValidationException(PARTICIPATION_NOT_PLANNED);
        }
        requireMutableLesson(lesson);
        participationRepository.delete(participation);
    }

    private static void requireParticipationChild(
            RecurringLessonParticipation participation,
            Long expectedChildId
    ) {
        if (expectedChildId != null
                && !expectedChildId.equals(participation.getChildId())) {
            throw new ScheduleNotFoundException();
        }
    }

    @Transactional
    public void endLesson(long lessonId, LocalDate lastOperationDate) {
        if (lastOperationDate == null) {
            throw new ScheduleValidationException(INVALID_LESSON_END_DATE);
        }
        RecurringLesson lesson = lockLesson(lessonId);
        LocalDate today = businessToday();
        requireMutableLesson(lesson);
        requireLessonEndDate(lesson, lastOperationDate, today);

        List<RecurringLessonParticipation> participations = participationRepository
                .findAllByLessonIdForUpdate(lessonId);
        validateParticipationsFitLessonEnd(participations, lastOperationDate);
        rejectOccurrenceAfterLessonEnd(
                lessonId,
                lastOperationDate
        );
        lesson.closeOn(lastOperationDate);
    }

    private void rejectOccurrenceAfterLessonEnd(
            long lessonId,
            LocalDate lastOperationDate
    ) {
        occurrenceRepository
                .findFirstByRecurringLesson_IdAndLessonDateGreaterThanOrderByLessonDateAsc(
                        lessonId,
                        lastOperationDate
                )
                .ifPresent(occurrence -> {
                    throw new ScheduleValidationException(
                            OCCURRENCE_CONFLICTS_WITH_LESSON_END,
                            occurrence.getLessonDate()
                    );
                });
    }

    private void lockConflictGuard() {
        Integer guardId = lessonRepository.lockConflictGuard();
        if (!Integer.valueOf(1).equals(guardId)) {
            throw new IllegalStateException("recurring lesson conflict guard is missing");
        }
    }

    private void rejectSlotConflict(RecurringLesson lesson) {
        if (lessonRepository.countSlotConflicts(
                lesson.getStartTime(),
                lesson.getStartDate(),
                lesson.getWeekdays()
        ) > 0) {
            throw new ScheduleValidationException(DUPLICATE_LESSON_SLOT);
        }
    }

    private RecurringLesson lockLesson(long lessonId) {
        RecurringLesson lesson = lessonRepository.findByIdForUpdate(lessonId)
                .orElseThrow(ScheduleNotFoundException::new);
        lesson.getWeekdays().size();
        return lesson;
    }

    private RecurringLesson lockMutableLesson(long lessonId) {
        RecurringLesson lesson = lockLesson(lessonId);
        requireMutableLesson(lesson);
        return lesson;
    }

    private static void requireMutableLesson(RecurringLesson lesson) {
        if (lesson.getEndDate() != null) {
            throw new ScheduleValidationException(ENDED_RULE);
        }
    }

    private RecurringLesson createLesson(RecurringLessonCommand command) {
        if (command == null) {
            throw new ScheduleValidationException(INVALID_RULE);
        }
        try {
            return RecurringLesson.create(
                    command.startDate(),
                    command.startTime(),
                    command.weekdays()
            );
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new ScheduleValidationException(INVALID_RULE);
        }
    }

    private static void requireDateInsideRule(
            RecurringLesson lesson,
            LocalDate startDate,
            LocalDate endDate
    ) {
        if (startDate == null
                || startDate.isBefore(lesson.getStartDate())
                || (lesson.getEndDate() != null && startDate.isAfter(lesson.getEndDate()))
                || (endDate != null && endDate.isBefore(startDate))
                || (endDate != null
                && lesson.getEndDate() != null
                && endDate.isAfter(lesson.getEndDate()))) {
            throw new ScheduleValidationException(PARTICIPATION_OUTSIDE_RULE);
        }
    }

    private static void requireLessonEndDate(
            RecurringLesson lesson,
            LocalDate lastOperationDate,
            LocalDate today
    ) {
        if (lastOperationDate.isBefore(lesson.getStartDate())
                || lastOperationDate.isAfter(today)) {
            throw new ScheduleValidationException(INVALID_LESSON_END_DATE);
        }
    }

    private static void validateParticipationsFitLessonEnd(
            Collection<RecurringLessonParticipation> participations,
            LocalDate lastOperationDate
    ) {
        boolean conflict = participations.stream().anyMatch(period ->
                period.getStartDate().isAfter(lastOperationDate)
                        || (period.getEndDate() != null
                        && period.getEndDate().isAfter(lastOperationDate))
        );
        if (conflict) {
            throw new ScheduleValidationException(PARTICIPATION_CONFLICTS_WITH_LESSON_END);
        }
    }

    private List<ParticipationCandidate> findCandidates(
            RecurringLesson lesson,
            List<RecurringLessonParticipation> participations
    ) {
        if (lesson.getEndDate() != null) {
            return List.of();
        }
        Map<Long, List<RecurringLessonParticipation>> periodsByChild = new HashMap<>();
        participations.forEach(period -> periodsByChild
                .computeIfAbsent(period.getChildId(), ignored -> new ArrayList<>())
                .add(period));

        List<ParticipationCandidate> result = new ArrayList<>();
        for (ChildScheduleOption child : childSelectionService.findActiveChildren()) {
            List<RecurringLessonParticipation> childPeriods = periodsByChild.getOrDefault(
                    child.id(),
                    List.of()
            );
            if (childPeriods.stream().anyMatch(period -> period.getEndDate() == null)) {
                continue;
            }
            result.add(new ParticipationCandidate(
                    child.id(),
                    child.name(),
                    !childPeriods.isEmpty()
            ));
        }
        return List.copyOf(result);
    }

    private static RecurringLessonSummary toSummary(RecurringLesson lesson) {
        return new RecurringLessonSummary(
                lesson.getId(),
                sortedWeekdays(lesson.getWeekdays()),
                lesson.getStartTime(),
                lesson.getStartDate(),
                lifecycle(lesson)
        );
    }

    private static ParticipationPeriod toPeriod(
            RecurringLessonParticipation participation,
            RecurringLesson lesson,
            ChildScheduleOption child,
            LocalDate today
    ) {
        LocalDate effectiveEnd = earlier(participation.getEndDate(), lesson.getEndDate());
        ParticipationLifecycle lifecycle = ParticipationLifecycle.resolve(
                participation.getStartDate(),
                effectiveEnd,
                today
        );
        LocalDate defaultEndDate = today.isAfter(participation.getStartDate())
                ? today
                : participation.getStartDate();
        if (lesson.getEndDate() != null && defaultEndDate.isAfter(lesson.getEndDate())) {
            defaultEndDate = lesson.getEndDate();
        }
        return new ParticipationPeriod(
                participation.getId(),
                participation.getChildId(),
                child == null ? "-" : child.name(),
                participation.getStartDate(),
                participation.getEndDate(),
                lifecycle,
                defaultEndDate
        );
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

    private static LessonLifecycle lifecycle(RecurringLesson lesson) {
        return lesson.getEndDate() == null
                ? LessonLifecycle.ACTIVE
                : LessonLifecycle.ENDED;
    }

    private LocalDate businessToday() {
        return LocalDate.now(clock.withZone(BUSINESS_ZONE));
    }

    private static List<DayOfWeek> sortedWeekdays(Set<DayOfWeek> weekdays) {
        return weekdays.stream()
                .sorted(Comparator.comparingInt(DayOfWeek::getValue))
                .toList();
    }

    public enum LessonLifecycle {
        ACTIVE,
        ENDED
    }

    public record RecurringLessonSummary(
            long id,
            List<DayOfWeek> weekdays,
            LocalTime startTime,
            LocalDate startDate,
            LessonLifecycle lifecycle
    ) {
    }

    public record RecurringLessonDetail(
            long id,
            List<DayOfWeek> weekdays,
            LocalTime startTime,
            LocalDate startDate,
            LocalDate endDate,
            LessonLifecycle lifecycle,
            List<ParticipationPeriod> participations,
            List<ParticipationCandidate> candidates
    ) {
        @Override
        public String toString() {
            return "RecurringLessonDetail{id=" + id + ", participations=[REDACTED]}";
        }
    }

    public record ParticipationPeriod(
            long id,
            long childId,
            String childName,
            LocalDate startDate,
            LocalDate endDate,
            ParticipationLifecycle lifecycle,
            LocalDate defaultEndDate
    ) {
        @Override
        public String toString() {
            return "ParticipationPeriod{id=" + id + ", child=[REDACTED]}";
        }
    }

    public record ParticipationCandidate(
            long childId,
            String childName,
            boolean rejoining
    ) {
        @Override
        public String toString() {
            return "ParticipationCandidate{child=[REDACTED], rejoining=" + rejoining + '}';
        }
    }
}
