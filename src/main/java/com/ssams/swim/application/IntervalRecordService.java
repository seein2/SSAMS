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
import com.ssams.swim.domain.IntervalRecord;
import com.ssams.swim.domain.IntervalStroke;
import com.ssams.swim.repository.IntervalRecordRepository;
import com.ssams.swim.repository.IntervalRecordSubmissionRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.ssams.swim.application.SwimRecordValidationException.Reason.*;

@Service
@Transactional(readOnly = true)
public class IntervalRecordService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");
    private static final LocalDate MIN_DATE = LocalDate.of(1000, 1, 1);
    private static final LocalDate MAX_DATE = LocalDate.of(9999, 12, 31);
    private static final int HISTORY_PAGE_SIZE = 25;

    private final IntervalRecordRepository recordRepository;
    private final IntervalRecordSubmissionRepository submissionRepository;
    private final ChildRecordSelectionService childSelectionService;
    private final ChildLessonQueryService childLessonQueryService;
    private final ChildRepository childRepository;
    private final AppUserRepository userRepository;
    private final Clock clock;

    public IntervalRecordService(IntervalRecordRepository recordRepository,
                                 IntervalRecordSubmissionRepository submissionRepository,
                                 ChildRecordSelectionService childSelectionService,
                                 ChildLessonQueryService childLessonQueryService,
                                 ChildRepository childRepository, AppUserRepository userRepository,
                                 Clock clock) {
        this.recordRepository = recordRepository;
        this.submissionRepository = submissionRepository;
        this.childSelectionService = childSelectionService;
        this.childLessonQueryService = childLessonQueryService;
        this.childRepository = childRepository;
        this.userRepository = userRepository;
        this.clock = clock;
    }

    public LocalDate today() {
        return LocalDate.now(clock.withZone(BUSINESS_ZONE));
    }

    public List<Option> findStudents(LocalDate performedOn) {
        if (performedOn == null || performedOn.isBefore(MIN_DATE) || performedOn.isAfter(MAX_DATE)) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        if (performedOn.isAfter(today())) {
            throw new SwimRecordValidationException(FUTURE_DATE);
        }
        Set<Long> lessonChildIds = childLessonQueryService.findChildIdsWithEffectiveLessonOn(performedOn);
        return childSelectionService.findActiveChildren().stream()
                .sorted(Comparator.comparing(child -> !lessonChildIds.contains(child.id())))
                .toList();
    }

    public Page<RecordDetail> findHistory(int page, LocalDate performedOn, String childName,
                                          Integer distanceM, IntervalStroke stroke) {
        String name = childName == null ? "" : childName.strip();
        if (page < 0 || name.length() > 100
                || performedOn != null && (performedOn.isBefore(MIN_DATE) || performedOn.isAfter(MAX_DATE))
                || distanceM != null && !IntervalRecord.supportsDistance(distanceM)) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        String namePattern = name.isEmpty() ? null
                : "%" + name.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        Page<IntervalRecord> records = recordRepository.findHistory(performedOn, namePattern, distanceM, stroke,
                PageRequest.of(page, HISTORY_PAGE_SIZE,
                        Sort.by(Sort.Order.desc("performedOn"), Sort.Order.desc("id"))));
        Map<Long, Option> children = childSelectionService.findChildrenById(records.stream()
                .map(IntervalRecord::getChildId).collect(Collectors.toSet()));
        return records.map(record -> detail(record, children.get(record.getChildId())));
    }

    public RecordDetail find(long recordId) {
        IntervalRecord record = recordRepository.findById(recordId)
                .orElseThrow(SwimRecordNotFoundException::new);
        Option child = childSelectionService.findChildrenById(Set.of(record.getChildId()))
                .get(record.getChildId());
        return detail(record, child);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int saveBatch(long actorId, BatchCommand command) {
        requireStaff(actorId);
        if (command == null) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        requireToken(command.submissionToken());
        requireValues(command.performedOn(), command.stroke(), command.distanceM(),
                command.targetIntervalMs(), command.plannedRepetitions());
        List<Long> childIds = requireChildren(command.childIds());
        String payloadHash = payloadHash(command, childIds);
        var receipt = submissionRepository.claim(command.submissionToken(), actorId, payloadHash, clock.instant());
        if (receipt.actorId() != actorId || !receipt.payloadHash().equals(payloadHash)) {
            throw new SwimRecordValidationException(SUBMISSION_CONFLICT);
        }
        if (receipt.completed()) {
            return 0;
        }

        // Status changes use the same ordered child locks. The request receipt is
        // locked first; only this submission is serialized, not every staff write.
        Map<Long, Child> children = childRepository.findAllByIdInForUpdate(childIds).stream()
                .collect(Collectors.toMap(Child::getId, Function.identity()));
        for (long childId : childIds) {
            Child child = children.get(childId);
            if (child == null) {
                throw new SwimRecordValidationException(INVALID_STUDENT);
            }
            if (child.getStatus() != ChildStatus.ACTIVE) {
                throw new SwimRecordValidationException(INACTIVE_CHILD);
            }
        }
        for (long childId : childIds) {
            recordRepository.save(IntervalRecord.create(childId, command.performedOn(), command.stroke(),
                    command.distanceM(), command.targetIntervalMs(), command.plannedRepetitions(), actorId));
        }
        recordRepository.flush();
        submissionRepository.complete(command.submissionToken());
        return childIds.size();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void update(long actorId, long recordId, UpdateCommand command) {
        requireStaff(actorId);
        if (command == null || command.childId() <= 0 || !validVersion(command.expectedVersion())) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        requireValues(command.performedOn(), command.stroke(), command.distanceM(),
                command.targetIntervalMs(), command.plannedRepetitions());
        lockChild(command.childId());
        IntervalRecord record = requireCurrentRecord(recordId, command.childId(), command.expectedVersion());
        record.update(command.performedOn(), command.stroke(), command.distanceM(),
                command.targetIntervalMs(), command.plannedRepetitions());
        recordRepository.flush();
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
        IntervalRecord record = requireCurrentRecord(recordId, childId, expectedVersion);
        recordRepository.delete(record);
        recordRepository.flush();
    }

    private void requireValues(LocalDate performedOn, IntervalStroke stroke, int distanceM,
                               int targetIntervalMs, int plannedRepetitions) {
        if (performedOn == null || performedOn.isBefore(MIN_DATE) || performedOn.isAfter(MAX_DATE)
                || stroke == null || !IntervalRecord.supportsDistance(distanceM)
                || !IntervalRecord.supportsTargetInterval(targetIntervalMs) || plannedRepetitions <= 0) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        if (performedOn.isAfter(today())) {
            throw new SwimRecordValidationException(FUTURE_DATE);
        }
    }

    private static List<Long> requireChildren(List<Long> childIds) {
        if (childIds == null || childIds.isEmpty() || childIds.size() > 10_000) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        Set<Long> seen = new HashSet<>();
        for (Long childId : childIds) {
            if (childId == null || childId <= 0 || !seen.add(childId)) {
                throw new SwimRecordValidationException(INVALID_INPUT);
            }
        }
        return childIds.stream().sorted().toList();
    }

    private static void requireToken(String token) {
        if (token == null || token.length() != 36) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        try {
            if (!UUID.fromString(token).toString().equals(token)) {
                throw new SwimRecordValidationException(INVALID_INPUT);
            }
        } catch (IllegalArgumentException exception) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
    }

    private static String payloadHash(BatchCommand command, List<Long> sortedChildIds) {
        StringBuilder canonical = new StringBuilder().append(command.performedOn()).append('|')
                .append(command.stroke().name()).append('|').append(command.distanceM()).append('|')
                .append(command.targetIntervalMs()).append('|').append(command.plannedRepetitions());
        sortedChildIds.forEach(childId -> canonical.append('|').append(childId));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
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

    private void lockChild(long childId) {
        childRepository.findByIdForUpdate(childId)
                .orElseThrow(() -> new SwimRecordValidationException(INVALID_STUDENT));
    }

    private IntervalRecord requireCurrentRecord(long recordId, long childId, long expectedVersion) {
        // Validate the immutable owner before locking a record, so a forged ID
        // cannot change lock order or load a different child's record for mutation.
        long storedChildId = recordRepository.findChildIdById(recordId)
                .orElseThrow(() -> new SwimRecordValidationException(STALE_RECORD));
        if (storedChildId != childId) {
            throw new SwimRecordValidationException(INVALID_RECORD);
        }
        IntervalRecord record = recordRepository.findByIdForUpdate(recordId)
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

    private static RecordDetail detail(IntervalRecord record, Option child) {
        if (child == null) {
            throw new IllegalStateException("record references a missing child");
        }
        return new RecordDetail(record.getId(), child.id(), child.name(), child.status(),
                record.getPerformedOn(), record.getStroke(), record.getDistanceM(),
                record.getTargetIntervalMs(), record.getPlannedRepetitions(), record.getVersion());
    }

    public record BatchCommand(String submissionToken, LocalDate performedOn, IntervalStroke stroke,
                               int distanceM, int targetIntervalMs, int plannedRepetitions,
                               List<Long> childIds) {
        public BatchCommand {
            childIds = childIds == null ? null : Collections.unmodifiableList(new ArrayList<>(childIds));
        }
        @Override
        public String toString() { return "IntervalRecordBatchCommand{records=[REDACTED]}"; }
    }

    public record UpdateCommand(long childId, Long expectedVersion, LocalDate performedOn,
                                IntervalStroke stroke, int distanceM, int targetIntervalMs,
                                int plannedRepetitions) {
        @Override
        public String toString() { return "IntervalRecordUpdateCommand{record=[REDACTED]}"; }
    }

    public record RecordDetail(long id, long childId, String childName, ChildStatus childStatus,
                               LocalDate performedOn, IntervalStroke stroke, int distanceM,
                               int targetIntervalMs, int plannedRepetitions, long version) {
        @Override
        public String toString() { return "IntervalRecordDetail{personalData=[REDACTED]}"; }
    }
}
