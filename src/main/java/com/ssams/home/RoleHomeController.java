package com.ssams.home;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class RoleHomeController {

	@GetMapping("/admin")
	String adminHome() {
		return "home/admin";
	}

	@GetMapping("/coach")
	String coachHome() {
		return "home/coach";
	}

	@GetMapping("/parent")
	String parentHome() {
		return "home/parent";
	}
}
