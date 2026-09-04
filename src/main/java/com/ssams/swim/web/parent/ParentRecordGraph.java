package com.ssams.swim.web.parent;

import com.ssams.swim.application.ParentRecordService.MainEntry;
import com.ssams.swim.web.SwimRecordTime;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** Shared presentation model for parent-facing main-record charts. */
public record ParentRecordGraph(
        List<Point> points,
        String line,
        String upperTime,
        String middleTime,
        String lowerTime,
        LocalDate firstDate,
        LocalDate lastDate
) {

    public ParentRecordGraph {
        points = List.copyOf(points);
    }

    @Override
    public String toString() {
        return "ParentRecordGraph{records=[REDACTED]}";
    }

    public static ParentRecordGraph from(List<MainEntry> entries) {
        if (entries.isEmpty()) {
            return new ParentRecordGraph(List.of(), "", "", "", "", null, null);
        }
        long minimum = entries.stream().mapToInt(MainEntry::elapsedMs).min().orElseThrow();
        long maximum = entries.stream().mapToInt(MainEntry::elapsedMs).max().orElseThrow();
        long padding = Math.max(1_000, (maximum - minimum) / 10);
        long lower = Math.max(0, minimum - padding) / 10 * 10;
        long upper = Math.min(2_147_483_640L, maximum + padding + 9) / 10 * 10;
        long middle = (lower + (upper - lower) / 2) / 10 * 10;
        LocalDate first = entries.getFirst().measuredOn();
        LocalDate last = entries.getLast().measuredOn();
        long days = ChronoUnit.DAYS.between(first, last);
        List<Point> points = entries.stream().map(entry -> {
            double x = days == 0 ? 50 : 100.0 * ChronoUnit.DAYS.between(first, entry.measuredOn()) / days;
            double y = 100.0 * (upper - entry.elapsedMs()) / (upper - lower);
            return new Point(entry.measuredOn(), SwimRecordTime.format(entry.elapsedMs()),
                    decimal(x), decimal(y), decimal(x * 10) + "," + decimal(y * 2));
        }).toList();
        String line = points.stream().map(Point::coordinate).collect(Collectors.joining(" "));
        return new ParentRecordGraph(points, line, SwimRecordTime.format((int) upper),
                SwimRecordTime.format((int) middle), SwimRecordTime.format((int) lower), first, last);
    }

    private static String decimal(double number) {
        return String.format(Locale.ROOT, "%.4f", number);
    }

    public record Point(LocalDate date, String time, String x, String y, String coordinate) {
        @Override
        public String toString() {
            return "Point{record=[REDACTED]}";
        }
    }
}
