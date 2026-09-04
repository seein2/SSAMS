package com.ssams.swim.web;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class IntervalRecordTime {

    private static final Pattern FORMAT = Pattern.compile("(?<minutes>[0-9]{1,5}):(?<seconds>[0-5][0-9])");

    private IntervalRecordTime() {
    }

    static Integer parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        Matcher matcher = FORMAT.matcher(value.strip());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Invalid interval time");
        }
        long milliseconds = (Long.parseLong(matcher.group("minutes")) * 60
                + Long.parseLong(matcher.group("seconds"))) * 1_000;
        if (milliseconds <= 0 || milliseconds > 2_147_483_000L) {
            throw new IllegalArgumentException("Invalid interval time");
        }
        return (int) milliseconds;
    }

    public static String format(int milliseconds) {
        return String.format(Locale.ROOT, "%d:%02d", milliseconds / 60_000, milliseconds / 1_000 % 60);
    }
}
