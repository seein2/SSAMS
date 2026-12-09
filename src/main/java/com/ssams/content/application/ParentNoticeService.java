package com.ssams.content.application;

import com.ssams.child.application.ParentChildDashboard;
import com.ssams.child.application.ParentChildDashboardService;
import com.ssams.content.domain.Notice;
import com.ssams.content.repository.NoticeRepository;
import com.ssams.content.repository.ParentNoticeReadRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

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
    private final ParentNoticeReadRepository noticeReads;

    public ParentNoticeService(
            ParentChildDashboardService dashboardService,
            NoticeRepository noticeRepository,
            ParentNoticeReadRepository noticeReads
    ) {
        this.dashboardService = dashboardService;
        this.noticeRepository = noticeRepository;
        this.noticeReads = noticeReads;
    }

    public ParentNoticePage findPage(long parentId, long childId, int page) {
        requirePage(page);
        ParentChildDashboard dashboard = dashboardService.findDashboard(parentId, childId);
        Page<Notice> notices = noticeRepository.findVisibleToChild(
                childId, PageRequest.of(page, PAGE_SIZE, PUBLISHED_ORDER));
        List<Long> trackedIds = notices.stream().filter(Notice::showsAsNew).map(Notice::getId).toList();
        Set<Long> readIds = noticeReads.findReadNoticeIds(parentId, trackedIds);
        return new ParentNoticePage(dashboard,
                notices.map(notice -> summary(notice, notice.showsAsNew() && !readIds.contains(notice.getId()))));
    }

    public ParentDetail findDetail(long parentId, long childId, long noticeId) {
        return loadDetail(parentId, childId, noticeId, false);
    }

    @Transactional
    public ParentDetail openDetail(long parentId, long childId, long noticeId) {
        return loadDetail(parentId, childId, noticeId, true);
    }

    private ParentDetail loadDetail(long parentId, long childId, long noticeId, boolean markRead) {
        ParentChildDashboard dashboard = dashboardService.findDashboard(parentId, childId);
        Notice notice = noticeRepository.findVisibleById(noticeId, childId)
                .orElseThrow(NoticeNotFoundException::new);
        ParentDetail result = new ParentDetail(dashboard, detail(notice));
        if (markRead && notice.showsAsNew()) {
            noticeReads.markRead(parentId, noticeId);
        }
        return result;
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
                        notice.getImageCount(),
                        notice.showsAsNew() && noticeReads.findReadNoticeIds(parentId, List.of(notice.getId())).isEmpty()
                ));
    }

    private static ParentSummary summary(Notice notice, boolean unread) {
        return new ParentSummary(
                notice.getId(),
                notice.getTitle(),
                notice.getBody(),
                notice.getCreatedAt(),
                notice.getUpdatedAt(),
                notice.getImageCount(),
                unread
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
            int imageCount,
            boolean unread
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

    public record LatestNotice(long id, String title, Instant createdAt, int imageCount, boolean unread) {
        @Override
        public String toString() {
            return "LatestNotice{id=" + id + ", title=[REDACTED]}";
        }
    }
}
