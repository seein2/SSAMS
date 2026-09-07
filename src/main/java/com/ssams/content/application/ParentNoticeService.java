package com.ssams.content.application;

import com.ssams.child.application.ParentChildDashboard;
import com.ssams.child.application.ParentChildDashboardService;
import com.ssams.content.domain.Notice;
import com.ssams.content.repository.NoticeRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static com.ssams.content.application.NoticeValidationException.Reason.INVALID_PAGE;

@Service
@Transactional(readOnly = true)
public class ParentNoticeService {

    static final int PAGE_SIZE = 10;
    private static final int MAX_PAGE = Integer.MAX_VALUE / PAGE_SIZE;
    private static final Sort PUBLISHED_ORDER = Sort.by(
            Sort.Order.desc("createdAt"),
            Sort.Order.desc("id")
    );

    private final ParentChildDashboardService dashboardService;
    private final NoticeRepository noticeRepository;

    public ParentNoticeService(
            ParentChildDashboardService dashboardService,
            NoticeRepository noticeRepository
    ) {
        this.dashboardService = dashboardService;
        this.noticeRepository = noticeRepository;
    }

    public ParentNoticePage findPage(long parentId, long childId, int page) {
        requirePage(page);
        ParentChildDashboard dashboard = dashboardService.findDashboard(parentId, childId);
        Page<ParentSummary> notices = noticeRepository.findVisibleToChild(
                        childId,
                        PageRequest.of(page, PAGE_SIZE, PUBLISHED_ORDER)
                )
                .map(ParentNoticeService::summary);
        return new ParentNoticePage(dashboard, notices);
    }

    public ParentDetail findDetail(long parentId, long childId, long noticeId) {
        ParentChildDashboard dashboard = dashboardService.findDashboard(parentId, childId);
        Notice notice = noticeRepository.findVisibleById(noticeId, childId)
                .orElseThrow(NoticeNotFoundException::new);
        return new ParentDetail(dashboard, detail(notice));
    }

    public Optional<LatestNotice> findLatest(long parentId, long childId) {
        dashboardService.findDashboard(parentId, childId);
        return noticeRepository.findVisibleToChild(
                        childId,
                        PageRequest.of(0, 1, PUBLISHED_ORDER)
                )
                .stream()
                .findFirst()
                .map(notice -> new LatestNotice(
                        notice.getId(),
                        notice.getTitle(),
                        notice.getCreatedAt(),
                        notice.getImageCount()
                ));
    }

    private static ParentSummary summary(Notice notice) {
        return new ParentSummary(
                notice.getId(),
                notice.getTitle(),
                notice.getBody(),
                notice.getCreatedAt(),
                notice.getUpdatedAt(),
                notice.getImageCount()
        );
    }

    private static NoticeDetail detail(Notice notice) {
        return new NoticeDetail(
                notice.getId(),
                notice.getTitle(),
                notice.getBody(),
                notice.getCreatedAt(),
                notice.getUpdatedAt(),
                NoticeImageService.summaries(notice)
        );
    }

    private static void requirePage(int page) {
        if (page < 0 || page > MAX_PAGE) {
            throw new NoticeValidationException(INVALID_PAGE);
        }
    }

    public record ParentNoticePage(
            ParentChildDashboard dashboard,
            Page<ParentSummary> notices
    ) {
        @Override
        public String toString() {
            return "ParentNoticePage{dashboard=[REDACTED], notices=[REDACTED]}";
        }
    }

    public record ParentDetail(
            ParentChildDashboard dashboard,
            NoticeDetail notice
    ) {
        @Override
        public String toString() {
            return "ParentDetail{dashboard=[REDACTED], notice=[REDACTED]}";
        }
    }

    public record ParentSummary(
            long id,
            String title,
            String body,
            Instant createdAt,
            Instant updatedAt,
            int imageCount
    ) {
        public boolean modified() {
            return !createdAt.equals(updatedAt);
        }

        @Override
        public String toString() {
            return "ParentSummary{id=" + id + ", content=[REDACTED]}";
        }
    }

    public record NoticeDetail(
            long id,
            String title,
            String body,
            Instant createdAt,
            Instant updatedAt,
            List<NoticeImageService.ImageSummary> images
    ) {
        public boolean modified() {
            return !createdAt.equals(updatedAt);
        }

        @Override
        public String toString() {
            return "NoticeDetail{id=" + id + ", content=[REDACTED]}";
        }
    }

    public record LatestNotice(long id, String title, Instant createdAt, int imageCount) {
        @Override
        public String toString() {
            return "LatestNotice{id=" + id + ", title=[REDACTED]}";
        }
    }
}
