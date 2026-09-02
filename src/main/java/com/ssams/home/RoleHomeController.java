package com.ssams.home;

import com.ssams.schedule.application.AdminScheduleCalendarService;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.schedule.application.RecurringLessonAttendanceService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class RoleHomeController {

	private final AdminScheduleCalendarService calendarService;
	private final RecurringLessonAttendanceService attendanceService;

	public RoleHomeController(
		AdminScheduleCalendarService calendarService,
		RecurringLessonAttendanceService attendanceService
	) {
		this.calendarService = calendarService;
		this.attendanceService = attendanceService;
	}

	@GetMapping("/admin")
	String adminHome(Model model, HttpServletResponse response) {
		SensitiveResponseHeaders.preventCaching(response);
		model.addAttribute("adminToday", calendarService.findToday());
		model.addAttribute("attendanceToday", attendanceService.findToday());
		return "home/admin";
	}

	@GetMapping("/coach")
	String coachHome(Model model, HttpServletResponse response) {
		SensitiveResponseHeaders.preventCaching(response);
		model.addAttribute("attendanceToday", attendanceService.findToday());
		return "home/coach";
	}
}
