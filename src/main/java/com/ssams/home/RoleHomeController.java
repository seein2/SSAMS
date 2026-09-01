package com.ssams.home;

import com.ssams.schedule.application.AdminScheduleCalendarService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class RoleHomeController {

	private final AdminScheduleCalendarService calendarService;

	public RoleHomeController(AdminScheduleCalendarService calendarService) {
		this.calendarService = calendarService;
	}

	@GetMapping("/admin")
	String adminHome(Model model) {
		model.addAttribute("adminToday", calendarService.findToday());
		return "home/admin";
	}

	@GetMapping("/coach")
	String coachHome() {
		return "home/coach";
	}
}
