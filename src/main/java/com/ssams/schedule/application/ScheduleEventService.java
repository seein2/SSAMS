package com.ssams.schedule.application;

import com.ssams.child.application.ChildScheduleOption;
import com.ssams.child.application.ChildScheduleSelectionService;
import com.ssams.child.domain.ChildStatus;
import com.ssams.schedule.domain.ScheduleEvent;
import com.ssams.schedule.domain.ScheduleEvent.Status;
import com.ssams.schedule.domain.ScheduleEvent.TargetScope;
import com.ssams.schedule.repository.ScheduleEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static com.ssams.schedule.application.ScheduleValidationException.Reason.CLOSURE_CONFIRMATION_REQUIRED;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.EVENT_ALREADY_STARTED;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.EVENT_NOT_IN_FUTURE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_EVENT;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_EVENT_TARGETS;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_RULE;

@Service
public class ScheduleEventService {

    public static final int MAX_EVENT_DATES = 100;

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");
    private static final long MAX_QUERY_DAYS = 366;

    private final ScheduleEventRepository eventRepository;
    private final ChildScheduleSelectionService childSelectionService;
    private final FacilityClosureService closureService;
    private final Clock clock;

    public ScheduleEventService(
            ScheduleEventRepository eventRepository,
            ChildScheduleSelectionService childSelectionService,
            FacilityClosureService closureService,
            Clock clock
    ) {
        this.eventRepository = eventRepository;
        this.childSelectionService = childSelectionService;
        this.closureService = closureService;
        this.clock = clock;
    }

    @Transactional
    public int create(CreateCommand command) {
        Instant now = clock.instant();
        List<ScheduleEventCommand> commands = commandsForDates(command);
        List<ValidatedInput> inputs = commands.stream()
                .map(input -> validateInput(input, now))
                .toList();
        ValidatedInput sharedInput = inputs.getFirst();
        if ((sharedInput.targetScope() == TargetScope.ALL && !sharedInput.requestedChildIds().isEmpty())
                || (sharedInput.targetScope() == TargetScope.SELECTED && sharedInput.requestedChildIds().isEmpty())) {
            throw new ScheduleValidationException(INVALID_EVENT_TARGETS);
        }
        // 서로 다른 요청도 날짜와 학생을 같은 순서로 잠근다.
        commands.forEach(this::requireClosureConfirmation);
        lockAndRequireActive(sharedInput.requestedChildIds());
        List<ScheduleEvent> events = inputs.stream()
                .map(ScheduleEventService::createEvent)
                .toList();
        eventRepository.saveAll(events);
        return events.size();
    }

    private static List<ScheduleEventCommand> commandsForDates(CreateCommand command) {
        if (command == null
                || command.eventDates() == null || command.eventDates().isEmpty()
                || command.eventDates().size() > MAX_EVENT_DATES
                || command.eventDates().contains(null)) {
            throw new ScheduleValidationException(INVALID_EVENT);
        }
        return command.eventDates().stream().distinct().sorted()
                .map(date -> new ScheduleEventCommand(
                        command.title(), date, command.startTime(), command.targetScope(),
                        command.selectedChildIds(), command.closureConfirmedDates().contains(date), date
                ))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<EventSummary> findAll() {
        Instant now = clock.instant();
        return eventRepository.findAllByStatusOrderByStartAtDescIdDesc(Status.ACTIVE)
                .stream()
                .map(event -> toSummary(event, now))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<EventSummary> findInRange(LocalDate fromDate, LocalDate toDate) {
        BusinessRange range = businessRange(fromDate, toDate);
        Instant now = clock.instant();
        return eventRepository.findAllInRange(
                        range.fromInclusive(),
                        range.toExclusive(),
                        Status.ACTIVE
                )
                .stream()
                .map(event -> toSummary(event, now))
                .toList();
    }

    @Transactional(readOnly = true)
    public EventDetail findDetail(long eventId) {
        ScheduleEvent event = eventRepository.findByIdAndStatus(eventId, Status.ACTIVE)
                .orElseThrow(ScheduleNotFoundException::new);
        List<SelectedTarget> selectedTargets = selectedTargets(event);
        boolean editable = event.isEditableAt(clock.instant());
        List<ChildScheduleOption> activeTargetOptions = editable
                ? childSelectionService.findActiveChildren()
                : List.of();
        ZonedDateTime businessStart = businessStart(event.getStartAt());
        return new EventDetail(
                event.getId(),
                event.getTitle(),
                businessStart.toLocalDate(),
                businessStart.toLocalTime(),
                event.getTargetScope(),
                selectedTargets,
                activeTargetOptions,
                editable
        );
    }

    @Transactional(readOnly = true)
    public List<ChildScheduleOption> findActiveTargetOptions() {
        return childSelectionService.findActiveChildren();
    }

    @Transactional
    public void update(long eventId, ScheduleEventCommand command) {
        ScheduleEvent event = lockActiveEvent(eventId);
        Instant now = clock.instant();
        if (!event.isEditableAt(now)) {
            throw new ScheduleValidationException(EVENT_ALREADY_STARTED);
        }

        ValidatedInput input = validateInput(command, now);
        requireClosureConfirmation(command);
        Set<Long> selectedChildIds = targetsForUpdate(event, input);
        try {
            event.change(
                    input.title(),
                    input.targetScope(),
                    input.startAt(),
                    selectedChildIds
            );
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new ScheduleValidationException(INVALID_EVENT);
        }
    }

    @Transactional
    public LocalDate hide(long eventId) {
        ScheduleEvent event = lockActiveEvent(eventId);
        LocalDate eventDate = businessStart(event.getStartAt()).toLocalDate();
        event.hide();
        return eventDate;
    }

    @Transactional(readOnly = true)
    public List<EventSummary> findForChild(
            long childId,
            LocalDate fromDate,
            LocalDate toDate
    ) {
        return findForChild(childId, fromDate, toDate, clock.instant());
    }

    List<EventSummary> findForChild(
            long childId,
            LocalDate fromDate,
            LocalDate toDate,
            Instant now
    ) {
        BusinessRange range = businessRange(fromDate, toDate);
        ChildScheduleOption child = requireChild(childId);
        return eventRepository.findAllInRange(
                        range.fromInclusive(),
                        range.toExclusive(),
                        Status.ACTIVE
                )
                .stream()
                .filter(event -> isVisibleToChild(event, child, now))
                .map(event -> toSummary(event, now))
                .toList();
    }

    Optional<EventSummary> findNextForChild(long childId, Instant now) {
        ChildScheduleOption child = requireChild(childId);
        return eventRepository.findAllStartingAtOrAfter(now, Status.ACTIVE)
                .stream()
                .filter(event -> !event.getStartAt().isBefore(now))
                .filter(event -> isVisibleToChild(event, child, now))
                .findFirst()
                .map(event -> toSummary(event, now));
    }

    private ChildScheduleOption requireChild(long childId) {
        ChildScheduleOption child = childSelectionService.findChildById(childId);
        if (child == null || child.createdAt() == null) {
            throw new ScheduleNotFoundException();
        }
        return child;
    }

    private ScheduleEvent lockActiveEvent(long eventId) {
        ScheduleEvent event = eventRepository.findByIdForUpdate(eventId)
                .orElseThrow(ScheduleNotFoundException::new);
        event.getSelectedChildIds().size();
        if (event.getStatus() != Status.ACTIVE) {
            throw new ScheduleNotFoundException();
        }
        return event;
    }

    private void requireClosureConfirmation(ScheduleEventCommand command) {
        if (!closureService.findActiveOnForUpdate(command.eventDate()).isEmpty()
                && !command.confirmsClosureFor(command.eventDate())) {
            throw new ScheduleValidationException(
                    CLOSURE_CONFIRMATION_REQUIRED,
                    command.eventDate()
            );
        }
    }

    private Set<Long> targetsForUpdate(ScheduleEvent event, ValidatedInput input) {
        if (input.targetScope() == TargetScope.ALL) {
            if (!input.requestedChildIds().isEmpty()) {
                throw new ScheduleValidationException(INVALID_EVENT_TARGETS);
            }
            return Set.of();
        }

        Set<Long> existingChildIds = event.getSelectedChildIds();
        if (event.getTargetScope() != TargetScope.SELECTED) {
            if (input.requestedChildIds().isEmpty()) {
                throw new ScheduleValidationException(INVALID_EVENT_TARGETS);
            }
            lockAndRequireActive(input.requestedChildIds());
            return new LinkedHashSet<>(input.requestedChildIds());
        }

        LinkedHashSet<Long> allRelevantIds = new LinkedHashSet<>(existingChildIds);
        allRelevantIds.addAll(input.requestedChildIds());
        Map<Long, ChildScheduleOption> lockedChildren = lockChildren(allRelevantIds);

        LinkedHashSet<Long> desiredChildIds = new LinkedHashSet<>(input.requestedChildIds());
        existingChildIds.stream()
                .filter(childId -> {
                    ChildScheduleOption child = lockedChildren.get(childId);
                    return child == null || child.status() != ChildStatus.ACTIVE;
                })
                .forEach(desiredChildIds::add);

        Set<Long> newChildIds = input.requestedChildIds().stream()
                .filter(childId -> !existingChildIds.contains(childId))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        requireTargetsActive(newChildIds, lockedChildren);
        if (desiredChildIds.isEmpty()) {
            throw new ScheduleValidationException(INVALID_EVENT_TARGETS);
        }
        return desiredChildIds;
    }

    private void lockAndRequireActive(Collection<Long> childIds) {
        Map<Long, ChildScheduleOption> lockedChildren = lockChildren(childIds);
        requireTargetsActive(childIds, lockedChildren);
    }

    private Map<Long, ChildScheduleOption> lockChildren(Collection<Long> childIds) {
        if (childIds.isEmpty()) {
            return Map.of();
        }
        return childSelectionService.findChildrenByIdForUpdate(
                childIds.stream().sorted().toList()
        );
    }

    private static void requireTargetsActive(
            Collection<Long> childIds,
            Map<Long, ChildScheduleOption> childrenById
    ) {
        boolean invalid = childIds.stream().anyMatch(childId -> {
            ChildScheduleOption child = childrenById.get(childId);
            return child == null || child.status() != ChildStatus.ACTIVE;
        });
        if (invalid) {
            throw new ScheduleValidationException(INVALID_EVENT_TARGETS);
        }
    }

    private List<SelectedTarget> selectedTargets(ScheduleEvent event) {
        Map<Long, ChildScheduleOption> childrenById = childSelectionService.findChildrenById(
                event.getSelectedChildIds()
        );
        return event.getSelectedChildIds()
                .stream()
                .map(childId -> {
                    ChildScheduleOption child = childrenById.get(childId);
                    if (child == null) {
                        return new SelectedTarget(childId, "-", ChildStatus.INACTIVE);
                    }
                    return new SelectedTarget(child.id(), child.name(), child.status());
                })
                .sorted(Comparator.comparing(SelectedTarget::childName)
                        .thenComparingLong(SelectedTarget::childId))
                .toList();
    }

    private static ValidatedInput validateInput(
            ScheduleEventCommand command,
            Instant now
    ) {
        if (command == null
                || command.eventDate() == null
                || command.eventDate().getYear() < 1000
                || command.eventDate().getYear() > 9999
                || command.startTime() == null
                || command.targetScope() == null
                || command.startTime().getSecond() != 0
                || command.startTime().getNano() != 0) {
            throw new ScheduleValidationException(INVALID_EVENT);
        }

        Instant startAt;
        try {
            startAt = ZonedDateTime.of(
                    command.eventDate(),
                    command.startTime(),
                    BUSINESS_ZONE
            ).toInstant();
        } catch (DateTimeException exception) {
            throw new ScheduleValidationException(INVALID_EVENT);
        }
        if (!startAt.isAfter(now)) {
            throw new ScheduleValidationException(EVENT_NOT_IN_FUTURE);
        }

        List<Long> requestedChildIds = requireDistinctChildIds(command.selectedChildIds());
        return new ValidatedInput(
                command.title(),
                command.targetScope(),
                startAt,
                requestedChildIds
        );
    }

    private static List<Long> requireDistinctChildIds(List<Long> childIds) {
        if (childIds == null) {
            return List.of();
        }
        LinkedHashSet<Long> distinct = new LinkedHashSet<>();
        for (Long childId : childIds) {
            if (childId == null || childId <= 0 || !distinct.add(childId)) {
                throw new ScheduleValidationException(INVALID_EVENT_TARGETS);
            }
        }
        return List.copyOf(distinct);
    }

    private static ScheduleEvent createEvent(ValidatedInput input) {
        try {
            return ScheduleEvent.create(
                    input.title(),
                    input.targetScope(),
                    input.startAt(),
                    input.requestedChildIds()
            );
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new ScheduleValidationException(INVALID_EVENT);
        }
    }

    private static EventSummary toSummary(ScheduleEvent event, Instant now) {
        ZonedDateTime businessStart = businessStart(event.getStartAt());
        return new EventSummary(
                event.getId(),
                event.getTitle(),
                businessStart.toLocalDate(),
                businessStart.toLocalTime(),
                event.getTargetScope(),
                event.isEditableAt(now)
        );
    }

    private static boolean isVisibleToChild(
            ScheduleEvent event,
            ChildScheduleOption child,
            Instant now
    ) {
        if (event.getTargetScope() == TargetScope.SELECTED) {
            return event.getSelectedChildIds().contains(child.id());
        }
        boolean futureEvent = now.isBefore(event.getStartAt());
        boolean registeredByStart = !child.createdAt().isAfter(event.getStartAt());
        return registeredByStart
                && (!futureEvent || child.status() == ChildStatus.ACTIVE);
    }

    private static ZonedDateTime businessStart(Instant startAt) {
        return Objects.requireNonNull(startAt, "startAt must not be null")
                .atZone(BUSINESS_ZONE);
    }

    private static void requireRange(LocalDate fromDate, LocalDate toDate) {
        if (fromDate == null
                || toDate == null
                || toDate.isBefore(fromDate)
                || ChronoUnit.DAYS.between(fromDate, toDate) > MAX_QUERY_DAYS) {
            throw new ScheduleValidationException(INVALID_RULE);
        }
    }

    private static BusinessRange businessRange(LocalDate fromDate, LocalDate toDate) {
        requireRange(fromDate, toDate);
        try {
            return new BusinessRange(
                    fromDate.atStartOfDay(BUSINESS_ZONE).toInstant(),
                    toDate.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant()
            );
        } catch (DateTimeException exception) {
            throw new ScheduleValidationException(INVALID_RULE);
        }
    }

    private record ValidatedInput(
            String title,
            TargetScope targetScope,
            Instant startAt,
            List<Long> requestedChildIds
    ) {
    }

    private record BusinessRange(Instant fromInclusive, Instant toExclusive) {
    }

    public record CreateCommand(
            String title,
            List<LocalDate> eventDates,
            LocalTime startTime,
            TargetScope targetScope,
            List<Long> selectedChildIds,
            List<LocalDate> closureConfirmedDates
    ) {
        public CreateCommand {
            eventDates = eventDates == null ? null
                    : Collections.unmodifiableList(new ArrayList<>(eventDates));
            selectedChildIds = selectedChildIds == null ? List.of()
                    : Collections.unmodifiableList(new ArrayList<>(selectedChildIds));
            closureConfirmedDates = closureConfirmedDates == null ? List.of()
                    : Collections.unmodifiableList(new ArrayList<>(closureConfirmedDates));
        }

        @Override
        public String toString() {
            return "ScheduleEventCreateCommand{request=[REDACTED]}";
        }
    }

    public record EventSummary(
            long id,
            String title,
            LocalDate eventDate,
            LocalTime startTime,
            TargetScope targetScope,
            boolean editable
    ) {
        @Override
        public String toString() {
            return "EventSummary{id=" + id
                    + ", title=[REDACTED], dateTime=[REDACTED], targetScope="
                    + targetScope + ", editable=" + editable + '}';
        }
    }

    public record EventDetail(
            long id,
            String title,
            LocalDate eventDate,
            LocalTime startTime,
            TargetScope targetScope,
            List<SelectedTarget> selectedTargets,
            List<ChildScheduleOption> activeTargetOptions,
            boolean editable
    ) {
        @Override
        public String toString() {
            return "EventDetail{id=" + id
                    + ", title=[REDACTED], dateTime=[REDACTED], targetScope="
                    + targetScope + ", selectedTargets=[REDACTED]}";
        }
    }

    public record SelectedTarget(
            long childId,
            String childName,
            ChildStatus childStatus
    ) {
        @Override
        public String toString() {
            return "SelectedTarget{child=[REDACTED], status=" + childStatus + '}';
        }
    }
}
