package com.ssams.auth.controller;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;

@Controller
public class LoginController {

	@GetMapping("/login")
	String login() {
		return "auth/login";
	}

	@RequestMapping("/access-denied")
	@ResponseStatus(HttpStatus.FORBIDDEN)
	String accessDenied() {
		return "error/403";
	}
}
