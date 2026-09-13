package com.ssams.swim.web;

import java.util.Locale;

public final class IntervalRecordTime {

    private IntervalRecordTime() {
    }

    public static String format(int milliseconds) {
        return String.format(Locale.ROOT, "%d:%02d", milliseconds / 60_000, milliseconds / 1_000 % 60);
    }
    public static String formatElapsed(Long milliseconds) {
        if (milliseconds == null) return "—";
        long tenths = milliseconds / 100;
        return String.format(Locale.ROOT, "%02d:%02d.%d", tenths / 600, tenths / 10 % 60, tenths % 10);
    }
}
