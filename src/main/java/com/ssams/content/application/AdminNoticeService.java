package com.ssams.content.application;

import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.application.ChildScheduleOption;
import com.ssams.child.application.ChildScheduleSelectionService;
import com.ssams.child.domain.ChildStatus;
import com.ssams.content.domain.Notice;
import com.ssams.content.repository.NoticeRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.ssams.content.application.NoticeValidationException.Reason.EXPANSION_CONFIRMATION_REQUIRED;
import static com.ssams.content.application.NoticeValidationException.Reason.INVALID_NOTICE;
import static com.ssams.content.application.NoticeValidationException.Reason.INVALID_PAGE;
import static com.ssams.content.application.NoticeValidationException.Reason.INVALID_TARGETS;
import static com.ssams.content.application.NoticeValidationException.Reason.STALE_NOTICE;

@Service
@Transactional(readOnly = true)
public class AdminNoticeService {

    static final int PAGE_SIZE = 10;
    private static final int MAX_PAGE = Integer.MAX_VALUE / PAGE_SIZE;

    private final NoticeRepository noticeRepository;
    private final ChildScheduleSelectionService childSelectionService;
    private final AppUserRepository userRepository;
    private final NoticeImageService imageService;
    private final ApplicationEventPublisher events;

    public AdminNoticeService(
            NoticeRepository noticeRepository,
            ChildScheduleSelectionService childSelectionService,
            AppUserRepository userRepository,
            NoticeImageService imageService,
            ApplicationEventPublisher events
    ) {
        this.noticeRepository = noticeRepository;
        this.childSelectionService = childSelectionService;
        this.userRepository = userRepository;
        this.imageService = imageService;
        this.events = events;
    }

    public Page<AdminSummary> findAll(int page) {
        requirePage(page);
        Page<Notice> notices = noticeRepository.findAll(PageRequest.of(
                page,
                PAGE_SIZE,
                Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.desc("id"))
        ));
        Map<Long, Long> targetCounts = targetCounts(notices.getContent());
        return notices.map(notice -> new AdminSummary(
                notice.getId(),
                notice.getTitle(),
                notice.getBody(),
                notice.getAudience(),
                targetCounts.getOrDefault(notice.getId(), 0L),
                notice.getCreatedAt(),
                notice.getUpdatedAt(),
                notice.getImageCount()
        ));
    }

    public AdminDetail find(long noticeId) {
        Notice notice = noticeRepository.findByIdWithTargets(noticeId)
                .orElseThrow(NoticeNotFoundException::new);
        return detail(notice);
    }

    public List<TargetOption> findActiveTargetOptions() {
        return childSelectionService.findActiveChildren().stream()
                .map(AdminNoticeService::targetOption)
                .toList();
    }

    @Transactional
    public long create(long actorId, NoticeCommand command) {
        return create(actorId, command, NoticeImageCommand.unchanged());
    }

    @Transactional
    public long create(long actorId, NoticeCommand command, NoticeImageCommand images) {
        requireActiveAdmin(actorId);
        ValidatedCommand input = validate(command);
        requireCreatableTargets(input);
        try {
            Notice notice = Notice.publish(
                    input.title(),
                    input.body(),
                    input.audience(),
                    input.targetChildIds()
            );
            imageService.replace(notice, images);
            long noticeId = noticeRepository.saveAndFlush(notice).getId();
            events.publishEvent(new NoticePublished(noticeId));
            return noticeId;
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new NoticeValidationException(INVALID_NOTICE);
        }
    }

    @Transactional
    public void update(
            long actorId,
            long noticeId,
            Long expectedVersion,
            NoticeCommand command
    ) {
        update(actorId, noticeId, expectedVersion, command, NoticeImageCommand.unchanged());
    }

    @Transactional
    public void update(
            long actorId, long noticeId, Long expectedVersion,
            NoticeCommand command, NoticeImageCommand images
    ) {
        requireActiveAdmin(actorId);
        requireVersion(expectedVersion);
        ValidatedCommand input = validate(command);
        Notice notice = lockCurrent(noticeId, expectedVersion);
        Set<Long> existingTargets = notice.getTargetChildIds();
        requireUpdatableTargets(existingTargets, input);
        requireExpansionConfirmation(notice, existingTargets, input);
        try {
            notice.revise(
                    input.title(),
                    input.body(),
                    input.audience(),
                    input.targetChildIds()
            );
            imageService.replace(notice, images);
            noticeRepository.flush();
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new NoticeValidationException(INVALID_NOTICE);
        }
    }

    @Transactional
    public void delete(long actorId, long noticeId, Long expectedVersion) {
        requireActiveAdmin(actorId);
        requireVersion(expectedVersion);
        Notice notice = lockCurrent(noticeId, expectedVersion);
        imageService.deleteAll(notice);
        noticeRepository.delete(notice);
        noticeRepository.flush();
    }

    private void requireActiveAdmin(long actorId) {
        if (actorId <= 0 || !userRepository.existsByIdAndRoleAndStatus(
                actorId,
                UserRole.ADMIN,
                UserStatus.ACTIVE
        )) {
            throw new AccessDeniedException("notice management access denied");
        }
    }

    private Notice lockCurrent(long noticeId, long expectedVersion) {
        Notice notice = noticeRepository.findByIdForUpdate(noticeId)
                .orElseThrow(NoticeNotFoundException::new);
        notice.getTargetChildIds().size();
        if (notice.getVersion() != expectedVersion) {
            throw new NoticeValidationException(STALE_NOTICE);
        }
        return notice;
    }

    private static void requireVersion(Long version) {
        if (version == null || version < 0) {
            throw new NoticeValidationException(INVALID_NOTICE);
        }
    }

    private void requireCreatableTargets(ValidatedCommand input) {
        if (input.audience() == Notice.Audience.ALL) {
            return;
        }
        requireActiveTargets(input.targetChildIds());
    }

    private void requireUpdatableTargets(
            Set<Long> existingTargets,
            ValidatedCommand input
    ) {
        if (input.audience() == Notice.Audience.ALL) {
            return;
        }
        LinkedHashSet<Long> relevantIds = new LinkedHashSet<>(existingTargets);
        relevantIds.addAll(input.targetChildIds());
        Map<Long, ChildScheduleOption> children = lockChildren(relevantIds);
        if (children.size() != relevantIds.size()) {
            throw new NoticeValidationException(INVALID_TARGETS);
        }
        boolean invalidNewTarget = input.targetChildIds().stream()
                .filter(childId -> !existingTargets.contains(childId))
                .map(children::get)
                .anyMatch(child -> child == null || child.status() != ChildStatus.ACTIVE);
        if (invalidNewTarget) {
            throw new NoticeValidationException(INVALID_TARGETS);
        }
    }

    private void requireActiveTargets(Collection<Long> targetChildIds) {
        Map<Long, ChildScheduleOption> children = lockChildren(targetChildIds);
        boolean invalid = children.size() != targetChildIds.size()
                || targetChildIds.stream()
                .map(children::get)
                .anyMatch(child -> child == null || child.status() != ChildStatus.ACTIVE);
        if (invalid) {
            throw new NoticeValidationException(INVALID_TARGETS);
        }
    }

    private Map<Long, ChildScheduleOption> lockChildren(Collection<Long> childIds) {
        if (childIds.isEmpty()) {
            return Map.of();
        }
        return childSelectionService.findChildrenByIdForUpdate(
                childIds.stream().sorted().toList()
        );
    }

    private static void requireExpansionConfirmation(
            Notice notice,
            Set<Long> existingTargets,
            ValidatedCommand input
    ) {
        boolean expandsToAll = notice.getAudience() == Notice.Audience.SELECTED_CHILDREN
                && input.audience() == Notice.Audience.ALL;
        boolean addsTarget = notice.getAudience() == Notice.Audience.SELECTED_CHILDREN
                && input.audience() == Notice.Audience.SELECTED_CHILDREN
                && input.targetChildIds().stream().anyMatch(id -> !existingTargets.contains(id));
        if ((expandsToAll || addsTarget) && !input.expansionConfirmed()) {
            throw new NoticeValidationException(EXPANSION_CONFIRMATION_REQUIRED);
        }
    }

    private static ValidatedCommand validate(NoticeCommand command) {
        if (command == null
                || command.audience() == null
                || command.targetChildIds() == null) {
            throw new NoticeValidationException(INVALID_NOTICE);
        }
        String title = command.title() == null ? null : command.title().strip();
        String body = command.body();
        if (title == null || title.isEmpty() || title.length() > 100
                || body != null && body.length() > 10_000) {
            throw new NoticeValidationException(INVALID_NOTICE);
        }
        List<Long> targetIds = requireDistinctTargetIds(command.targetChildIds());
        if (command.audience() == Notice.Audience.ALL && !targetIds.isEmpty()
                || command.audience() == Notice.Audience.SELECTED_CHILDREN
                && targetIds.isEmpty()) {
            throw new NoticeValidationException(INVALID_TARGETS);
        }
        return new ValidatedCommand(
                title,
                body == null || body.isBlank() ? null : body,
                command.audience(),
                targetIds,
                command.expansionConfirmed()
        );
    }

    private static List<Long> requireDistinctTargetIds(List<Long> childIds) {
        LinkedHashSet<Long> distinct = new LinkedHashSet<>();
        for (Long childId : childIds) {
            if (childId == null || childId <= 0 || !distinct.add(childId)) {
                throw new NoticeValidationException(INVALID_TARGETS);
            }
        }
        return List.copyOf(childIds);
    }

    private Map<Long, Long> targetCounts(List<Notice> notices) {
        if (notices.isEmpty()) {
            return Map.of();
        }
        List<Long> noticeIds = notices.stream().map(Notice::getId).toList();
        return noticeRepository.countTargetsByNoticeIds(noticeIds).stream()
                .collect(Collectors.toMap(
                        NoticeRepository.TargetCount::getNoticeId,
                        NoticeRepository.TargetCount::getTargetCount
                ));
    }

    private AdminDetail detail(Notice notice) {
        Map<Long, ChildScheduleOption> children = childSelectionService.findChildrenById(
                notice.getTargetChildIds()
        );
        List<TargetOption> targets = notice.getTargetChildIds().stream()
                .map(childId -> {
                    ChildScheduleOption child = children.get(childId);
                    return child == null
                            ? new TargetOption(childId, "-", ChildStatus.INACTIVE)
                            : targetOption(child);
                })
                .sorted(Comparator.comparing(TargetOption::childName)
                        .thenComparingLong(TargetOption::childId))
                .toList();
        return new AdminDetail(
                notice.getId(),
                notice.getTitle(),
                notice.getBody(),
                notice.getAudience(),
                targets,
                notice.getCreatedAt(),
                notice.getUpdatedAt(),
                notice.getVersion(),
                NoticeImageService.summaries(notice)
        );
    }

    private static TargetOption targetOption(ChildScheduleOption child) {
        return new TargetOption(child.id(), child.name(), child.status());
    }

    private static void requirePage(int page) {
        if (page < 0 || page > MAX_PAGE) {
            throw new NoticeValidationException(INVALID_PAGE);
        }
    }

    private record ValidatedCommand(
            String title,
            String body,
            Notice.Audience audience,
            List<Long> targetChildIds,
            boolean expansionConfirmed
    ) {
    }

    public record NoticePublished(long noticeId) {
    }

    public record AdminSummary(
            long id,
            String title,
            String body,
            Notice.Audience audience,
            long targetCount,
            Instant createdAt,
            Instant updatedAt,
            int imageCount
    ) {
        @Override
        public String toString() {
            return "AdminSummary{id=" + id + ", content=[REDACTED], audience=" + audience
                    + ", targetCount=" + targetCount + '}';
        }
    }

    public record AdminDetail(
            long id,
            String title,
            String body,
            Notice.Audience audience,
            List<TargetOption> selectedTargets,
            Instant createdAt,
            Instant updatedAt,
            long version,
            List<NoticeImageService.ImageSummary> images
    ) {
        public AdminDetail {
            selectedTargets = List.copyOf(selectedTargets);
            images = List.copyOf(images);
        }

        @Override
        public String toString() {
            return "AdminDetail{id=" + id + ", content=[REDACTED], audience=" + audience
                    + ", targets=[REDACTED], version=" + version + '}';
        }
    }

    public record TargetOption(long childId, String childName, ChildStatus childStatus) {
        @Override
        public String toString() {
            return "TargetOption{childId=[REDACTED], childName=[REDACTED], childStatus="
                    + childStatus + '}';
        }
    }
}
