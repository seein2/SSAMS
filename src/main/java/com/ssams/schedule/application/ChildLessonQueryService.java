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
import java.util.Comparator;
import java.util.List;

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
    public List<LessonParticipation> findActiveLessons(long childId) {
        return participationRepository.findActiveForChild(childId, businessToday())
                .stream()
                .map(ChildLessonQueryService::toParticipation)
                .toList();
    }

    private LocalDate businessToday() {
        return LocalDate.now(clock.withZone(BUSINESS_ZONE));
    }

    private static LessonParticipation toParticipation(
            RecurringLessonParticipation participation
    ) {
        RecurringLesson lesson = participation.getRecurringLesson();
        LocalDate effectiveEndDate = earlier(
                participation.getEndDate(),
                lesson.getEndDate()
        );
        List<DayOfWeek> weekdays = lesson.getWeekdays().stream()
                .sorted(Comparator.comparingInt(DayOfWeek::getValue))
                .toList();
        return new LessonParticipation(
                lesson.getId(),
                weekdays,
                lesson.getStartTime(),
                participation.getStartDate(),
                effectiveEndDate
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

    public record LessonParticipation(
            long lessonId,
            List<DayOfWeek> weekdays,
            LocalTime startTime,
            LocalDate startDate,
            LocalDate effectiveEndDate
    ) {

        public LessonParticipation {
            weekdays = List.copyOf(weekdays);
        }
    }
}
