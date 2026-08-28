package com.ssams.home;

import com.ssams.account.application.AccountLanguagePreferenceService;
import com.ssams.auth.config.SecurityConfig;
import com.ssams.auth.web.RoleBasedAuthenticationSuccessHandler;
import com.ssams.auth.web.SafeAccessDeniedHandler;
import com.ssams.auth.web.SafeAuthenticationEntryPoint;
import com.ssams.auth.web.SafeAuthenticationFailureHandler;
import com.ssams.global.i18n.LanguageSession;
import com.ssams.global.web.SafeHtmlNotFoundForwarder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import({
	SecurityConfig.class,
	RoleBasedAuthenticationSuccessHandler.class,
	SafeAccessDeniedHandler.class,
	SafeAuthenticationEntryPoint.class,
	SafeHtmlNotFoundForwarder.class,
	SafeAuthenticationFailureHandler.class
})
@WebMvcTest(HomeController.class)
class HomeControllerTest {

	@MockitoBean
	UserDetailsService userDetailsService;

	@MockitoBean
	LanguageSession languageSession;

	@MockitoBean
	AccountLanguagePreferenceService accountLanguagePreferenceService;

	@Autowired
	MockMvc mockMvc;

	@Test
	void anonymousRootRequestRedirectsToLogin() throws Exception {
		// given: 로그인하지 않은 사용자의 루트 경로 요청

		// when: 루트 경로에 접근
		mockMvc.perform(get("/"))
			// then: 사용하지 않는 중간 화면 없이 로그인 화면으로 이동
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/login"));
	}

	@ParameterizedTest(name = "{0} 사용자의 루트 경로는 {1}(으)로 이동")
	@CsvSource({
		"ADMIN, /admin",
		"COACH, /coach",
		"PARENT, /parent"
	})
	void authenticatedRootRequestRedirectsToRoleHome(String role, String expectedPath)
		throws Exception {
		// given: 현재 실행 차수의 역할로 로그인한 사용자

		// when: 공통 루트 경로에 접근
		mockMvc.perform(get("/").with(user("signed-in-user").roles(role)))
			// then: 해당 역할의 업무 홈으로 바로 이동
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl(expectedPath));
	}

	@Test
	void protectedPagesRequireAuthentication() throws Exception {
		// given: 인증하지 않은 사용자

		// when: 보호된 관리자 경로에 접근
		mockMvc.perform(get("/admin/private"))
			// then: 로그인 화면으로 이동
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/login"));
	}

}
