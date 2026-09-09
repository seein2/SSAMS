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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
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
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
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
                        .param("closureDates", TODAY.toString())
                        .param("name", "시설 점검"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(PATH + "/4")
                        .with(admin())
                        .param("closureDate", TODAY.toString())
                        .param("name", "시설 점검"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(PATH + "/4/deactivate").with(admin()))
                .andExpect(status().isForbidden());
        verify(closureService, never()).createCustom(List.of(TODAY), "시설 점검");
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
        when(closureService.createCustom(List.of(LocalDate.of(2026, 9, 11)), "시설 점검"))
                .thenReturn(1);

        // when: ADMIN이 자체 휴관일 CRUD를 각각 제출
        // then: 공개 서비스를 호출하고 같은 선택 날짜의 전용 화면으로 리다이렉트함
        mockMvc.perform(post(PATH)
                        .with(admin()).with(csrf()).locale(Locale.KOREAN)
                        .param("returnDate", "2026-09-10")
                        .param("closureDates", "2026-09-11")
                        .param("name", "  시설 점검  "))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(PATH + "?date=2026-09-10"))
                .andExpect(flash().attribute("scheduleSuccess", "자체 휴관일 1개를 등록했습니다."));
        mockMvc.perform(post(PATH + "/4")
                        .with(admin()).with(csrf()).locale(Locale.KOREAN)
                        .param("returnDate", "2026-09-10")
                        .param("closureDate", "2026-09-12")
                        .param("name", "정기 보수"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(PATH + "?date=2026-09-10"));
        mockMvc.perform(post(PATH + "/4/deactivate")
                        .with(admin()).with(csrf()).locale(Locale.KOREAN)
                        .param("returnDate", "2026-09-10"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(PATH + "?date=2026-09-10"));
        verify(closureService).createCustom(List.of(LocalDate.of(2026, 9, 11)), "시설 점검");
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
                nullable(List.class),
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

    @Test
    @DisplayName("서로 떨어진 날짜를 중복 정리해 같은 사유로 일괄 등록한다")
    void multipleDatesShareOneNameAndDuplicatesAreRemoved() throws Exception {
        // given: 두 달에 걸친 날짜와 중복 날짜, 공통 휴관 사유
        List<LocalDate> dates = List.of(LocalDate.of(2026, 9, 11), LocalDate.of(2026, 10, 4));
        when(closureService.createCustom(dates, "시설 점검")).thenReturn(2);

        // when: ADMIN이 순서가 섞이고 중복된 날짜를 한 번에 등록
        mockMvc.perform(post(PATH).with(admin()).with(csrf()).locale(Locale.KOREAN)
                        .param("returnDate", "2026-09-10")
                        .param("closureDates", "2026-10-04, 2026-09-11, 2026-09-11")
                        .param("name", "  시설 점검  "))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(PATH + "?date=2026-09-10"))
                .andExpect(flash().attribute("scheduleSuccess", "자체 휴관일 2개를 등록했습니다."));

        // then: 서로 다른 두 날짜와 정규화한 공통 사유만 서비스로 전달
        verify(closureService).createCustom(dates, "시설 점검");
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-09-11, 2026-02-30", "0001-01-01", "2026-09-11, nope", "2026-09-11,"})
    @DisplayName("잘못된 날짜는 원문과 사유를 보존하고 등록 화면에서 수정할 수 있다")
    void malformedDatesRetainRawInputAndName(String rawDates) throws Exception {
        // given: 존재하지 않거나 지원하지 않는 날짜가 포함된 원문과 유효한 사유

        // when: 잘못된 날짜를 제출한 뒤 flash 입력으로 등록 화면을 다시 조회
        var result = mockMvc.perform(post(PATH).with(admin()).with(csrf()).locale(Locale.KOREAN)
                        .param("returnDate", "2026-09-10")
                        .param("closureDates", rawDates).param("name", "보존할 사유"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("scheduleError"))
                .andReturn();
        var form = (AdminFacilityClosureController.CustomClosureCreateForm)
                result.getFlashMap().get("customClosureForm");
        mockMvc.perform(get(PATH).with(admin()).locale(Locale.KOREAN).param("date", "2026-09-10")
                        .flashAttrs(result.getFlashMap()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(rawDates)))
                .andExpect(content().string(containsString("보존할 사유")))
                .andExpect(content().string(containsString("날짜를 YYYY-MM-DD 형식으로")));

        // then: 입력을 잃거나 일부 날짜로 저장하지 않고 같은 원문을 유지
        assertThat(form.getClosureDates()).isEqualTo(rawDates);
        assertThat(form.getName()).isEqualTo("보존할 사유");
        verify(closureService, never()).createCustom(any(), any());
    }

    @Test
    @DisplayName("101개 날짜는 입력을 보존하고 최대 선택 개수를 안내한다")
    void tooManyDatesAreRejectedBeforeServiceCall() throws Exception {
        // given: 한 번에 등록할 수 있는 최대 100일을 초과한 날짜 입력
        String rawDates = String.join(",", TODAY.datesUntil(TODAY.plusDays(101))
                .map(LocalDate::toString).toList());

        // when: 101개 날짜를 등록 요청
        var result = mockMvc.perform(post(PATH).with(admin()).with(csrf()).locale(Locale.KOREAN)
                        .param("closureDates", rawDates).param("name", "시설 점검"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("scheduleError", "휴관일은 한 번에 최대 100일을 선택할 수 있습니다."))
                .andReturn();

        // then: 날짜 원문을 보존하고 저장 서비스를 호출하지 않음
        var form = (AdminFacilityClosureController.CustomClosureCreateForm)
                result.getFlashMap().get("customClosureForm");
        assertThat(form.getClosureDates()).isEqualTo(rawDates);
        verify(closureService, never()).createCustom(any(), any());
    }

    @Test
    @DisplayName("이미 활성 휴관일인 날짜를 안내하고 선택 날짜와 사유를 보존한다")
    void duplicateDateErrorRetainsSelectionAndName() throws Exception {
        // given: 선택한 두 날짜 중 한 날짜에 이미 자체 휴관일이 등록됨
        LocalDate conflictDate = LocalDate.of(2026, 9, 12);
        doThrow(new ScheduleValidationException(ScheduleValidationException.Reason.DUPLICATE_CUSTOM_DATE,
                conflictDate)).when(closureService).createCustom(any(), any());

        // when: 중복 날짜가 포함된 등록 요청 후 오류 화면을 다시 조회
        var result = mockMvc.perform(post(PATH).with(admin()).with(csrf()).locale(Locale.KOREAN)
                        .param("closureDates", "2026-09-11, 2026-09-12").param("name", "시설 보수"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("scheduleError", "2026-09-12에 이미 자체 휴관일이 등록되어 있습니다."))
                .andReturn();

        // then: 중복 날짜를 식별할 수 있고 두 선택 날짜와 사유가 폼에 남음
        mockMvc.perform(get(PATH).with(admin()).locale(Locale.KOREAN).flashAttrs(result.getFlashMap()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("value=\"2026-09-11, 2026-09-12\"")))
                .andExpect(content().string(containsString("value=\"시설 보수\"")))
                .andExpect(content().string(containsString("data-selected-date-count>2</strong>")));
    }

    @ParameterizedTest
    @MethodSource("saveConflicts")
    @DisplayName("동시 저장 충돌은 내부 오류 대신 입력을 보존하고 재시도를 안내한다")
    void concurrentSaveConflictRetainsInput(RuntimeException conflict) throws Exception {
        // given: 다른 요청과 경합해 저장 중 유일성 또는 잠금 충돌이 발생
        doThrow(conflict).when(closureService).createCustom(any(), any());

        // when: 유효한 날짜와 사유를 등록
        var result = mockMvc.perform(post(PATH).with(admin()).with(csrf()).locale(Locale.KOREAN)
                        .param("closureDates", "2026-09-11, 2026-09-12").param("name", "시설 보수"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("scheduleError",
                        "휴관일을 저장하는 중 다른 변경이 발생했습니다. 선택한 날짜와 사유를 확인한 뒤 다시 등록해 주세요."))
                .andReturn();

        // then: 선택 날짜와 사유를 보존해 같은 등록 화면에서 수정하거나 재시도 가능
        var form = (AdminFacilityClosureController.CustomClosureCreateForm)
                result.getFlashMap().get("customClosureForm");
        assertThat(form.getClosureDates()).isEqualTo("2026-09-11, 2026-09-12");
        assertThat(form.getName()).isEqualTo("시설 보수");
    }

    private static Stream<RuntimeException> saveConflicts() {
        return Stream.of(new DataIntegrityViolationException("duplicate key"),
                new PessimisticLockingFailureException("lock conflict"));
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
