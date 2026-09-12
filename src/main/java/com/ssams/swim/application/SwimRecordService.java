package com.ssams.swim.application;

import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.application.ChildRecordSelectionService;
import com.ssams.child.application.ChildRecordSelectionService.Option;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.application.ChildLessonQueryService;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import com.ssams.swim.repository.SwimRecordRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.ssams.swim.application.SwimRecordValidationException.Reason.*;

@Service
@Transactional(readOnly = true)
public class SwimRecordService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");
    private static final LocalDate MIN_DATE = LocalDate.of(1000, 1, 1);
    private static final LocalDate MAX_DATE = LocalDate.of(9999, 12, 31);
    private static final int HISTORY_PAGE_SIZE = 25;

    private final SwimRecordRepository recordRepository;
    private final ChildRecordSelectionService childSelectionService;
    private final ChildLessonQueryService childLessonQueryService;
    private final ChildRepository childRepository;
    private final AppUserRepository userRepository;
    private final Clock clock;

    public SwimRecordService(SwimRecordRepository recordRepository,
                             ChildRecordSelectionService childSelectionService,
                             ChildLessonQueryService childLessonQueryService,
                             ChildRepository childRepository,
                             AppUserRepository userRepository, Clock clock) {
        this.recordRepository = recordRepository;
        this.childSelectionService = childSelectionService;
        this.childLessonQueryService = childLessonQueryService;
        this.childRepository = childRepository;
        this.userRepository = userRepository;
        this.clock = clock;
    }

    public LocalDate today() {
        return LocalDate.now(clock.withZone(BUSINESS_ZONE));
    }

    public Register findRegister(LocalDate measuredOn, SwimStroke stroke, int distanceM) {
        requireEvent(measuredOn, stroke, distanceM);
        Map<Long, SwimRecord> records = recordRepository
                .findAllByMeasuredOnAndStrokeAndDistanceM(measuredOn, stroke, distanceM)
                .stream().collect(Collectors.toMap(SwimRecord::getChildId, Function.identity()));
        Map<Long, Option> children = new HashMap<>();
        childSelectionService.findActiveChildren().forEach(child -> children.put(child.id(), child));
        children.putAll(childSelectionService.findChildrenById(records.keySet()));
        Map<Long, Integer> personalBests = new HashMap<>();
        if (!children.isEmpty()) {
            recordRepository.findPersonalBests(children.keySet(), stroke, distanceM)
                    .forEach(pb -> personalBests.put(pb.getChildId(), pb.getElapsedMs()));
        }
        Set<Long> lessonChildIds = childLessonQueryService.findChildIdsWithEffectiveLessonOn(measuredOn);
        List<StudentRow> students = children.values().stream()
                .sorted(Comparator.comparing((Option child) -> child.status() != ChildStatus.ACTIVE)
                        .thenComparing(child -> child.status() == ChildStatus.ACTIVE
                                && !lessonChildIds.contains(child.id()))
                        .thenComparing(Option::name).thenComparingLong(Option::id))
                .map(child -> {
                    SwimRecord record = records.get(child.id());
                    return new StudentRow(child.id(), child.name(), child.status(),
                            record == null ? null : record.getId(),
                            record == null ? null : record.getVersion(),
                            record == null ? null : record.getElapsedMs(),
                            personalBests.get(child.id()));
                }).toList();
        return new Register(measuredOn, stroke, distanceM, students);
    }

    public Page<RecordDetail> findHistory(int page) {
        return findHistory(page, null, null, null, null);
    }

    public Page<RecordDetail> findHistory(int page, LocalDate measuredOn, String childName,
                                          Integer distanceM, SwimStroke stroke) {
        String name = childName == null ? "" : childName.strip();
        if (page < 0 || name.length() > 100
                || measuredOn != null && (measuredOn.isBefore(MIN_DATE) || measuredOn.isAfter(MAX_DATE))
                || distanceM != null && !SwimRecord.supportsDistance(distanceM)) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        String namePattern = name.isEmpty() ? null
                : "%" + name.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        Page<SwimRecord> records = recordRepository.findHistory(measuredOn, namePattern, distanceM, stroke,
                PageRequest.of(page, HISTORY_PAGE_SIZE,
                        Sort.by(Sort.Order.desc("measuredOn"), Sort.Order.desc("id"))));
        Map<Long, Option> children = childSelectionService.findChildrenById(records.stream()
                .map(SwimRecord::getChildId).collect(Collectors.toSet()));
        return records.map(record -> detail(record, children.get(record.getChildId())));
    }

    public RecordDetail find(long recordId) {
        SwimRecord record = recordRepository.findById(recordId)
                .orElseThrow(SwimRecordNotFoundException::new);
        Option child = childSelectionService.findChildrenById(Set.of(record.getChildId()))
                .get(record.getChildId());
        return detail(record, child);
    }

    public Integer findPersonalBest(long childId, SwimStroke stroke, int distanceM) {
        if (childId <= 0 || stroke == null || !SwimRecord.supportsDistance(distanceM)) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        return recordRepository.findPersonalBest(childId, stroke, distanceM);
    }

    // These web write entry points start READ_COMMITTED transactions. Child row locks
    // protect status and record identity; absent records must not lock unrelated gaps.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void saveBatch(long actorId, BatchCommand command) {
        requireStaff(actorId);
        if (command == null || command.entries() == null || command.entries().size() > 10000) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        requireEvent(command.measuredOn(), command.stroke(), command.distanceM());
        Set<Long> childIds = requireEntries(command.entries());
        if (childIds.isEmpty()) {
            return;
        }
        // ChildManagementService uses the same ordered child locks for status changes.
        // Lock children before records everywhere, including corrections and deletion.
        Map<Long, Child> children = lockChildren(childIds);
        Map<Long, SwimRecord> stored = recordRepository.findForUpdate(childIds,
                        command.measuredOn(), command.stroke(), command.distanceM())
                .stream().collect(Collectors.toMap(SwimRecord::getChildId, Function.identity()));

        for (int index = 0; index < command.entries().size(); index++) {
            Entry entry = command.entries().get(index);
            if (isNewBlank(entry)) {
                continue;
            }
            Child child = children.get(entry.childId());
            if (child == null) {
                throw new SwimRecordValidationException(INVALID_STUDENT, index);
            }
            SwimRecord record = stored.get(entry.childId());
            requireExpectedRow(entry, record, index);
            if (entry.elapsedMs() != null && record == null && child.getStatus() != ChildStatus.ACTIVE) {
                throw new SwimRecordValidationException(INACTIVE_CHILD, index);
            }
        }

        try {
            for (Entry entry : command.entries()) {
                if (entry.elapsedMs() == null) {
                    continue;
                }
                SwimRecord record = stored.get(entry.childId());
                if (record == null) {
                    recordRepository.save(SwimRecord.create(entry.childId(), command.measuredOn(),
                            command.stroke(), command.distanceM(), entry.elapsedMs(), actorId));
                } else if (record.getElapsedMs() != entry.elapsedMs()) {
                    record.update(command.measuredOn(), command.stroke(), command.distanceM(), entry.elapsedMs());
                }
            }
            recordRepository.flush();
        } catch (DataIntegrityViolationException exception) {
            throw new SwimRecordValidationException(STALE_RECORD);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public long update(long actorId, long recordId, UpdateCommand command) {
        requireStaff(actorId);
        if (command == null || command.childId() <= 0 || !validVersion(command.expectedVersion())) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        requireEvent(command.measuredOn(), command.stroke(), command.distanceM());
        if (!SwimRecord.supportsElapsed(command.elapsedMs())) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        lockChild(command.childId());
        SwimRecord record = requireCurrentRecord(recordId, command.childId(), command.expectedVersion());
        List<SwimRecord> sameEvent = recordRepository.findForUpdate(Set.of(command.childId()),
                command.measuredOn(), command.stroke(), command.distanceM());
        if (sameEvent.stream().anyMatch(other -> other.getId() != recordId)) {
            throw new SwimRecordValidationException(STALE_RECORD);
        }
        if (record.getMeasuredOn().equals(command.measuredOn()) && record.getStroke() == command.stroke()
                && record.getDistanceM() == command.distanceM() && record.getElapsedMs() == command.elapsedMs()) {
            return record.getVersion();
        }
        record.update(command.measuredOn(), command.stroke(), command.distanceM(), command.elapsedMs());
        try {
            recordRepository.flush();
        } catch (DataIntegrityViolationException exception) {
            throw new SwimRecordValidationException(STALE_RECORD);
        }
        return record.getVersion();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(long actorId, long recordId, long childId, Long expectedVersion) {
        if (requireStaff(actorId).getRole() != UserRole.ADMIN) {
            throw new AccessDeniedException("record deletion access denied");
        }
        if (childId <= 0 || !validVersion(expectedVersion)) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        lockChild(childId);
        SwimRecord record = requireCurrentRecord(recordId, childId, expectedVersion);
        recordRepository.delete(record);
        recordRepository.flush();
    }

    private void requireExpectedRow(Entry entry, SwimRecord stored, int index) {
        if (entry.recordId() == null) {
            if (stored != null) {
                throw new SwimRecordValidationException(STALE_RECORD, index);
            }
            return;
        }
        if (stored == null || !stored.getId().equals(entry.recordId())) {
            Long suppliedChildId = recordRepository.findChildIdById(entry.recordId()).orElse(null);
            if (suppliedChildId != null && suppliedChildId != entry.childId()) {
                throw new SwimRecordValidationException(INVALID_RECORD, index);
            }
            throw new SwimRecordValidationException(STALE_RECORD, index);
        }
        if (stored.getVersion() != entry.expectedVersion()) {
            throw new SwimRecordValidationException(STALE_RECORD, index);
        }
    }

    private static Set<Long> requireEntries(List<Entry> entries) {
        Set<Long> seenChildIds = new HashSet<>();
        Set<Long> childIds = new HashSet<>();
        for (int index = 0; index < entries.size(); index++) {
            Entry entry = entries.get(index);
            if (entry == null || entry.childId() <= 0 || !seenChildIds.add(entry.childId())
                    || entry.recordId() == null && entry.expectedVersion() != null
                    || entry.recordId() != null && (entry.recordId() <= 0 || !validVersion(entry.expectedVersion()))
                    || entry.elapsedMs() != null && !SwimRecord.supportsElapsed(entry.elapsedMs())) {
                throw new SwimRecordValidationException(INVALID_INPUT, index);
            }
            if (!isNewBlank(entry)) {
                childIds.add(entry.childId());
            }
        }
        return childIds;
    }

    private void requireEvent(LocalDate date, SwimStroke stroke, int distanceM) {
        if (date == null || date.isBefore(MIN_DATE) || date.isAfter(MAX_DATE)
                || stroke == null || !SwimRecord.supportsDistance(distanceM)) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        if (date.isAfter(today())) {
            throw new SwimRecordValidationException(FUTURE_DATE);
        }
    }

    private AppUser requireStaff(long actorId) {
        if (actorId <= 0) {
            throw new AccessDeniedException("record management access denied");
        }
        return userRepository.findById(actorId)
                .filter(user -> user.getStatus() == UserStatus.ACTIVE)
                .filter(user -> user.getRole() == UserRole.ADMIN || user.getRole() == UserRole.COACH)
                .orElseThrow(() -> new AccessDeniedException("record management access denied"));
    }

    private Map<Long, Child> lockChildren(Set<Long> childIds) {
        return childRepository.findAllByIdInForUpdate(childIds.stream().sorted().toList())
                .stream().collect(Collectors.toMap(Child::getId, Function.identity()));
    }

    private void lockChild(long childId) {
        childRepository.findByIdForUpdate(childId)
                .orElseThrow(() -> new SwimRecordValidationException(INVALID_STUDENT));
    }

    private SwimRecord requireCurrentRecord(long recordId, long childId, long expectedVersion) {
        // Check the immutable owner as a scalar first: a forged ID must not lock a
        // different child's record or put a stale entity into the persistence context.
        long storedChildId = recordRepository.findChildIdById(recordId)
                .orElseThrow(() -> new SwimRecordValidationException(STALE_RECORD));
        if (storedChildId != childId) {
            throw new SwimRecordValidationException(INVALID_RECORD);
        }
        SwimRecord record = recordRepository.findByIdForUpdate(recordId)
                .orElseThrow(() -> new SwimRecordValidationException(STALE_RECORD));
        if (record.getChildId() != childId) {
            throw new SwimRecordValidationException(INVALID_RECORD);
        }
        if (record.getVersion() != expectedVersion) {
            throw new SwimRecordValidationException(STALE_RECORD);
        }
        return record;
    }

    private static boolean validVersion(Long version) {
        return version != null && version >= 0;
    }

    private static boolean isNewBlank(Entry entry) {
        return entry.recordId() == null && entry.elapsedMs() == null;
    }

    private static RecordDetail detail(SwimRecord record, Option child) {
        if (child == null) {
            throw new IllegalStateException("record references a missing child");
        }
        return new RecordDetail(record.getId(), child.id(), child.name(), child.status(),
                record.getMeasuredOn(), record.getStroke(), record.getDistanceM(),
                record.getElapsedMs(), record.getVersion());
    }

    public record BatchCommand(LocalDate measuredOn, SwimStroke stroke, int distanceM, List<Entry> entries) {
        public BatchCommand {
            entries = entries == null ? null : Collections.unmodifiableList(new ArrayList<>(entries));
        }
        @Override
        public String toString() { return "SwimRecordBatchCommand{records=[REDACTED]}"; }
    }

    public record Entry(long childId, Long recordId, Long expectedVersion, Integer elapsedMs) {
        @Override
        public String toString() { return "SwimRecordEntry{record=[REDACTED]}"; }
    }

    public record UpdateCommand(long childId, Long expectedVersion, LocalDate measuredOn,
                                SwimStroke stroke, int distanceM, int elapsedMs) {
        @Override
        public String toString() { return "SwimRecordUpdateCommand{record=[REDACTED]}"; }
    }

    public record Register(LocalDate measuredOn, SwimStroke stroke, int distanceM, List<StudentRow> students) {
        public Register { students = List.copyOf(students); }
        @Override
        public String toString() { return "SwimRecordRegister{records=[REDACTED]}"; }
    }

    public record StudentRow(long childId, String childName, ChildStatus childStatus, Long recordId,
                             Long version, Integer elapsedMs, Integer personalBestMs) {
        @Override
        public String toString() { return "SwimRecordStudentRow{personalData=[REDACTED]}"; }
    }

    public record RecordDetail(long id, long childId, String childName, ChildStatus childStatus,
                               LocalDate measuredOn, SwimStroke stroke, int distanceM,
                               int elapsedMs, long version) {
        @Override
        public String toString() { return "SwimRecordDetail{personalData=[REDACTED]}"; }
    }
}
