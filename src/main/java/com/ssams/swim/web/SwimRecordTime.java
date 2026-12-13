package com.ssams.swim.web;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SwimRecordTime {

    private static final Pattern FORMAT = Pattern.compile(
            "(?:(?<minutes>[0-9]{1,5})[:'’′](?<seconds>[0-5]?[0-9])|(?<totalSeconds>[0-9]{1,7}))"
                    + "(?:\\.(?<fraction>[0-9]{1,2}))?");

    private SwimRecordTime() {
    }

    static Integer parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        Matcher matcher = FORMAT.matcher(value.strip());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Invalid record time");
        }
        String minutes = matcher.group("minutes");
        String fraction = matcher.group("fraction");
        long elapsed = minutes == null
                ? Long.parseLong(matcher.group("totalSeconds")) * 1_000
                : Long.parseLong(minutes) * 60_000 + Long.parseLong(matcher.group("seconds")) * 1_000;
        if (fraction != null) {
            elapsed += Long.parseLong(fraction) * (fraction.length() == 1 ? 100 : 10);
        }
        if (elapsed <= 0 || elapsed > 2_147_483_640L) {
            throw new IllegalArgumentException("Invalid record time");
        }
        return (int) elapsed;
    }

    public static String format(Integer elapsedMs) {
        if (elapsedMs == null) {
            return "";
        }
        return String.format(Locale.ROOT, "%d:%02d.%02d",
                elapsedMs / 60_000, elapsedMs / 1_000 % 60, elapsedMs / 10 % 100);
    }

    public static String formatSeconds(int elapsedMs) {
        return String.format(Locale.ROOT, "%d.%02d", elapsedMs / 1_000, elapsedMs / 10 % 100);
    }
}
