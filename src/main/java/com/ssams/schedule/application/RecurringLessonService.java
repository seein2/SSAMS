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
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.ssams.schedule.application.ScheduleValidationException.Reason.CHILD_NOT_ACTIVE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.DUPLICATE_LESSON_SLOT;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.ENDED_RULE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_EFFECTIVE_DATE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_LESSON_END_DATE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_RULE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.OCCURRENCE_CONFLICTS_WITH_CHANGED_RULE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.OCCURRENCE_CONFLICTS_WITH_LESSON_END;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_ALREADY_ENDED;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_CONFLICTS_WITH_CHANGED_RULE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_CONFLICTS_WITH_LESSON_END;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_NOT_PLANNED;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_OUTSIDE_RULE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_OVERLAP;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.SUPERSEDED_RULE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.TODAY_LESSON_ALREADY_STARTED;

@Service
public class RecurringLessonService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");
    private static final long NO_EXCLUDED_LESSON_ID = 0L;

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
        lockConflictGuard();
        rejectSlotConflict(
                NO_EXCLUDED_LESSON_ID,
                lesson.getStartTime(),
                lesson.getStartDate(),
                lesson.getEndDate(),
                lesson.getWeekdays()
        );
        return lessonRepository.save(lesson).getId();
    }

    @Transactional(readOnly = true)
    public List<RecurringLessonSummary> findCurrentLessons() {
        LocalDate today = businessNow().toLocalDate();
        return lessonRepository.findAllBySuccessorIdIsNullOrderByStartDateDescIdDesc()
                .stream()
                .map(lesson -> toSummary(lesson, today))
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
        LocalDate today = businessNow().toLocalDate();
        List<ParticipationPeriod> periods = participations.stream()
                .map(participation -> toPeriod(
                        participation,
                        lesson,
                        childrenById.get(participation.getChildId()),
                        today
                ))
                .toList();
        List<ParticipationCandidate> candidates = findCandidates(lesson, participations, today);
        LessonLifecycle lessonLifecycle = lifecycle(lesson, today);
        return new RecurringLessonDetail(
                lesson.getId(),
                sortedWeekdays(lesson.getWeekdays()),
                lesson.getStartTime(),
                lesson.getStartDate(),
                lesson.getEndDate(),
                lessonLifecycle,
                periods,
                candidates,
                defaultEffectiveDate(lesson, today),
                lesson.getSuccessorId(),
                !lesson.hasSuccessor() && lessonLifecycle != LessonLifecycle.ENDED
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
            long participationId,
            LocalDate lastLessonDate
    ) {
        RecurringLesson lesson = lockMutableLesson(lessonId);
        RecurringLessonParticipation participation = participationRepository
                .findByIdAndRecurringLesson_Id(participationId, lessonId)
                .orElseThrow(ScheduleNotFoundException::new);
        if (participation.getEndDate() != null) {
            throw new ScheduleValidationException(PARTICIPATION_ALREADY_ENDED);
        }
        requireDateInsideRule(lesson, participation.getStartDate(), lastLessonDate);
        try {
            participation.endOn(lastLessonDate);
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
        LocalDate today = businessNow().toLocalDate();
        if (!participation.getStartDate().isAfter(today)) {
            throw new ScheduleValidationException(PARTICIPATION_NOT_PLANNED);
        }
        requireMutableLesson(lesson, today);
        participationRepository.delete(participation);
    }

    @Transactional
    public long changeRule(long lessonId, RecurringLessonChangeCommand command) {
        requireChangeCommand(command);
        lockConflictGuard();
        RecurringLesson current = lockLesson(lessonId);
        ZonedDateTime now = businessNow();
        LocalDate today = now.toLocalDate();
        requireMutableLesson(current, today);
        requireEffectiveDate(current, command, today);
        boolean patternUnchanged = samePattern(current, command);
        if (patternUnchanged
                && command.endDate() != null
                && command.endDate().isBefore(today)) {
            throw new ScheduleValidationException(INVALID_EFFECTIVE_DATE);
        }
        rejectSlotConflict(
                current.getId(),
                command.startTime(),
                patternUnchanged ? current.getStartDate() : command.effectiveDate(),
                command.endDate(),
                command.weekdays()
        );

        List<RecurringLessonParticipation> participations = participationRepository
                .findAllByLessonIdForUpdate(lessonId);
        if (patternUnchanged) {
            validateParticipationsFitRule(
                    participations,
                    current.getStartDate(),
                    command.endDate()
            );
            if (shortensPeriod(current, command.endDate())) {
                rejectOccurrenceAfterLessonEnd(
                        lessonId,
                        command.endDate(),
                        OCCURRENCE_CONFLICTS_WITH_CHANGED_RULE
                );
            }
            changeRule(
                    current,
                    current.getStartDate(),
                    command.endDate(),
                    command.startTime(),
                    command.weekdays()
            );
            return current.getId();
        }

        LocalDate effectiveDate = command.effectiveDate();
        rejectOccurrenceConflict(lessonId, effectiveDate);
        rejectStartedOccurrenceToday(current, command, effectiveDate, now);
        validateMigratedParticipations(participations, effectiveDate, command.endDate());

        if (!hasOccurrenceBefore(current, effectiveDate)
                && participations.stream().noneMatch(period -> period.getEndDate() != null
                && period.getEndDate().isBefore(effectiveDate))) {
            changeRule(
                    current,
                    effectiveDate,
                    command.endDate(),
                    command.startTime(),
                    command.weekdays()
            );
            participations.stream()
                    .filter(period -> period.getStartDate().isBefore(effectiveDate))
                    .forEach(period -> period.moveStartTo(effectiveDate));
            return current.getId();
        }

        current.closeOn(effectiveDate.minusDays(1));
        RecurringLesson replacement = lessonRepository.save(RecurringLesson.create(
                effectiveDate,
                command.endDate(),
                command.startTime(),
                command.weekdays()
        ));
        current.markSucceededBy(replacement.getId());
        List<RecurringLessonParticipation> continuations = new ArrayList<>();
        for (RecurringLessonParticipation participation : participations) {
            if (participation.getEndDate() != null
                    && participation.getEndDate().isBefore(effectiveDate)) {
                continue;
            }
            if (!participation.getStartDate().isBefore(effectiveDate)) {
                participation.moveTo(replacement);
                continue;
            }
            LocalDate originalEndDate = participation.getEndDate();
            participation.endOn(effectiveDate.minusDays(1));
            continuations.add(RecurringLessonParticipation.create(
                    replacement,
                    participation.getChildId(),
                    effectiveDate,
                    originalEndDate
            ));
        }
        participationRepository.saveAll(continuations);
        return replacement.getId();
    }

    @Transactional
    public void endLesson(long lessonId, LocalDate lastOperationDate) {
        if (lastOperationDate == null) {
            throw new ScheduleValidationException(INVALID_LESSON_END_DATE);
        }
        lockConflictGuard();
        RecurringLesson lesson = lockLesson(lessonId);
        LocalDate today = businessNow().toLocalDate();
        requireMutableLesson(lesson, today);
        requireLessonEndDate(lesson, lastOperationDate, today);
        rejectSlotConflict(
                lesson.getId(),
                lesson.getStartTime(),
                lesson.getStartDate(),
                lastOperationDate,
                lesson.getWeekdays()
        );

        List<RecurringLessonParticipation> participations = participationRepository
                .findAllByLessonIdForUpdate(lessonId);
        validateParticipationsFitLessonEnd(participations, lastOperationDate);
        rejectOccurrenceAfterLessonEnd(
                lessonId,
                lastOperationDate,
                OCCURRENCE_CONFLICTS_WITH_LESSON_END
        );
        lesson.closeOn(lastOperationDate);
    }

    private void rejectOccurrenceConflict(long lessonId, LocalDate effectiveDate) {
        occurrenceRepository
                .findFirstByRecurringLesson_IdAndLessonDateGreaterThanEqualOrderByLessonDateAsc(
                        lessonId,
                        effectiveDate
                )
                .ifPresent(occurrence -> {
                    throw new ScheduleValidationException(
                            OCCURRENCE_CONFLICTS_WITH_CHANGED_RULE,
                            occurrence.getLessonDate()
                    );
                });
    }

    private void rejectOccurrenceAfterLessonEnd(
            long lessonId,
            LocalDate lastOperationDate,
            ScheduleValidationException.Reason reason
    ) {
        occurrenceRepository
                .findFirstByRecurringLesson_IdAndLessonDateGreaterThanOrderByLessonDateAsc(
                        lessonId,
                        lastOperationDate
                )
                .ifPresent(occurrence -> {
                    throw new ScheduleValidationException(
                            reason,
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

    private void rejectSlotConflict(
            long excludedLessonId,
            LocalTime startTime,
            LocalDate startDate,
            LocalDate endDate,
            Set<DayOfWeek> weekdays
    ) {
        if (lessonRepository.countSlotConflicts(
                excludedLessonId,
                startTime,
                startDate,
                endDate,
                weekdays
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
        requireMutableLesson(lesson, businessNow().toLocalDate());
        return lesson;
    }

    private static void requireMutableLesson(RecurringLesson lesson, LocalDate today) {
        if (lesson.hasSuccessor()) {
            throw new ScheduleValidationException(SUPERSEDED_RULE);
        }
        if (lesson.getEndDate() != null
                && lesson.getEndDate().isBefore(today)) {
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
                    command.endDate(),
                    command.startTime(),
                    command.weekdays()
            );
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new ScheduleValidationException(INVALID_RULE);
        }
    }

    private static void requireChangeCommand(RecurringLessonChangeCommand command) {
        if (command == null
                || command.weekdays() == null
                || command.weekdays().isEmpty()
                || command.weekdays().stream().anyMatch(Objects::isNull)
                || command.startTime() == null
                || command.effectiveDate() == null
                || command.startTime().getSecond() != 0
                || command.startTime().getNano() != 0) {
            throw new ScheduleValidationException(INVALID_RULE);
        }
    }

    private static void requireEffectiveDate(
            RecurringLesson current,
            RecurringLessonChangeCommand command,
            LocalDate today
    ) {
        LocalDate effectiveDate = command.effectiveDate();
        if (effectiveDate.isBefore(today)
                || effectiveDate.isBefore(current.getStartDate())
                || (current.getEndDate() != null
                && effectiveDate.isAfter(current.getEndDate()))
                || (command.endDate() != null
                && command.endDate().isBefore(effectiveDate))) {
            throw new ScheduleValidationException(INVALID_EFFECTIVE_DATE);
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
        if (lastOperationDate.isBefore(today)
                || lastOperationDate.isBefore(lesson.getStartDate())) {
            throw new ScheduleValidationException(INVALID_LESSON_END_DATE);
        }
    }

    private static void validateParticipationsFitRule(
            Collection<RecurringLessonParticipation> participations,
            LocalDate startDate,
            LocalDate endDate
    ) {
        boolean conflict = participations.stream().anyMatch(period ->
                period.getStartDate().isBefore(startDate)
                        || (endDate != null && period.getStartDate().isAfter(endDate))
                        || (endDate != null
                        && period.getEndDate() != null
                        && period.getEndDate().isAfter(endDate))
        );
        if (conflict) {
            throw new ScheduleValidationException(PARTICIPATION_CONFLICTS_WITH_CHANGED_RULE);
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

    private static void validateMigratedParticipations(
            Collection<RecurringLessonParticipation> participations,
            LocalDate effectiveDate,
            LocalDate newEndDate
    ) {
        if (newEndDate == null) {
            return;
        }
        boolean conflict = participations.stream()
                .filter(period -> period.getEndDate() == null
                        || !period.getEndDate().isBefore(effectiveDate))
                .anyMatch(period -> period.getStartDate().isAfter(newEndDate)
                        || (period.getEndDate() != null
                        && period.getEndDate().isAfter(newEndDate)));
        if (conflict) {
            throw new ScheduleValidationException(PARTICIPATION_CONFLICTS_WITH_CHANGED_RULE);
        }
    }

    private void rejectStartedOccurrenceToday(
            RecurringLesson current,
            RecurringLessonChangeCommand command,
            LocalDate effectiveDate,
            ZonedDateTime now
    ) {
        if (!effectiveDate.equals(now.toLocalDate())) {
            return;
        }
        DayOfWeek today = effectiveDate.getDayOfWeek();
        boolean oldStarted = current.getWeekdays().contains(today)
                && !now.toLocalTime().isBefore(current.getStartTime());
        boolean newStarted = command.weekdays().contains(today)
                && !now.toLocalTime().isBefore(command.startTime());
        if (oldStarted || newStarted) {
            throw new ScheduleValidationException(TODAY_LESSON_ALREADY_STARTED);
        }
    }

    private static boolean hasOccurrenceBefore(
            RecurringLesson lesson,
            LocalDate effectiveDate
    ) {
        LocalDate lastCandidate = effectiveDate.minusDays(1);
        if (lastCandidate.isBefore(lesson.getStartDate())) {
            return false;
        }
        for (DayOfWeek weekday : lesson.getWeekdays()) {
            LocalDate first = lesson.getStartDate().with(TemporalAdjusters.nextOrSame(weekday));
            if (!first.isAfter(lastCandidate)
                    && (lesson.getEndDate() == null || !first.isAfter(lesson.getEndDate()))) {
                return true;
            }
        }
        return false;
    }

    private static boolean samePattern(
            RecurringLesson lesson,
            RecurringLessonChangeCommand command
    ) {
        return lesson.getStartTime().equals(command.startTime())
                && lesson.getWeekdays().equals(command.weekdays());
    }

    private static boolean shortensPeriod(
            RecurringLesson lesson,
            LocalDate newEndDate
    ) {
        if (newEndDate == null) {
            return false;
        }
        return lesson.getEndDate() == null || newEndDate.isBefore(lesson.getEndDate());
    }

    private static void changeRule(
            RecurringLesson lesson,
            LocalDate startDate,
            LocalDate endDate,
            LocalTime startTime,
            Set<DayOfWeek> weekdays
    ) {
        try {
            lesson.changeRule(startDate, endDate, startTime, weekdays);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new ScheduleValidationException(INVALID_RULE);
        }
    }

    private List<ParticipationCandidate> findCandidates(
            RecurringLesson lesson,
            List<RecurringLessonParticipation> participations,
            LocalDate today
    ) {
        if (lesson.hasSuccessor()) {
            return List.of();
        }
        if (lesson.getEndDate() != null && today.isAfter(lesson.getEndDate())) {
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
            LocalDate latestParticipationEnd = childPeriods.stream()
                    .map(RecurringLessonParticipation::getEndDate)
                    .filter(Objects::nonNull)
                    .max(Comparator.naturalOrder())
                    .orElse(null);
            if (lesson.getEndDate() != null
                    && latestParticipationEnd != null
                    && !latestParticipationEnd.isBefore(lesson.getEndDate())) {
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

    private static RecurringLessonSummary toSummary(
            RecurringLesson lesson,
            LocalDate today
    ) {
        return new RecurringLessonSummary(
                lesson.getId(),
                sortedWeekdays(lesson.getWeekdays()),
                lesson.getStartTime(),
                lesson.getStartDate(),
                lesson.getEndDate(),
                lifecycle(lesson, today)
        );
    }

    private static ParticipationPeriod toPeriod(
            RecurringLessonParticipation participation,
            RecurringLesson lesson,
            ChildScheduleOption child,
            LocalDate today
    ) {
        LocalDate effectiveEnd = earlier(participation.getEndDate(), lesson.getEndDate());
        ParticipationLifecycle lifecycle;
        if (participation.getStartDate().isAfter(today)) {
            lifecycle = ParticipationLifecycle.PLANNED;
        } else if (effectiveEnd != null && effectiveEnd.isBefore(today)) {
            lifecycle = ParticipationLifecycle.ENDED;
        } else {
            lifecycle = ParticipationLifecycle.ACTIVE;
        }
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
                effectiveEnd,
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

    private static LessonLifecycle lifecycle(RecurringLesson lesson, LocalDate today) {
        if (lesson.hasSuccessor()) {
            return LessonLifecycle.SUPERSEDED;
        }
        if (today.isBefore(lesson.getStartDate())) {
            return LessonLifecycle.UPCOMING;
        }
        if (lesson.getEndDate() != null && today.isAfter(lesson.getEndDate())) {
            return LessonLifecycle.ENDED;
        }
        return LessonLifecycle.ACTIVE;
    }

    private static LocalDate defaultEffectiveDate(RecurringLesson lesson, LocalDate today) {
        if (today.isBefore(lesson.getStartDate())) {
            return lesson.getStartDate();
        }
        return today;
    }

    private ZonedDateTime businessNow() {
        return ZonedDateTime.ofInstant(clock.instant(), BUSINESS_ZONE);
    }

    private static List<DayOfWeek> sortedWeekdays(Set<DayOfWeek> weekdays) {
        return weekdays.stream()
                .sorted(Comparator.comparingInt(DayOfWeek::getValue))
                .toList();
    }

    public enum LessonLifecycle {
        UPCOMING,
        ACTIVE,
        ENDED,
        SUPERSEDED
    }

    public enum ParticipationLifecycle {
        PLANNED,
        ACTIVE,
        ENDED
    }

    public record RecurringLessonSummary(
            long id,
            List<DayOfWeek> weekdays,
            LocalTime startTime,
            LocalDate startDate,
            LocalDate endDate,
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
            List<ParticipationCandidate> candidates,
            LocalDate defaultEffectiveDate,
            Long successorId,
            boolean managementAllowed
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
            LocalDate effectiveEndDate,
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
