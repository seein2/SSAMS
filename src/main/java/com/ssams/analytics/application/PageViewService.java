package com.ssams.analytics.application;

import com.ssams.account.repository.AppUserRepository;
import com.ssams.analytics.repository.PageViewRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

@Service
public class PageViewService {

    private static final Duration VISIT_TIMEOUT = Duration.ofMinutes(30);

    private final AppUserRepository users;
    private final PageViewRepository pageViews;
    private final Clock clock;

    public PageViewService(AppUserRepository users, PageViewRepository pageViews, Clock clock) {
        this.users = users;
        this.pageViews = pageViews;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void recordPageView(long userId, String screenCode) {
        // 첫 조회가 저장될 때까지 같은 계정의 다른 요청을 기다리게 한다.
        if (users.findByIdForUpdate(userId).isEmpty()) {
            return;
        }

        LocalDateTime viewedAt = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)
                .truncatedTo(ChronoUnit.MICROS);
        long visitNo = pageViews.findLatestVisitActivity(userId)
                .map(activity -> viewedAt.isBefore(activity.viewedAt().plus(VISIT_TIMEOUT))
                        ? activity.visitNo()
                        : activity.visitNo() + 1)
                .orElse(1L);

        pageViews.insert(userId, visitNo, screenCode, viewedAt);
    }
}
