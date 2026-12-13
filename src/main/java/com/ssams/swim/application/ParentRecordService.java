package com.ssams.swim.application;

import com.ssams.child.application.ParentChildDashboard;
import com.ssams.child.application.ParentChildDashboardService;
import com.ssams.swim.application.SwimRecordGraphService.MainEntry;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import com.ssams.swim.repository.SwimRecordRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static com.ssams.swim.application.SwimRecordValidationException.Reason.INVALID_INPUT;

@Service
@Transactional(readOnly = true)
public class ParentRecordService {

    private static final int HISTORY_PAGE_SIZE = 25;
    private static final int MAX_HISTORY_PAGE = Integer.MAX_VALUE / HISTORY_PAGE_SIZE;
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");
    private static final PageRequest RECENT_REGISTRATIONS = PageRequest.of(0, 2);

    private final ParentChildDashboardService dashboardService;
    private final SwimRecordRepository mainRepository;
    private final IntervalRecordService intervalRecords;
    private final SwimRecordGraphService graphs;

    public ParentRecordService(ParentChildDashboardService dashboardService,
                               SwimRecordRepository mainRepository,
                               IntervalRecordService intervalRecords,
                               SwimRecordGraphService graphs) {
        this.dashboardService = dashboardService;
        this.mainRepository = mainRepository;
        this.intervalRecords = intervalRecords;
        this.graphs = graphs;
    }

    public MainRecords findMain(long parentId, long childId, SwimStroke stroke, int distanceM, int page) {
        return findMain(parentId, childId, stroke, distanceM, page, null);
    }

    public MainRecords findMain(long parentId, long childId, SwimStroke stroke, int distanceM, int page,
                                LocalDate measuredOn) {
        ParentChildDashboard dashboard = dashboardService.findDashboard(parentId, childId);
        if (stroke == null || !SwimRecord.supportsDistance(distanceM) || !validPage(page)) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        var graph = graphs.findRecent(childId, stroke, distanceM);
        SelectedMeasurement selected = measuredOn == null ? null : findMeasurement(childId, stroke, distanceM, measuredOn);
        int historyPage = selected == null ? page : Math.toIntExact(mainRepository
                .countByChildIdAndStrokeAndDistanceMAndMeasuredOnGreaterThan(childId, stroke, distanceM, measuredOn)
                / HISTORY_PAGE_SIZE);
        var personalBest = mainRepository.findFirstByChildIdAndStrokeAndDistanceMOrderByElapsedMsAscMeasuredOnAsc(
                childId, stroke, distanceM).orElse(null);
        Page<MainEntry> history = mainRepository.findChildHistory(childId, stroke, distanceM,
                        PageRequest.of(historyPage, HISTORY_PAGE_SIZE,
                                Sort.by(Sort.Order.desc("measuredOn"), Sort.Order.desc("id"))))
                .map(MainEntry::from);
        return new MainRecords(dashboard, graph.through(), graph.from(), stroke, distanceM,
                personalBest == null ? null : personalBest.getElapsedMs(),
                personalBest == null ? null : personalBest.getMeasuredOn(), graph.entries(), history,
                recentRegistrations(childId, graph.through()), selected);
    }

    public HomeRecords findHomeRecords(long parentId, long childId) {
        ParentChildDashboard dashboard = dashboardService.findDashboard(parentId, childId);
        LocalDate today = graphs.today();
        var latest = mainRepository.findFirstByChildIdAndMeasuredOnLessThanEqualOrderByMeasuredOnDescIdDesc(childId, today)
                .orElse(null);
        if (latest == null) {
            return new HomeRecords(dashboard, null, null, null, false, List.of());
        }
        SwimStroke stroke = latest.getStroke();
        int distanceM = latest.getDistanceM();
        var prior = mainRepository.findPreviousMeasurement(childId, stroke, distanceM, latest.getMeasuredOn());
        var previous = prior.map(record -> new MainEntry(record.getMeasuredOn(), record.getElapsedMs())).orElse(null);
        boolean newPersonalBest = prior.isPresent() && latest.getElapsedMs() < prior.get().getBestMs();
        var graph = graphs.findRecent(childId, stroke, distanceM, today).entries();
        return new HomeRecords(dashboard, stroke, distanceM, new SelectedMeasurement(MainEntry.from(latest), previous),
                newPersonalBest, graph.size() < 2 ? List.of() : graph);
    }

    public IntervalRecords findIntervals(long parentId, long childId, int page) {
        ParentChildDashboard dashboard = dashboardService.findDashboard(parentId, childId);
        return new IntervalRecords(dashboard, intervalRecords.findChildHistory(childId, page));
    }

    private List<Registration> recentRegistrations(long childId, LocalDate today) {
        return mainRepository.findRecentRegistrations(childId,
                today.minusDays(6).atStartOfDay(BUSINESS_ZONE).toInstant(),
                today.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant(), RECENT_REGISTRATIONS).stream()
                .map(record -> new Registration(record.getStroke(), record.getDistanceM(), record.getMeasuredOn()))
                .toList();
    }

    private SelectedMeasurement findMeasurement(long childId, SwimStroke stroke, int distanceM, LocalDate measuredOn) {
        var entries = mainRepository.findTop2ByChildIdAndStrokeAndDistanceMAndMeasuredOnLessThanEqualOrderByMeasuredOnDesc(
                childId, stroke, distanceM, measuredOn);
        if (entries.isEmpty() || !entries.getFirst().getMeasuredOn().equals(measuredOn)) {
            return null;
        }
        return new SelectedMeasurement(MainEntry.from(entries.getFirst()),
                entries.size() > 1 ? MainEntry.from(entries.get(1)) : null);
    }

    private static boolean validPage(int page) {
        return page >= 0 && page <= MAX_HISTORY_PAGE;
    }

    public record HomeRecords(ParentChildDashboard dashboard, SwimStroke stroke, Integer distanceM,
                              SelectedMeasurement measurement, boolean newPersonalBest, List<MainEntry> graph) {
        public HomeRecords {
            graph = List.copyOf(graph);
        }

        @Override
        public String toString() {
            return "HomeRecords{dashboard=[REDACTED], records=[REDACTED]}";
        }
    }

    public record MainRecords(ParentChildDashboard dashboard, LocalDate today, LocalDate graphFrom,
                              SwimStroke stroke, int distanceM, Integer personalBestMs, LocalDate personalBestDate,
                              List<MainEntry> graph, Page<MainEntry> history,
                              List<Registration> registrations, SelectedMeasurement selected) {
        public MainRecords {
            graph = List.copyOf(graph);
            registrations = List.copyOf(registrations);
        }

        @Override
        public String toString() {
            return "MainRecords{dashboard=[REDACTED], records=[REDACTED]}";
        }
    }

    public record Registration(SwimStroke stroke, int distanceM, LocalDate measuredOn) {
        @Override
        public String toString() {
            return "Registration{record=[REDACTED]}";
        }
    }

    public record SelectedMeasurement(MainEntry entry, MainEntry previous) {
    }

    public record IntervalRecords(ParentChildDashboard dashboard, Page<IntervalRecordService.ChildTrainingDay> history) {
        @Override
        public String toString() {
            return "IntervalRecords{dashboard=[REDACTED], records=[REDACTED]}";
        }
    }
}
