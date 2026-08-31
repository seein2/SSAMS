package com.ssams.schedule.application;

import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class ChildLessonQueryService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");

    private final RecurringLessonParticipationRepository participationRepository;
    private final Clock clock;

    public ChildLessonQueryService(
            RecurringLessonParticipationRepository participationRepository,
            Clock clock
    ) {
        this.participationRepository = participationRepository;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Map<Long, ChildLessonOverview> findCurrentAndPlanned(Collection<Long> childIds) {
        List<Long> requestedChildIds = normalizeIds(childIds);
        if (requestedChildIds.isEmpty()) {
            return Map.of();
        }

        LocalDate today = businessToday();
        Map<Long, List<RecurringLessonParticipation>> participationsByChild = groupByChild(
                participationRepository.findCurrentAndPlannedForChildren(
                        requestedChildIds,
                        today
                )
        );
        Map<Long, ChildLessonOverview> result = new LinkedHashMap<>();
        requestedChildIds.forEach(childId -> result.put(
                childId,
                toCurrentAndPlannedOverview(
                        participationsByChild.getOrDefault(childId, List.of()),
                        today
                )
        ));
        return Map.copyOf(result);
    }

    @Transactional(readOnly = true)
    public ChildLessonOverview findAll(long childId) {
        return toOverview(
                participationRepository.findAllForChildWithLesson(childId),
                businessToday()
        );
    }

    private LocalDate businessToday() {
        return LocalDate.now(clock.withZone(BUSINESS_ZONE));
    }

    private static List<Long> normalizeIds(Collection<Long> childIds) {
        Objects.requireNonNull(childIds, "childIds must not be null");
        LinkedHashSet<Long> uniqueIds = new LinkedHashSet<>();
        for (Long childId : childIds) {
            uniqueIds.add(Objects.requireNonNull(childId, "childId must not be null"));
        }
        return List.copyOf(uniqueIds);
    }

    private static Map<Long, List<RecurringLessonParticipation>> groupByChild(
            List<RecurringLessonParticipation> participations
    ) {
        Map<Long, List<RecurringLessonParticipation>> result = new LinkedHashMap<>();
        participations.forEach(participation -> result
                .computeIfAbsent(participation.getChildId(), ignored -> new ArrayList<>())
                .add(participation));
        return result;
    }

    private static ChildLessonOverview toCurrentAndPlannedOverview(
            List<RecurringLessonParticipation> participations,
            LocalDate today
    ) {
        ChildLessonOverview overview = toOverview(participations, today);
        return new ChildLessonOverview(
                overview.active(),
                nearestPlannedPerLineage(overview.planned(), participations),
                List.of()
        );
    }

    private static ChildLessonOverview toOverview(
            List<RecurringLessonParticipation> participations,
            LocalDate today
    ) {
        List<LessonParticipation> active = new ArrayList<>();
        List<LessonParticipation> planned = new ArrayList<>();
        List<LessonParticipation> ended = new ArrayList<>();

        Map<Long, RecurringLessonParticipation> uniqueParticipations = new LinkedHashMap<>();
        participations.forEach(participation -> uniqueParticipations.putIfAbsent(
                participation.getId(),
                participation
        ));
        for (RecurringLessonParticipation participation : uniqueParticipations.values()) {
            LessonParticipation result = toParticipation(participation, today);
            switch (result.state()) {
                case ACTIVE -> active.add(result);
                case PLANNED -> planned.add(result);
                case ENDED -> ended.add(result);
            }
        }
        return new ChildLessonOverview(active, planned, ended);
    }

    private static List<LessonParticipation> nearestPlannedPerLineage(
            List<LessonParticipation> planned,
            Collection<RecurringLessonParticipation> participations
    ) {
        if (planned.size() < 2) {
            return planned;
        }

        Map<Long, Long> predecessorBySuccessor = new LinkedHashMap<>();
        participations.forEach(participation -> {
            RecurringLesson lesson = participation.getRecurringLesson();
            if (lesson.getSuccessorId() != null) {
                predecessorBySuccessor.put(lesson.getSuccessorId(), lesson.getId());
            }
        });

        Comparator<LessonParticipation> nearestFirst = Comparator
                .comparing(LessonParticipation::startDate)
                .thenComparingLong(LessonParticipation::participationId);
        Map<Long, LessonParticipation> nearestByLineage = new LinkedHashMap<>();
        planned.forEach(participation -> nearestByLineage.merge(
                lineageRoot(participation.lessonId(), predecessorBySuccessor),
                participation,
                (first, second) -> nearestFirst.compare(first, second) <= 0 ? first : second
        ));
        return nearestByLineage.values().stream()
                .sorted(nearestFirst)
                .toList();
    }

    private static long lineageRoot(long lessonId, Map<Long, Long> predecessorBySuccessor) {
        long currentId = lessonId;
        LinkedHashSet<Long> visited = new LinkedHashSet<>();
        while (visited.add(currentId) && predecessorBySuccessor.containsKey(currentId)) {
            currentId = predecessorBySuccessor.get(currentId);
        }
        return currentId;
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
        ParticipationState state;
        if (participation.getStartDate().isAfter(today)) {
            state = ParticipationState.PLANNED;
        } else if (effectiveEndDate != null && effectiveEndDate.isBefore(today)) {
            state = ParticipationState.ENDED;
        } else {
            state = ParticipationState.ACTIVE;
        }
        List<DayOfWeek> weekdays = lesson.getWeekdays().stream()
                .sorted(Comparator.comparingInt(DayOfWeek::getValue))
                .toList();
        return new LessonParticipation(
                participation.getId(),
                lesson.getId(),
                weekdays,
                lesson.getStartTime(),
                participation.getStartDate(),
                effectiveEndDate,
                state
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

    public record ChildLessonOverview(
            List<LessonParticipation> active,
            List<LessonParticipation> planned,
            List<LessonParticipation> ended
    ) {

        public ChildLessonOverview {
            active = List.copyOf(active);
            planned = List.copyOf(planned);
            ended = List.copyOf(ended);
        }
    }

    public record LessonParticipation(
            long participationId,
            long lessonId,
            List<DayOfWeek> weekdays,
            LocalTime startTime,
            LocalDate startDate,
            LocalDate effectiveEndDate,
            ParticipationState state
    ) {

        public LessonParticipation {
            weekdays = List.copyOf(weekdays);
        }
    }

    public enum ParticipationState {
        ACTIVE,
        PLANNED,
        ENDED
    }
}
