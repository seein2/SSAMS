package com.ssams.analytics.application;

import com.ssams.analytics.repository.PageViewRepository;
import com.ssams.analytics.repository.PageViewRepository.ParentScreenViews;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class PageViewReportService {

    public static final ZoneId REPORT_ZONE = ZoneId.of("Asia/Seoul");

    private final PageViewRepository pageViews;

    public PageViewReportService(PageViewRepository pageViews) {
        this.pageViews = pageViews;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report report(LocalDate date) {
        LocalDateTime from = utcStartOfDay(date);
        LocalDateTime until = utcStartOfDay(date.plusDays(1));
        var screensByParent = pageViews.findParentScreenViews(from, until).stream()
                .collect(Collectors.groupingBy(ParentScreenViews::userId));
        List<ParentActivity> parents = pageViews.findParentVisits(from, until).stream()
                .map(parent -> new ParentActivity(parent.name(), parent.visits(),
                        screensByParent.getOrDefault(parent.userId(), List.of())))
                .toList();
        long visitedAccounts = parents.stream().filter(parent -> parent.visits() > 0).count();
        return new Report(visitedAccounts, parents);
    }

    private static LocalDateTime utcStartOfDay(LocalDate date) {
        return date.atStartOfDay(REPORT_ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    public record Report(long visitedAccounts, List<ParentActivity> parents) {
        public int totalAccounts() {
            return parents.size();
        }
    }

    public record ParentActivity(String name, long visits, List<ParentScreenViews> screens) {
    }
}
