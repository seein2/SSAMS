package com.ssams.schedule.application;

import com.ssams.child.application.ChildScheduleOption;
import com.ssams.child.application.ChildScheduleSelectionService;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonAttendance;
import com.ssams.schedule.domain.RecurringLessonOccurrence;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonAttendanceRepository;
import com.ssams.schedule.repository.RecurringLessonOccurrenceRepository;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.ssams.schedule.application.ScheduleValidationException.Reason.ATTENDANCE_FUTURE_DATE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.ATTENDANCE_NOT_AVAILABLE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.ATTENDANCE_ROSTER_MISMATCH;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.ATTENDANCE_STALE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_ATTENDANCE;

@Service
public class RecurringLessonAttendanceService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");

    private final RecurringLessonRepository lessonRepository;
    private final RecurringLessonParticipationRepository participationRepository;
    private final RecurringLessonOccurrenceRepository occurrenceRepository;
    private final RecurringLessonAttendanceRepository attendanceRepository;
    private final RecurringLessonOccurrenceService occurrenceService;
    private final FacilityClosureService closureService;
    private final ChildScheduleSelectionService childSelectionService;
    private final Clock clock;

    public RecurringLessonAttendanceService(
            RecurringLessonRepository lessonRepository,
            RecurringLessonParticipationRepository participationRepository,
            RecurringLessonOccurrenceRepository occurrenceRepository,
            RecurringLessonAttendanceRepository attendanceRepository,
            RecurringLessonOccurrenceService occurrenceService,
            FacilityClosureService closureService,
            ChildScheduleSelectionService childSelectionService,
            Clock clock
    ) {
        this.lessonRepository = lessonRepository;
        this.participationRepository = participationRepository;
        this.occurrenceRepository = occurrenceRepository;
        this.attendanceRepository = attendanceRepository;
        this.occurrenceService = occurrenceService;
        this.closureService = closureService;
        this.childSelectionService = childSelectionService;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public AttendanceDay findToday() {
        return findDay(businessToday());
    }

    @Transactional(readOnly = true)
    public AttendanceDay findDay(LocalDate date) {
        requireDate(date);
        List<RecurringLessonOccurrenceService.LessonOccurrence> effectiveOccurrences =
                occurrenceService.findAll(date, date);
        if (effectiveOccurrences.isEmpty()) {
            return new AttendanceDay(date, List.of());
        }
        List<Long> lessonIds = effectiveOccurrences.stream()
                .map(RecurringLessonOccurrenceService.LessonOccurrence::lessonId)
                .toList();
        List<RecurringLessonParticipation> participations = participationRepository
                .findAllForLessonsOnDate(lessonIds, date);
        Set<Long> childIds = participations.stream()
                .map(RecurringLessonParticipation::getChildId)
                .collect(Collectors.toSet());
        if (!childSelectionService.findChildrenById(childIds).keySet().equals(childIds)) {
            throw new IllegalStateException("attendance roster contains a missing child");
        }
        Map<Long, List<RecurringLessonParticipation>> participationsByLesson = participations
                .stream().collect(Collectors.groupingBy(period -> period.getRecurringLesson().getId()));
        Map<Long, RecurringLessonOccurrence> storedByLesson = occurrenceRepository
                .findAllForLessonsInRange(lessonIds, date, date).stream()
                .collect(Collectors.toMap(
                        occurrence -> occurrence.getRecurringLesson().getId(),
                        Function.identity()
                ));
        List<Long> occurrenceIds = storedByLesson.values().stream()
                .map(RecurringLessonOccurrence::getId)
                .toList();
        Map<Long, List<RecurringLessonAttendance>> attendanceByOccurrence = occurrenceIds.isEmpty()
                ? Map.of()
                : attendanceRepository.findAllByOccurrence_IdInOrderByChildIdAscIdAsc(occurrenceIds)
                        .stream().collect(Collectors.groupingBy(attendance -> attendance.getOccurrence().getId()));

        List<LessonSummary> lessons = effectiveOccurrences.stream()
                .map(effective -> {
                    RecurringLessonOccurrence stored = storedByLesson.get(effective.lessonId());
                    return toSummary(
                            effective,
                            participationsByLesson.getOrDefault(effective.lessonId(), List.of()),
                            stored,
                            stored == null ? List.of()
                                    : attendanceByOccurrence.getOrDefault(stored.getId(), List.of())
                    );
                })
                .toList();
        return new AttendanceDay(date, lessons);
    }

    @Transactional(readOnly = true)
    public AttendanceRegister findRegister(long lessonId, LocalDate lessonDate) {
        requireIdentityAndDate(lessonId, lessonDate);
        if (!lessonRepository.existsById(lessonId)) {
            throw new ScheduleNotFoundException();
        }
        RecurringLessonOccurrenceService.LessonOccurrence effectiveOccurrence = occurrenceService
                .findAll(lessonDate, lessonDate)
                .stream()
                .filter(occurrence -> occurrence.lessonId() == lessonId)
                .findFirst()
                .orElseThrow(() -> new ScheduleValidationException(ATTENDANCE_NOT_AVAILABLE));
        return findRegister(lessonId, lessonDate, effectiveOccurrence.startTime());
    }

    @Transactional
    public void save(
            long lessonId,
            LocalDate lessonDate,
            Long expectedRevision,
            RecurringLessonAttendanceCommand command
    ) {
        requireIdentityAndDate(lessonId, lessonDate);
        if (lessonDate.isAfter(businessToday())) {
            throw new ScheduleValidationException(ATTENDANCE_FUTURE_DATE);
        }
        if (expectedRevision == null || expectedRevision < 0) {
            throw new ScheduleValidationException(INVALID_ATTENDANCE);
        }
        List<RecurringLessonAttendanceCommand.Entry> entries = requireEntries(command);

        RecurringLesson lesson = lessonRepository.findByIdForUpdate(lessonId)
                .orElseThrow(ScheduleNotFoundException::new);
        lesson.getWeekdays().size();
        if (!lesson.occursOn(lessonDate)) {
            throw new ScheduleValidationException(ATTENDANCE_NOT_AVAILABLE);
        }

        RecurringLessonOccurrence occurrence = occurrenceRepository
                .findByLessonAndDateForUpdate(lessonId, lessonDate)
                .orElse(null);
        if (!closureService.findActiveOnForUpdate(lessonDate).isEmpty()
                || occurrence != null
                && occurrence.getStatus() == RecurringLessonOccurrence.Status.CANCELLED) {
            throw new ScheduleValidationException(ATTENDANCE_NOT_AVAILABLE);
        }

        long currentRevision = occurrence == null ? 0 : occurrence.getAttendanceRevision();
        if (currentRevision != expectedRevision.longValue()) {
            throw new ScheduleValidationException(ATTENDANCE_STALE);
        }

        List<RecurringLessonParticipation> participations = participationRepository
                .findAllIncludedOnDate(lessonId, lessonDate);
        Set<Long> rosterIds = requireUniqueRosterIds(participations);
        requireExactRoster(entries, rosterIds);

        boolean storesAttendance = entries.stream()
                .anyMatch(entry -> entry.state() != AttendanceState.UNRECORDED);
        if (occurrence == null && !storesAttendance) {
            return;
        }
        if (occurrence == null) {
            occurrence = occurrenceRepository.saveAndFlush(
                    RecurringLessonOccurrence.create(lesson, lessonDate)
            );
        }

        List<RecurringLessonAttendance> stored = attendanceRepository
                .findAllByOccurrenceIdForUpdate(occurrence.getId());
        Map<Long, RecurringLessonAttendance> storedByChild = requireStoredAttendance(
                stored,
                rosterIds
        );
        boolean changed = apply(entries, occurrence, storedByChild);
        if (!changed) {
            removeSparseNormalOccurrence(occurrence, storesAttendance);
            return;
        }

        occurrence.advanceAttendanceRevision();
        occurrenceRepository.save(occurrence);
        if (!storesAttendance) {
            attendanceRepository.flush();
            removeSparseNormalOccurrence(occurrence, false);
        }
    }

    @Transactional(readOnly = true)
    public Map<LessonDateKey, AttendanceState> findForChild(
            long childId,
            LocalDate fromDate,
            LocalDate toDate
    ) {
        if (childId <= 0) {
            throw new ScheduleValidationException(INVALID_ATTENDANCE);
        }
        RecurringLessonOccurrenceService.requireRange(fromDate, toDate);
        Map<LessonDateKey, AttendanceState> result = new LinkedHashMap<>();
        for (RecurringLessonAttendance attendance : attendanceRepository
                .findAllForChildInDateRange(childId, fromDate, toDate)) {
            RecurringLessonOccurrence occurrence = attendance.getOccurrence();
            LessonDateKey key = new LessonDateKey(
                    occurrence.getRecurringLesson().getId(),
                    occurrence.getLessonDate()
            );
            AttendanceState previous = result.put(key, toState(attendance.getStatus()));
            if (previous != null) {
                throw new IllegalStateException("duplicate attendance for lesson date and child");
            }
        }
        return Map.copyOf(result);
    }

    private AttendanceRegister findRegister(
            long lessonId,
            LocalDate lessonDate,
            LocalTime effectiveStartTime
    ) {
        List<RecurringLessonParticipation> participations = participationRepository
                .findAllIncludedOnDate(lessonId, lessonDate);
        Set<Long> rosterIds = requireUniqueRosterIds(participations);
        Map<Long, ChildScheduleOption> children = childSelectionService.findChildrenById(rosterIds);
        if (!children.keySet().equals(rosterIds)) {
            throw new IllegalStateException("attendance roster contains a missing child");
        }

        RecurringLessonOccurrence occurrence = occurrenceRepository
                .findByRecurringLesson_IdAndLessonDate(lessonId, lessonDate)
                .orElse(null);
        Map<Long, RecurringLessonAttendance> storedByChild = occurrence == null
                ? Map.of()
                : requireStoredAttendance(
                        attendanceRepository
                                .findAllByOccurrence_IdOrderByChildIdAscIdAsc(occurrence.getId()),
                        rosterIds
                );

        List<StudentAttendance> students = rosterIds.stream()
                .map(childId -> {
                    ChildScheduleOption child = children.get(childId);
                    RecurringLessonAttendance attendance = storedByChild.get(childId);
                    return new StudentAttendance(
                            childId,
                            child.name(),
                            attendance == null
                                    ? AttendanceState.UNRECORDED
                                    : toState(attendance.getStatus())
                    );
                })
                .sorted(StudentAttendance.ORDER)
                .toList();
        return new AttendanceRegister(
                lessonId,
                lessonDate,
                effectiveStartTime,
                occurrence == null ? 0 : occurrence.getAttendanceRevision(),
                students
        );
    }

    private static List<RecurringLessonAttendanceCommand.Entry> requireEntries(
            RecurringLessonAttendanceCommand command
    ) {
        if (command == null || command.entries() == null) {
            throw new ScheduleValidationException(INVALID_ATTENDANCE);
        }
        List<RecurringLessonAttendanceCommand.Entry> entries = command.entries();
        Set<Long> childIds = new HashSet<>();
        for (RecurringLessonAttendanceCommand.Entry entry : entries) {
            if (entry == null
                    || entry.childId() <= 0
                    || entry.state() == null
                    || !childIds.add(entry.childId())) {
                throw new ScheduleValidationException(INVALID_ATTENDANCE);
            }
        }
        return entries;
    }

    private static Set<Long> requireUniqueRosterIds(
            Collection<RecurringLessonParticipation> participations
    ) {
        Set<Long> result = new HashSet<>();
        for (RecurringLessonParticipation participation : participations) {
            if (!result.add(participation.getChildId())) {
                throw new IllegalStateException("overlapping participation periods detected");
            }
        }
        return Set.copyOf(result);
    }

    private static void requireExactRoster(
            List<RecurringLessonAttendanceCommand.Entry> entries,
            Set<Long> rosterIds
    ) {
        Set<Long> requestedIds = new HashSet<>();
        entries.forEach(entry -> requestedIds.add(entry.childId()));
        if (!requestedIds.equals(rosterIds)) {
            throw new ScheduleValidationException(ATTENDANCE_ROSTER_MISMATCH);
        }
    }

    private static Map<Long, RecurringLessonAttendance> requireStoredAttendance(
            List<RecurringLessonAttendance> stored,
            Set<Long> rosterIds
    ) {
        Map<Long, RecurringLessonAttendance> result = new HashMap<>();
        for (RecurringLessonAttendance attendance : stored) {
            if (!rosterIds.contains(attendance.getChildId())
                    || result.put(attendance.getChildId(), attendance) != null) {
                throw new IllegalStateException("stored attendance does not match the roster");
            }
        }
        return result;
    }

    private boolean apply(
            List<RecurringLessonAttendanceCommand.Entry> entries,
            RecurringLessonOccurrence occurrence,
            Map<Long, RecurringLessonAttendance> storedByChild
    ) {
        boolean changed = false;
        for (RecurringLessonAttendanceCommand.Entry entry : entries) {
            RecurringLessonAttendance stored = storedByChild.get(entry.childId());
            if (entry.state() == AttendanceState.UNRECORDED) {
                if (stored != null) {
                    attendanceRepository.delete(stored);
                    changed = true;
                }
                continue;
            }
            RecurringLessonAttendance.Status desiredStatus = toStoredStatus(entry.state());
            if (stored == null) {
                attendanceRepository.save(RecurringLessonAttendance.create(
                        occurrence,
                        entry.childId(),
                        desiredStatus
                ));
                changed = true;
            } else if (stored.getStatus() != desiredStatus) {
                stored.changeStatus(desiredStatus);
                changed = true;
            }
        }
        return changed;
    }

    private void removeSparseNormalOccurrence(
            RecurringLessonOccurrence occurrence,
            boolean storesAttendance
    ) {
        if (!storesAttendance
                && occurrence.getStatus() == RecurringLessonOccurrence.Status.NORMAL
                && occurrence.getAttendanceRevision() == 0) {
            occurrenceRepository.delete(occurrence);
        }
    }

    private static RecurringLessonAttendance.Status toStoredStatus(AttendanceState state) {
        return switch (state) {
            case PRESENT -> RecurringLessonAttendance.Status.PRESENT;
            case ABSENT -> RecurringLessonAttendance.Status.ABSENT;
            case UNRECORDED -> throw new IllegalArgumentException(
                    "UNRECORDED does not have a stored status"
            );
        };
    }

    private static AttendanceState toState(RecurringLessonAttendance.Status status) {
        return switch (status) {
            case PRESENT -> AttendanceState.PRESENT;
            case ABSENT -> AttendanceState.ABSENT;
        };
    }

    private static LessonSummary toSummary(
            RecurringLessonOccurrenceService.LessonOccurrence effective,
            List<RecurringLessonParticipation> participations,
            RecurringLessonOccurrence occurrence,
            List<RecurringLessonAttendance> stored
    ) {
        Set<Long> rosterIds = requireUniqueRosterIds(participations);
        Map<Long, RecurringLessonAttendance> storedByChild = requireStoredAttendance(stored, rosterIds);
        long present = storedByChild.values().stream()
                .filter(attendance -> attendance.getStatus() == RecurringLessonAttendance.Status.PRESENT)
                .count();
        long absent = storedByChild.values().stream()
                .filter(attendance -> attendance.getStatus() == RecurringLessonAttendance.Status.ABSENT)
                .count();
        return new LessonSummary(
                effective.lessonId(),
                effective.lessonDate(),
                effective.startTime(),
                occurrence == null ? 0 : occurrence.getAttendanceRevision(),
                rosterIds.size(),
                Math.toIntExact(present),
                Math.toIntExact(absent),
                rosterIds.size() - Math.toIntExact(present + absent)
        );
    }

    private LocalDate businessToday() {
        return LocalDate.now(clock.withZone(BUSINESS_ZONE));
    }

    private static void requireIdentityAndDate(long lessonId, LocalDate lessonDate) {
        if (lessonId <= 0) {
            throw new ScheduleValidationException(INVALID_ATTENDANCE);
        }
        requireDate(lessonDate);
    }

    private static void requireDate(LocalDate date) {
        if (date == null || date.getYear() < 1000 || date.getYear() > 9999) {
            throw new ScheduleValidationException(INVALID_ATTENDANCE);
        }
    }

    public record AttendanceDay(LocalDate date, List<LessonSummary> lessons) {

        public AttendanceDay {
            lessons = List.copyOf(lessons);
        }
    }

    public record LessonSummary(
            long lessonId,
            LocalDate lessonDate,
            LocalTime effectiveStartTime,
            long attendanceRevision,
            int totalCount,
            int presentCount,
            int absentCount,
            int unrecordedCount
    ) {
    }

    public record AttendanceRegister(
            long lessonId,
            LocalDate lessonDate,
            LocalTime effectiveStartTime,
            long attendanceRevision,
            List<StudentAttendance> students
    ) {

        public AttendanceRegister {
            students = List.copyOf(students);
        }

        @Override
        public String toString() {
            return "AttendanceRegister{lessonId=" + lessonId + ", lessonDate=" + lessonDate
                    + ", students=[REDACTED]}";
        }
    }

    public record StudentAttendance(long childId, String childName, AttendanceState state) {

        private static final Comparator<StudentAttendance> ORDER = Comparator
                .comparing(StudentAttendance::childName)
                .thenComparingLong(StudentAttendance::childId);

        @Override
        public String toString() {
            return "StudentAttendance{childId=" + childId + ", childName=[REDACTED], state="
                    + state + '}';
        }
    }

    public record LessonDateKey(long lessonId, LocalDate lessonDate) {
    }
}
