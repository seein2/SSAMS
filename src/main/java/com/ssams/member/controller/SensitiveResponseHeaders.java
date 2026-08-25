package com.ssams.member.controller;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;

final class SensitiveResponseHeaders {

    private SensitiveResponseHeaders() {
    }

    static void preventCaching(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0");
        response.setHeader(HttpHeaders.PRAGMA, "no-cache");
        response.setDateHeader(HttpHeaders.EXPIRES, 0);
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("X-Robots-Tag", "noindex, nofollow, noarchive");
    }
}
