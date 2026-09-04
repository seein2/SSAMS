package com.ssams.swim.application;

import com.ssams.child.application.ParentChildDashboard;
import com.ssams.child.application.ParentChildDashboardService;
import com.ssams.swim.domain.IntervalStroke;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import com.ssams.swim.repository.IntervalRecordRepository;
import com.ssams.swim.repository.SwimRecordRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static com.ssams.swim.application.SwimRecordValidationException.Reason.INVALID_INPUT;

@Service
@Transactional(readOnly = true)
public class ParentRecordService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");
    private static final int HISTORY_PAGE_SIZE = 25;
    private static final int MAX_HISTORY_PAGE = Integer.MAX_VALUE / HISTORY_PAGE_SIZE;

    private final ParentChildDashboardService dashboardService;
    private final SwimRecordRepository mainRepository;
    private final IntervalRecordRepository intervalRepository;
    private final Clock clock;

    public ParentRecordService(ParentChildDashboardService dashboardService,
                               SwimRecordRepository mainRepository,
                               IntervalRecordRepository intervalRepository,
                               Clock clock) {
        this.dashboardService = dashboardService;
        this.mainRepository = mainRepository;
        this.intervalRepository = intervalRepository;
        this.clock = clock;
    }

    public MainRecords findMain(long parentId, long childId, SwimStroke stroke, int distanceM, int page) {
        ParentChildDashboard dashboard = dashboardService.findDashboard(parentId, childId);
        if (stroke == null || !SwimRecord.supportsDistance(distanceM) || !validPage(page)) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        MainGraph mainGraph = loadMainGraph(dashboard, childId, stroke, distanceM);
        Integer personalBest = mainRepository.findPersonalBest(childId, stroke, distanceM);
        Page<MainEntry> history = mainRepository.findChildHistory(childId, stroke, distanceM,
                        PageRequest.of(page, HISTORY_PAGE_SIZE,
                                Sort.by(Sort.Order.desc("measuredOn"), Sort.Order.desc("id"))))
                .map(ParentRecordService::mainEntry);
        return new MainRecords(mainGraph.dashboard(), mainGraph.today(), mainGraph.graphFrom(),
                mainGraph.stroke(), mainGraph.distanceM(), personalBest, mainGraph.graph(), history);
    }

    public MainGraph findMainGraph(long parentId, long childId, SwimStroke stroke, int distanceM) {
        ParentChildDashboard dashboard = dashboardService.findDashboard(parentId, childId);
        if (stroke == null || !SwimRecord.supportsDistance(distanceM)) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        return loadMainGraph(dashboard, childId, stroke, distanceM);
    }

    public IntervalRecords findIntervals(long parentId, long childId, int page) {
        ParentChildDashboard dashboard = dashboardService.findDashboard(parentId, childId);
        if (!validPage(page)) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        Page<IntervalEntry> history = intervalRepository.findChildHistory(childId,
                        PageRequest.of(page, HISTORY_PAGE_SIZE,
                                Sort.by(Sort.Order.desc("performedOn"), Sort.Order.desc("id"))))
                .map(record -> new IntervalEntry(record.getPerformedOn(), record.getStroke(),
                        record.getDistanceM(), record.getTargetIntervalMs(), record.getPlannedRepetitions()));
        return new IntervalRecords(dashboard, history);
    }

    private static MainEntry mainEntry(SwimRecord record) {
        return new MainEntry(record.getMeasuredOn(), record.getElapsedMs());
    }

    private MainGraph loadMainGraph(ParentChildDashboard dashboard, long childId,
                                    SwimStroke stroke, int distanceM) {
        LocalDate today = LocalDate.now(clock.withZone(BUSINESS_ZONE));
        LocalDate graphFrom = today.minusMonths(3);
        List<MainEntry> graph = mainRepository.findChildGraph(
                        childId, stroke, distanceM, graphFrom, today)
                .stream()
                .map(ParentRecordService::mainEntry)
                .toList();
        return new MainGraph(dashboard, today, graphFrom, stroke, distanceM, graph);
    }

    private static boolean validPage(int page) {
        return page >= 0 && page <= MAX_HISTORY_PAGE;
    }

    public record MainEntry(LocalDate measuredOn, int elapsedMs) {
        @Override
        public String toString() {
            return "MainEntry{record=[REDACTED]}";
        }
    }

    public record MainGraph(ParentChildDashboard dashboard, LocalDate today, LocalDate graphFrom,
                            SwimStroke stroke, int distanceM, List<MainEntry> graph) {
        public MainGraph {
            graph = List.copyOf(graph);
        }

        @Override
        public String toString() {
            return "MainGraph{dashboard=[REDACTED], records=[REDACTED]}";
        }
    }

    public record IntervalEntry(LocalDate performedOn, IntervalStroke stroke, int distanceM,
                                int targetIntervalMs, int plannedRepetitions) {
        @Override
        public String toString() {
            return "IntervalEntry{record=[REDACTED]}";
        }
    }

    public record MainRecords(ParentChildDashboard dashboard, LocalDate today, LocalDate graphFrom,
                              SwimStroke stroke, int distanceM, Integer personalBestMs,
                              List<MainEntry> graph, Page<MainEntry> history) {
        public MainRecords {
            graph = List.copyOf(graph);
        }

        @Override
        public String toString() {
            return "MainRecords{dashboard=[REDACTED], records=[REDACTED]}";
        }
    }

    public record IntervalRecords(ParentChildDashboard dashboard, Page<IntervalEntry> history) {
        @Override
        public String toString() {
            return "IntervalRecords{dashboard=[REDACTED], records=[REDACTED]}";
        }
    }
}
