package com.ssams.home;

import com.ssams.auth.config.SecurityConfig;
import com.ssams.auth.handler.RoleBasedAuthenticationSuccessHandler;
import com.ssams.auth.handler.SafeAccessDeniedHandler;
import com.ssams.auth.handler.SafeAuthenticationFailureHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import({
	SecurityConfig.class,
	RoleBasedAuthenticationSuccessHandler.class,
	SafeAccessDeniedHandler.class,
	SafeAuthenticationFailureHandler.class
})
@WebMvcTest(HomeController.class)
class HomeControllerTest {

	@MockitoBean
	UserDetailsService userDetailsService;

	@Autowired
	MockMvc mockMvc;

	@Test
	void homeIsAccessibleWithoutAuthentication() throws Exception {
		mockMvc.perform(get("/"))
			.andExpect(status().isOk())
			.andExpect(view().name("home"))
			.andExpect(content().string(containsString("SSAMS")));
	}

	@Test
	void otherPagesRequireAuthentication() throws Exception {
		mockMvc.perform(get("/private"))
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/login"));
	}

}
