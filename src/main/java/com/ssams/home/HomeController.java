package com.ssams.home;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class HomeController {

	@GetMapping("/")
	String home(Authentication authentication) {
		if (authentication == null || authentication instanceof AnonymousAuthenticationToken) {
			return "redirect:/login";
		}
		if (hasAuthority(authentication, "ROLE_ADMIN")) {
			return "redirect:/admin";
		}
		if (hasAuthority(authentication, "ROLE_COACH")) {
			return "redirect:/coach";
		}
		if (hasAuthority(authentication, "ROLE_PARENT")) {
			return "redirect:/parent";
		}
		return "redirect:/access-denied";
	}

	private boolean hasAuthority(Authentication authentication, String authority) {
		return authentication.getAuthorities().stream()
			.anyMatch(granted -> granted.getAuthority().equals(authority));
	}

}
