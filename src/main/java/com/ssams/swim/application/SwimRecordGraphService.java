package com.ssams.swim.application;

import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import com.ssams.swim.repository.SwimRecordRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static com.ssams.swim.application.SwimRecordValidationException.Reason.INVALID_INPUT;

@Service
@Transactional(readOnly = true)
public class SwimRecordGraphService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");

    private final SwimRecordRepository records;
    private final Clock clock;

    public SwimRecordGraphService(SwimRecordRepository records, Clock clock) {
        this.records = records;
        this.clock = clock;
    }

    public RecentGraph findRecent(long childId, SwimStroke stroke, int distanceM) {
        return findRecent(childId, stroke, distanceM, today());
    }

    LocalDate today() {
        return LocalDate.now(clock.withZone(BUSINESS_ZONE));
    }

    RecentGraph findRecent(long childId, SwimStroke stroke, int distanceM, LocalDate today) {
        if (stroke == null || !SwimRecord.supportsDistance(distanceM)) {
            throw new SwimRecordValidationException(INVALID_INPUT);
        }
        LocalDate from = today.minusMonths(3);
        List<MainEntry> entries = records.findChildGraph(childId, stroke, distanceM, from, today).stream()
                .map(MainEntry::from)
                .toList();
        return new RecentGraph(from, today, entries);
    }

    public record RecentGraph(LocalDate from, LocalDate through, List<MainEntry> entries) {
    }

    public record MainEntry(LocalDate measuredOn, int elapsedMs) {
        static MainEntry from(SwimRecord record) {
            return new MainEntry(record.getMeasuredOn(), record.getElapsedMs());
        }

        @Override
        public String toString() {
            return "MainEntry{record=[REDACTED]}";
        }
    }
}
