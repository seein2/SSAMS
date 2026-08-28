package com.ssams.home;

import com.ssams.account.application.AccountLanguagePreferenceService;
import com.ssams.auth.config.SecurityConfig;
import com.ssams.auth.web.RoleBasedAuthenticationSuccessHandler;
import com.ssams.auth.web.SafeAccessDeniedHandler;
import com.ssams.auth.web.SafeAuthenticationFailureHandler;
import com.ssams.global.i18n.LanguageSession;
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

	@MockitoBean
	LanguageSession languageSession;

	@MockitoBean
	AccountLanguagePreferenceService accountLanguagePreferenceService;

	@Autowired
	MockMvc mockMvc;

	@Test
	void homeIsAccessibleWithoutAuthentication() throws Exception {
		// given: 인증이 필요 없는 공개 홈 요청

		// when: 루트 경로에 접근
		mockMvc.perform(get("/"))
			// then: 홈 화면을 정상 렌더링
			.andExpect(status().isOk())
			.andExpect(view().name("home"))
			.andExpect(content().string(containsString("SSAMS")));
	}

	@Test
	void otherPagesRequireAuthentication() throws Exception {
		// given: 인증하지 않은 사용자

		// when: 공개하지 않은 경로에 접근
		mockMvc.perform(get("/private"))
			// then: 로그인 화면으로 이동
			.andExpect(status().is3xxRedirection())
			.andExpect(redirectedUrl("/login"));
	}

}
