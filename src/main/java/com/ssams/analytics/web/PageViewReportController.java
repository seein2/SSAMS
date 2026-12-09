package com.ssams.analytics.web;

import com.ssams.analytics.application.PageViewReportService;
import com.ssams.global.web.SensitiveResponseHeaders;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.Clock;
import java.time.LocalDate;

@Controller
public class PageViewReportController {

    private static final LocalDate FIRST_DATE = LocalDate.of(1000, 1, 2);
    private static final LocalDate LAST_DATE = LocalDate.of(9999, 12, 31);

    private final PageViewReportService reports;
    private final Clock clock;

    public PageViewReportController(PageViewReportService reports, Clock clock) {
        this.reports = reports;
        this.clock = clock;
    }

    @GetMapping("/internal/analytics")
    String report(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        LocalDate today = LocalDate.now(clock.withZone(PageViewReportService.REPORT_ZONE));
        LocalDate selectedDate = date != null ? date : today;
        model.addAttribute("selectedDate", selectedDate);
        model.addAttribute("showingToday", selectedDate.equals(today));

        if (selectedDate.isBefore(FIRST_DATE) || selectedDate.isAfter(LAST_DATE)) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            model.addAttribute("dateError", true);
        } else {
            model.addAttribute("report", reports.report(selectedDate));
        }
        return "analytics/page-views";
    }
}
