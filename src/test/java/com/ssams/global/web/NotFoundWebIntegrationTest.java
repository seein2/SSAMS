package com.ssams.global.web;

import com.ssams.account.application.AccountLanguagePreferenceService;
import com.ssams.auth.config.SecurityConfig;
import com.ssams.auth.web.RoleBasedAuthenticationSuccessHandler;
import com.ssams.auth.web.SafeAccessDeniedHandler;
import com.ssams.auth.web.SafeAuthenticationEntryPoint;
import com.ssams.auth.web.SafeAuthenticationFailureHandler;
import com.ssams.global.i18n.LanguageSession;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Locale;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

@Import({
        SecurityConfig.class,
        RoleBasedAuthenticationSuccessHandler.class,
        SafeAccessDeniedHandler.class,
        SafeAuthenticationEntryPoint.class,
        SafeHtmlNotFoundForwarder.class,
        SafeAuthenticationFailureHandler.class
})
@WebMvcTest(NotFoundController.class)
class NotFoundWebIntegrationTest {

    @MockitoBean
    UserDetailsService userDetailsService;

    @MockitoBean
    LanguageSession languageSession;

    @MockitoBean
    AccountLanguagePreferenceService accountLanguagePreferenceService;

    @Autowired
    MockMvc mockMvc;

    @Test
    void anonymousUnknownAttendancePageRequiresAuthentication() throws Exception {
        // given: 인증되지 않은 사용자가 보호된 출석 namespace의 미등록 화면을 요청

        // when: 브라우저 탐색 형식으로 미등록 출석 경로에 접근
        mockMvc.perform(get("/attendance/not-defined")
                        .header(HttpHeaders.ACCEPT, "text/html"))
                // then: 일반 공개 404로 노출하지 않고 로그인 화면으로 이동
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
    }

    @Test
    void anonymousUnknownHtmlPageReturnsNotFound() throws Exception {
        // given: 등록되지 않은 일반 HTML 경로를 요청하는 익명 사용자

        // when: 브라우저 탐색 형식으로 미등록 경로에 접근
        mockMvc.perform(get("/missing/general-page")
                        .header(HttpHeaders.ACCEPT, "text/html"))
                // then: 로그인으로 보내지 않고 안전한 공통 404로 전달
                .andExpect(status().isNotFound())
                .andExpect(forwardedUrl("/not-found"))
                .andExpect(header().string(
                        HttpHeaders.CACHE_CONTROL,
                        containsString("no-store")
                ));
    }

    @Test
    void authenticatedUnknownHtmlPageReturnsNotFound() throws Exception {
        // given: 등록되지 않은 일반 HTML 경로를 요청하는 인증 사용자

        // when: 인증 상태로 미등록 경로에 접근
        mockMvc.perform(get("/missing/authenticated-page")
                        .with(user("admin").roles("ADMIN"))
                        .header(HttpHeaders.ACCEPT, "text/html"))
                // then: 접근 거부로 위장하지 않고 안전한 공통 404로 전달
                .andExpect(status().isNotFound())
                .andExpect(forwardedUrl("/not-found"))
                .andExpect(header().string(
                        HttpHeaders.CACHE_CONTROL,
                        containsString("no-store")
                ));
    }

    @Test
    void apiPathDoesNotUseTheGeneralHtmlNotFoundContract() throws Exception {
        // given: JSON을 요청하는 인증 사용자와 구현되지 않은 API 경로

        // when: API namespace의 미등록 경로에 접근
        mockMvc.perform(get("/api/not-defined")
                        .with(user("admin").roles("ADMIN"))
                        .header(HttpHeaders.ACCEPT, "application/json"))
                // then: 일반 웹 404나 새 JSON 계약을 만들지 않고 기존 거부 정책을 유지
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
    }

    @Test
    void commonNotFoundPageDoesNotExposeRequestDetails() throws Exception {
        // given: 응답에 노출되면 안 되는 임의 요청 정보
        String sensitiveRequestValue = "PRIVATE-CHILD-404-VALUE";

        // when: 공통 404 화면을 안전하지 않은 쿼리와 함께 렌더링
        mockMvc.perform(get("/not-found")
                        .queryParam("path", sensitiveRequestValue)
                        .locale(Locale.KOREAN))
                // then: 일반 안내와 홈 링크만 제공하고 요청 정보는 노출하지 않음
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"))
                .andExpect(header().string(
                        HttpHeaders.CACHE_CONTROL,
                        containsString("no-store")
                ))
                .andExpect(content().string(containsString("페이지를 찾을 수 없습니다.")))
                .andExpect(content().string(containsString("href=\"/\"")))
                .andExpect(content().string(not(containsString(sensitiveRequestValue))));
    }
}
