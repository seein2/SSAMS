package com.ssams.swim.application;

import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.application.ChildRecordSelectionService;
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
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.ssams.swim.application.SwimRecordValidationException.Reason.INVALID_INPUT;
import static com.ssams.swim.application.SwimRecordValidationException.Reason.INVALID_STUDENT;
import static com.ssams.swim.application.SwimRecordValidationException.Reason.SUBMISSION_CONFLICT;

@Service
@Transactional(readOnly = true)
public class IntervalRecordService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");
    private static final long MIN_TIMESTAMP = Instant.parse("2000-01-01T00:00:00Z").toEpochMilli();
    private static final Map<IntervalStroke, String> STROKES = Map.of(IntervalStroke.FREESTYLE, "자유형", IntervalStroke.BACKSTROKE, "배영",
            IntervalStroke.BREASTSTROKE, "평영", IntervalStroke.BUTTERFLY, "접영", IntervalStroke.IM, "개인혼영", IntervalStroke.FREESTYLE_KICK, "자유형 발차기");
    private static final TypeReference<List<RoundResult>> ROUND_RESULTS = new TypeReference<>() {};
    private static final int HISTORY_PAGE_SIZE = 20;
    private static final int CHILD_TRAINING_DAYS_PER_PAGE = 5;

    private final IntervalRecordRepository results;
    private final IntervalRecordSubmissionRepository submissions;
    private final ChildRecordSelectionService children;
    private final AppUserRepository users;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    public IntervalRecordService(IntervalRecordRepository results,
                                 IntervalRecordSubmissionRepository submissions,
                                 ChildRecordSelectionService children, AppUserRepository users,
                                 JsonMapper jsonMapper, Clock clock) {
        this.results = results;
        this.submissions = submissions;
        this.children = children;
        this.users = users;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public long save(long actorId, SaveCommand command) {
        requireStaff(actorId);
        LocalDate performedOn = validate(command);
        String hash = payloadHash(command);
        var receipt = submissions.claim(command.clientSessionId(), actorId, hash, clock.instant());
        if (receipt.actorId() != actorId || !receipt.payloadHash().equals(hash)) {
            throw new SwimRecordValidationException(SUBMISSION_CONFLICT);
        }
        if (receipt.completed()) {
            return results.findByClientSessionIdAndStudentOrder(command.clientSessionId(), 0)
                    .orElseThrow().getId();
        }

        // Offline uploads may arrive after a student is made inactive. Keep the
        // server's name snapshot; no active-only lookup or client-supplied name.
        var selectedChildren = children.findChildrenById(command.students().stream()
                .map(student -> Long.parseLong(student.id())).toList());
        Config config = command.config();
        List<IntervalRecord> records = new ArrayList<>();
        for (StudentCommand student : command.students()) {
            var child = selectedChildren.get(Long.parseLong(student.id()));
            if (child == null) {
                throw new SwimRecordValidationException(INVALID_STUDENT);
            }
            List<RoundResult> rounds = student.records().stream().map(record -> new RoundResult(
                    record.status(), record.start(), record.finish(),
                    "complete".equals(record.status()) ? record.finish() - record.start() : null)).toList();
            records.add(IntervalRecord.create(command.clientSessionId(), records.size(), child.id(), child.name(),
                    performedOn, Instant.ofEpochMilli(command.completedAt()), strokeCode(config.stroke()),
                    config.distance(), config.interval(), config.repetitions(), jsonMapper.writeValueAsString(rounds),
                    actorId, clock.instant()));
        }
        results.saveAllAndFlush(records);
        submissions.complete(command.clientSessionId());
        return records.getFirst().getId();
    }

    public Page<Summary> findHistory(long actorId, int page, LocalDate performedOn, String childName) {
        requireStaff(actorId);
        requirePage(page, HISTORY_PAGE_SIZE);
        String name = childName == null ? "" : childName.strip();
        if (name.length() > 100
                || performedOn != null && (performedOn.getYear() < 1000 || performedOn.getYear() > 9999)) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        String namePattern = name.isEmpty() ? null
                : "%" + name.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        return results.findHistory(performedOn, namePattern, historyPage(page))
                .map(result -> new Summary(result.getId(), result.getPerformedOn(), result.getCompletedAt(),
                        new Config(result.getDistanceM(), STROKES.get(result.getStroke()), result.getTargetIntervalMs(),
                                result.getRepetitions()), result.getStudentCount()));
    }

    public Detail find(long actorId, long id) {
        requireStaff(actorId);
        IntervalRecord result = results.findByIdAndStudentOrder(id, 0)
                .orElseThrow(SwimRecordNotFoundException::new);
        return new Detail(result.getId(), result.getPerformedOn(), result.getCompletedAt(), config(result),
                results.findByClientSessionIdOrderByStudentOrder(result.getClientSessionId()).stream()
                        .map(this::studentResult).toList());
    }

    /** The caller must verify the parent's relationship before passing the child ID. */
    public Page<ChildTrainingDay> findChildHistory(long childId, int page) {
        requirePage(page, CHILD_TRAINING_DAYS_PER_PAGE);
        if (childId <= 0) throw new SwimRecordValidationException(INVALID_INPUT);
        Page<LocalDate> dates = results.findChildTrainingDates(childId,
                PageRequest.of(page, CHILD_TRAINING_DAYS_PER_PAGE));
        Map<LocalDate, List<ChildResult>> sessions = dates.isEmpty() ? Map.of()
                : results.findChildResultsOnDates(childId, dates.getContent()).stream()
                        .map(record -> new ChildResult(record.getId(), record.getPerformedOn(), record.getCompletedAt(),
                                config(record), studentResult(record)))
                        .collect(Collectors.groupingBy(ChildResult::performedOn));
        return dates.map(date -> new ChildTrainingDay(date, sessions.getOrDefault(date, List.of())));
    }

    private static void requirePage(int page, int pageSize) {
        if (page < 0 || page > Integer.MAX_VALUE / pageSize) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
    }

    private static PageRequest historyPage(int page) {
        return PageRequest.of(page, HISTORY_PAGE_SIZE,
                Sort.by(Sort.Order.desc("performedOn"), Sort.Order.desc("completedAt"), Sort.Order.desc("id")));
    }

    private static Config config(IntervalRecord record) {
        return new Config(record.getDistanceM(), STROKES.get(record.getStroke()), record.getTargetIntervalMs(),
                record.getRepetitions());
    }

    private StudentResult studentResult(IntervalRecord record) {
        List<RoundResult> rounds = jsonMapper.readValue(record.getRoundsJson(), ROUND_RESULTS);
        long total = 0;
        int completed = 0;
        for (RoundResult round : rounds) {
            if (round.elapsedMs() != null) {
                total += round.elapsedMs();
                completed++;
            }
        }
        return new StudentResult(Long.toString(record.getChildId()), record.getChildName(), rounds,
                completed == 0 ? null : total / completed);
    }

    private LocalDate validate(SaveCommand command) {
        if (command == null || command.clientSessionId() == null || command.clientSessionId().length() != 36) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        try {
            if (!UUID.fromString(command.clientSessionId()).toString().equals(command.clientSessionId())) {
                throw new SwimRecordValidationException(INVALID_INPUT);
            }
        } catch (IllegalArgumentException exception) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        Config config = command.config();
        if (config == null || !IntervalRecord.supportsDistance(config.distance())
                || config.stroke() == null || !STROKES.containsValue(config.stroke())
                || config.interval() < 1000 || config.interval() > 3_599_000 || config.interval() % 1000 != 0
                || config.repetitions() < 1 || config.repetitions() > 20
                || command.students() == null || command.students().isEmpty() || command.students().size() > 1000
                || command.completedAt() < MIN_TIMESTAMP || command.completedAt() > clock.millis() + 300_000) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        long earliestStart = command.completedAt();
        Set<String> ids = new HashSet<>();
        for (StudentCommand student : command.students()) {
            if (student == null || !validChildId(student.id()) || !ids.add(student.id())
                    || student.records() == null || student.records().size() != config.repetitions()) {
                throw new SwimRecordValidationException(INVALID_INPUT);
            }
            long previousTime = MIN_TIMESTAMP;
            for (RoundCommand record : student.records()) {
                if (record == null || record.status() == null) {
                    throw new SwimRecordValidationException(INVALID_INPUT);
                }
                switch (record.status()) {
                    case "dns" -> {
                        if (record.start() != null || record.finish() != null) {
                            throw new SwimRecordValidationException(INVALID_INPUT);
                        }
                    }
                    case "complete", "dnf" -> {
                        if (record.start() == null || record.start() < previousTime
                                || record.start() > command.completedAt()
                                || ("complete".equals(record.status())
                                ? record.finish() == null || record.finish() < record.start()
                                    || record.finish() > command.completedAt()
                                : record.finish() != null)) {
                            throw new SwimRecordValidationException(INVALID_INPUT);
                        }
                        earliestStart = Math.min(earliestStart, record.start());
                        previousTime = record.finish() == null ? record.start() : record.finish();
                    }
                    default -> throw new SwimRecordValidationException(INVALID_INPUT);
                }
            }
        }
        return Instant.ofEpochMilli(earliestStart).atZone(BUSINESS_ZONE).toLocalDate();
    }

    private static boolean validChildId(String id) {
        if (id == null || id.isEmpty() || id.length() > 19) return false;
        try {
            long value = Long.parseLong(id);
            return value > 0 && Long.toString(value).equals(id);
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    private static IntervalStroke strokeCode(String label) {
        return STROKES.entrySet().stream().filter(entry -> entry.getValue().equals(label))
                .map(Map.Entry::getKey).findFirst().orElseThrow();
    }

    private String payloadHash(SaveCommand command) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(jsonMapper.writeValueAsString(command).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private void requireStaff(long actorId) {
        users.findById(actorId)
                .filter(user -> user.getStatus() == UserStatus.ACTIVE)
                .filter(user -> user.getRole() == UserRole.ADMIN || user.getRole() == UserRole.COACH)
                .orElseThrow(() -> new AccessDeniedException("interval results access denied"));
    }

    private static <T> List<T> immutable(List<T> values) {
        return values == null ? null : Collections.unmodifiableList(new ArrayList<>(values));
    }

    public record SaveCommand(String clientSessionId, long completedAt, Config config, List<StudentCommand> students) {
        public SaveCommand { students = immutable(students); }
        @Override public String toString() { return "IntervalSaveCommand{records=[REDACTED]}"; }
    }

    public record Config(int distance, String stroke, int interval, int repetitions) {}

    public record StudentCommand(String id, List<RoundCommand> records) {
        public StudentCommand { records = immutable(records); }
        @Override public String toString() { return "IntervalStudentCommand{student=[REDACTED]}"; }
    }

    public record RoundCommand(String status, Long start, Long finish) {}

    public record Summary(long id, LocalDate performedOn, Instant completedAt, Config config, int studentCount) {}

    public record Detail(long id, LocalDate performedOn, Instant completedAt, Config config, List<StudentResult> students) {
        public Detail { students = List.copyOf(students); }
        @Override public String toString() { return "IntervalDetail{students=[REDACTED]}"; }
    }

    public record StudentResult(String id, String name, List<RoundResult> records, Long averageMs) {
        public StudentResult { records = List.copyOf(records); }
        @Override public String toString() { return "IntervalStudentResult{student=[REDACTED]}"; }
    }

    public record RoundResult(String status, Long start, Long finish, Long elapsedMs) {}

    public record ChildTrainingDay(LocalDate performedOn, List<ChildResult> sessions) {
        public ChildTrainingDay { sessions = List.copyOf(sessions); }
        @Override public String toString() { return "IntervalChildTrainingDay{sessions=[REDACTED]}"; }
    }

    public record ChildResult(long id, LocalDate performedOn, Instant completedAt, Config config, StudentResult student) {
        @Override public String toString() { return "IntervalChildResult{student=[REDACTED]}"; }
    }
}
