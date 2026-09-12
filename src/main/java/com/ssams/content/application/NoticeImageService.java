package com.ssams.content.application;

import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.application.ChildDashboardNotFoundException;
import com.ssams.child.application.ParentChildDashboardService;
import com.ssams.child.application.UnavailableParentAccountException;
import com.ssams.content.domain.Notice;
import com.ssams.content.domain.NoticeImage;
import com.ssams.content.repository.NoticeImageDeletionRepository;
import com.ssams.content.repository.NoticeRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.ssams.content.application.NoticeValidationException.Reason.INVALID_IMAGES;

@Service
public class NoticeImageService {

    private static final Logger log = LoggerFactory.getLogger(NoticeImageService.class);
    private final NoticeImageStorage storage;
    private final NoticeImageCleanup cleanup;
    private final NoticeImageDeletionRepository deletionRepository;
    private final NoticeRepository noticeRepository;
    private final AppUserRepository userRepository;
    private final ParentChildDashboardService dashboardService;

    public NoticeImageService(
            NoticeImageStorage storage, NoticeImageCleanup cleanup,
            NoticeImageDeletionRepository deletionRepository, NoticeRepository noticeRepository,
            AppUserRepository userRepository, ParentChildDashboardService dashboardService
    ) {
        this.storage = storage;
        this.cleanup = cleanup;
        this.deletionRepository = deletionRepository;
        this.noticeRepository = noticeRepository;
        this.userRepository = userRepository;
        this.dashboardService = dashboardService;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void replace(Notice notice, NoticeImageCommand command) {
        if (command == null) throw new NoticeValidationException(INVALID_IMAGES);
        if (command.uploads().isEmpty() && command.order() == null) return;

        List<NoticeImage> existing = notice.getImages();
        Map<String, NoticeImage> existingByToken = new HashMap<>();
        existing.forEach(image -> existingByToken.put("existing:" + image.getId(), image));
        List<String> order = command.order();
        if (order == null) {
            order = new ArrayList<>(existing.stream().map(image -> "existing:" + image.getId()).toList());
            for (int index = 0; index < command.uploads().size(); index++) order.add("new:" + index);
        }
        validateOrder(order, existingByToken, command.uploads().size());

        // 모든 이미지의 디코딩을 마친 뒤에만 파일을 기록한다.
        var prepared = storage.prepare(command.uploads());
        List<String> finalOrder = List.copyOf(order);
        List<String> createdKeys = new ArrayList<>();
        List<String> removedKeys = existing.stream()
                .filter(image -> !commandContains(finalOrder, image))
                .map(NoticeImage::getStorageKey).toList();
        trackFiles(createdKeys, removedKeys);

        List<NoticeImage> replacements = new ArrayList<>();
        for (String token : finalOrder) {
            NoticeImage retained = existingByToken.get(token);
            if (retained != null) {
                replacements.add(retained.atPosition(replacements.size()));
            } else {
                int index = Integer.parseInt(token.substring(4));
                var image = prepared.get(index);
                String key = storage.store(image, createdKeys::add);
                replacements.add(NoticeImage.create(key, image.format(), image.bytes().length,
                        image.width(), image.height(), replacements.size()));
            }
        }
        notice.replaceImages(replacements);
        removedKeys.forEach(deletionRepository::enqueue);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void deleteAll(Notice notice) {
        List<String> keys = notice.getImages().stream().map(NoticeImage::getStorageKey).toList();
        if (keys.isEmpty()) return;
        keys.forEach(deletionRepository::enqueue);
        trackFiles(List.of(), keys);
    }

    @Transactional(readOnly = true)
    public ImageFile read(Long actorId, Long childId, long noticeId, String imageId) {
        if (actorId == null || actorId <= 0 || noticeId <= 0
                || imageId == null || !imageId.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")) {
            throw new NoticeNotFoundException();
        }
        Notice notice;
        if (userRepository.existsByIdAndRoleAndStatus(actorId, UserRole.ADMIN, UserStatus.ACTIVE)
                || userRepository.existsByIdAndRoleAndStatus(actorId, UserRole.COACH, UserStatus.ACTIVE)) {
            notice = noticeRepository.findById(noticeId).orElseThrow(NoticeNotFoundException::new);
        } else {
            if (childId == null || childId <= 0) throw new NoticeNotFoundException();
            try {
                dashboardService.findDashboard(actorId, childId);
            } catch (UnavailableParentAccountException | ChildDashboardNotFoundException exception) {
                throw new NoticeNotFoundException();
            }
            notice = noticeRepository.findVisibleById(noticeId, childId)
                    .orElseThrow(NoticeNotFoundException::new);
        }
        NoticeImage image = notice.getImages().stream().filter(candidate -> candidate.getId().equals(imageId))
                .findFirst().orElseThrow(NoticeNotFoundException::new);
        return new ImageFile(storage.read(image.getStorageKey()), image.getFormat());
    }

    public void retryPendingDeletions() {
        cleanup.retryPendingDeletions();
    }

    public static List<ImageSummary> summaries(Notice notice) {
        return notice.getImages().stream().map(image -> new ImageSummary(
                image.getId(), image.getWidth(), image.getHeight()
        )).toList();
    }

    private static boolean commandContains(List<String> order, NoticeImage image) {
        return order.contains("existing:" + image.getId());
    }

    private static void validateOrder(List<String> order, Map<String, NoticeImage> existing, int uploadCount) {
        if (uploadCount > 5 || order.size() > 5) throw new NoticeValidationException(INVALID_IMAGES);
        Set<String> seen = new HashSet<>();
        Set<Integer> newIndices = new HashSet<>();
        for (String token : order) {
            if (token == null || !seen.add(token)) throw new NoticeValidationException(INVALID_IMAGES);
            if (existing.containsKey(token)) continue;
            if (!token.matches("new:[0-4]")) throw new NoticeValidationException(INVALID_IMAGES);
            int index = Integer.parseInt(token.substring(4));
            if (index >= uploadCount) throw new NoticeValidationException(INVALID_IMAGES);
            newIndices.add(index);
        }
        if (newIndices.size() != uploadCount) throw new NoticeValidationException(INVALID_IMAGES);
    }

    private void trackFiles(List<String> createdKeys, List<String> removedKeys) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                if (removedKeys.isEmpty()) return;
                try {
                    cleanup.deleteCommittedFiles(removedKeys);
                } catch (RuntimeException exception) {
                    log.warn("Committed notice image deletion remains queued");
                }
            }

            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_ROLLED_BACK || createdKeys.isEmpty()) return;
                try {
                    cleanup.discardRolledBackFiles(createdKeys);
                } catch (RuntimeException exception) {
                    log.error("Notice image rollback cleanup could not finish");
                }
            }
        });
    }

    public record ImageSummary(String id, int width, int height) { }

    public record ImageFile(byte[] bytes, String format) {
        @Override
        public String toString() { return "ImageFile{content=[REDACTED]}"; }
    }
}
