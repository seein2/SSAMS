package com.ssams.schedule.web.admin;

import com.ssams.account.application.AccountLanguagePreferenceService;
import com.ssams.auth.config.SecurityConfig;
import com.ssams.auth.web.RoleBasedAuthenticationSuccessHandler;
import com.ssams.auth.web.SafeAccessDeniedHandler;
import com.ssams.auth.web.SafeAuthenticationEntryPoint;
import com.ssams.auth.web.SafeAuthenticationFailureHandler;
import com.ssams.global.i18n.LanguageSession;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SafeHtmlNotFoundForwarder;
import com.ssams.schedule.application.FacilityClosureService;
import com.ssams.schedule.application.FacilityClosureService.ActiveClosure;
import com.ssams.schedule.application.ScheduleNotFoundException;
import com.ssams.schedule.application.ScheduleValidationException;
import com.ssams.schedule.domain.FacilityClosure;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.validation.BindingResult;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.stringContainsInOrder;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import({
        SecurityConfig.class,
        RoleBasedAuthenticationSuccessHandler.class,
        SafeAccessDeniedHandler.class,
        SafeAuthenticationEntryPoint.class,
        SafeAuthenticationFailureHandler.class,
        SafeHtmlNotFoundForwarder.class,
        LocalizedMessages.class,
        AdminFacilityClosureWebIntegrationTest.FixedClockConfiguration.class
})
@WebMvcTest(AdminFacilityClosureController.class)
@DisplayName("관리자 휴관일 웹 테스트")
class AdminFacilityClosureWebIntegrationTest {

    private static final String PATH = "/admin/schedule/closures";
    private static final LocalDate TODAY = LocalDate.of(2026, 8, 30);
    private static final Instant NOW = Instant.parse("2026-08-29T16:00:00Z");

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    UserDetailsService userDetailsService;

    @MockitoBean
    LanguageSession languageSession;

    @MockitoBean
    AccountLanguagePreferenceService accountLanguagePreferenceService;

    @MockitoBean
    FacilityClosureService closureService;

    @BeforeEach
    void provideEmptyMonthByDefault() {
        reset(closureService);
        when(closureService.findActiveBetween(any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(List.of());
    }

    @Test
    @DisplayName("자체 휴관일 관리는 ADMIN만 조회하고 모든 변경은 CSRF를 요구한다")
    void closureManagementIsAdminOnlyAndMutationsRequireCsrf() throws Exception {
        // given: 익명·COACH·ADMIN 요청과 자체 휴관일 등록·수정·삭제 엔드포인트

        // when: 각 역할로 관리 화면을 조회하고 ADMIN이 CSRF 없이 변경을 요청
        // then: ADMIN 조회만 허용하고 모든 변경 요청은 서비스 실행 전에 거부함
        mockMvc.perform(get(PATH))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
        mockMvc.perform(get(PATH).with(user("coach").roles("COACH")))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
        mockMvc.perform(get(PATH).with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/closures"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        mockMvc.perform(post(PATH)
                        .with(admin())
                        .param("closureDate", TODAY.toString())
                        .param("name", "시설 점검"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(PATH + "/4")
                        .with(admin())
                        .param("closureDate", TODAY.toString())
                        .param("name", "시설 점검"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(PATH + "/4/deactivate").with(admin()))
                .andExpect(status().isForbidden());
        verify(closureService, never()).createCustom(TODAY, "시설 점검");
        verify(closureService, never()).updateCustom(4, TODAY, "시설 점검");
        verify(closureService, never()).deactivateCustom(4);
    }

    @Test
    @DisplayName("선택 월의 자체 휴관과 읽기 전용 공휴일을 함께 표시한다")
    void selectedMonthRendersEditableCustomAndReadOnlyOfficialClosures() throws Exception {
        // given: 2026년 9월에 등록된 ACTIVE 자체 휴관일과 공식 공휴일
        LocalDate closureDate = LocalDate.of(2026, 9, 12);
        when(closureService.findActiveBetween(
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30)
        )).thenReturn(List.of(
                new ActiveClosure(
                        4,
                        closureDate,
                        FacilityClosure.Source.CUSTOM,
                        "시설 보수"
                ),
                new ActiveClosure(
                        5,
                        LocalDate.of(2026, 9, 24),
                        FacilityClosure.Source.OFFICIAL,
                        "추석"
                )
        ));

        // when: ADMIN이 2026년 9월 휴관일 관리 화면을 조회
        // then: 자체 휴관만 수정·삭제할 수 있고 공휴일은 같은 목록에서 읽기 전용으로 표시함
        mockMvc.perform(get(PATH)
                        .queryParam("date", "2026-09-10")
                        .locale(Locale.KOREAN)
                        .with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/closures"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(stringContainsInOrder(
                        "href=\"/css/admin-app.css\"",
                        "href=\"/css/schedule-calendar.css\"",
                        "href=\"/css/admin-schedule.css\""
                )))
                .andExpect(content().string(containsString("2026년 9월")))
                .andExpect(content().string(containsString(
                        "admin-calendar-month-navigation schedule-calendar-month-navigation"
                )))
                .andExpect(content().string(containsString(
                        "admin-calendar-month-button schedule-calendar-month-button"
                )))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/closures?date=2026-08-01\""
                )))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/closures?date=2026-10-01\""
                )))
                .andExpect(content().string(stringContainsInOrder(
                        "href=\"/admin/schedule/closures?date=2026-08-01\"",
                        "2026년 9월",
                        "href=\"/admin/schedule/closures?date=2026-10-01\""
                )))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule?date=2026-09-10\""
                )))
                .andExpect(content().string(containsString("시설 보수")))
                .andExpect(content().string(containsString("value=\"2026-09-12\"")))
                .andExpect(content().string(containsString("action=\"/admin/schedule/closures/4\"")))
                .andExpect(content().string(containsString("id=\"closure-edit-4\"")))
                .andExpect(content().string(containsString("form=\"closure-edit-4\"")))
                .andExpect(content().string(containsString(
                        "action=\"/admin/schedule/closures/4/deactivate\""
                )))
                .andExpect(content().string(containsString("id=\"closure-5\"")))
                .andExpect(content().string(containsString("2026-09-24")))
                .andExpect(content().string(containsString("추석")))
                .andExpect(content().string(containsString("공휴일")))
                .andExpect(content().string(containsString(
                        "대한민국 공휴일은 자동으로 반영되며 이 화면에서 수정할 수 없습니다."
                )))
                .andExpect(content().string(not(containsString(
                        "action=\"/admin/schedule/closures/5"
                ))))
                .andExpect(content().string(not(containsString("대한민국 공휴일 동기화"))))
                .andExpect(content().string(not(containsString("/holidays/sync"))))
                .andExpect(content().string(stringContainsInOrder(
                        "class=\"calendar-closure-list\"",
                        "data-closure-back-link"
                )));
        verify(closureService).findActiveBetween(
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30)
        );
    }

    @Test
    @DisplayName("날짜가 없으면 KST 오늘을 선택 월과 등록 날짜로 사용한다")
    void missingDateUsesKoreanBusinessDate() throws Exception {
        // given: UTC로는 8월 29일이지만 KST로는 8월 30일인 현재 시각

        // when: ADMIN이 date 쿼리 없이 자체 휴관일 관리 화면을 조회
        // then: KST 8월을 조회하고 등록 날짜를 8월 30일로 채움
        mockMvc.perform(get(PATH).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("value=\"2026-08-30\"")));
        verify(closureService).findActiveBetween(
                LocalDate.of(2026, 8, 1),
                LocalDate.of(2026, 8, 31)
        );
    }

    @Test
    @DisplayName("자체 휴관일 변경은 실행 후 선택 월을 유지해 PRG한다")
    void mutationsUsePostRedirectGetAndRetainSelectedDate() throws Exception {
        // given: 2026년 9월 10일을 보고 있는 상태의 유효한 등록·수정·삭제 요청

        // when: ADMIN이 자체 휴관일 CRUD를 각각 제출
        // then: 공개 서비스를 호출하고 같은 선택 날짜의 전용 화면으로 리다이렉트함
        mockMvc.perform(post(PATH)
                        .with(admin()).with(csrf())
                        .param("returnDate", "2026-09-10")
                        .param("closureDate", "2026-09-11")
                        .param("name", "  시설 점검  "))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(PATH + "?date=2026-09-10"));
        mockMvc.perform(post(PATH + "/4")
                        .with(admin()).with(csrf())
                        .param("returnDate", "2026-09-10")
                        .param("closureDate", "2026-09-12")
                        .param("name", "정기 보수"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(PATH + "?date=2026-09-10"));
        mockMvc.perform(post(PATH + "/4/deactivate")
                        .with(admin()).with(csrf())
                        .param("returnDate", "2026-09-10"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(PATH + "?date=2026-09-10"));
        verify(closureService).createCustom(LocalDate.of(2026, 9, 11), "시설 점검");
        verify(closureService).updateCustom(4, LocalDate.of(2026, 9, 12), "정기 보수");
        verify(closureService).deactivateCustom(4);
    }

    @Test
    @DisplayName("잘못된 등록 입력은 입력과 오류를 보존해 전용 화면으로 PRG한다")
    void invalidCreatePreservesFormAndErrorsAcrossRedirect() throws Exception {
        // given: 날짜가 없고 사유도 공백인 자체 휴관일 등록 입력

        // when: ADMIN이 잘못된 입력을 제출
        // then: 서비스 호출 없이 폼·검증 결과·안전한 오류를 보존하고 같은 월로 PRG함
        mockMvc.perform(post(PATH)
                        .with(admin()).with(csrf())
                        .param("returnDate", "2026-09-10")
                        .param("name", "   "))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(PATH + "?date=2026-09-10"))
                .andExpect(flash().attributeExists("customClosureForm"))
                .andExpect(flash().attributeExists(
                        BindingResult.MODEL_KEY_PREFIX + "customClosureForm"
                ))
                .andExpect(flash().attributeExists("scheduleError"));
        verify(closureService, never()).createCustom(
                nullable(LocalDate.class),
                nullable(String.class)
        );
    }

    @Test
    @DisplayName("중복 날짜 수정은 오류를 표시하고 선택 월을 유지한다")
    void duplicateUpdateReturnsSafeErrorToSelectedMonth() throws Exception {
        // given: 수정하려는 날짜에 이미 ACTIVE 자체 휴관일이 있어 서비스가 중복 예외를 던짐
        doThrow(new ScheduleValidationException(
                ScheduleValidationException.Reason.DUPLICATE_CUSTOM_DATE
        )).when(closureService).updateCustom(
                4,
                LocalDate.of(2026, 9, 12),
                "중복 보수"
        );

        // when: ADMIN이 중복 날짜로 자체 휴관일 수정을 제출
        // then: 선택 월의 전용 화면으로 PRG하고 현지화한 안전한 오류를 flash에 담음
        mockMvc.perform(post(PATH + "/4")
                        .with(admin()).with(csrf())
                        .locale(Locale.KOREAN)
                        .param("returnDate", "2026-09-10")
                        .param("closureDate", "2026-09-12")
                        .param("name", "중복 보수"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(PATH + "?date=2026-09-10"))
                .andExpect(flash().attribute(
                        "scheduleError",
                        "같은 날짜에 이미 자체 휴관일이 등록되어 있습니다."
                ));
    }

    @Test
    @DisplayName("존재하지 않는 자체 휴관 변경은 캐시 금지 404를 반환한다")
    void missingClosureReturnsNoStoreNotFound() throws Exception {
        // given: 존재하지 않는 자체 휴관일을 비활성화하면 서비스가 미존재 예외를 던짐
        doThrow(new ScheduleNotFoundException())
                .when(closureService).deactivateCustom(999);

        // when: ADMIN이 해당 자체 휴관일 삭제를 요청
        // then: 내부 정보를 노출하지 않는 404 화면과 no-store 헤더를 반환함
        mockMvc.perform(post(PATH + "/999/deactivate")
                        .with(admin()).with(csrf())
                        .param("returnDate", "2026-09-10"))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(not(containsString("facility closure"))));
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("ADMIN");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedFacilityClosureWebClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
