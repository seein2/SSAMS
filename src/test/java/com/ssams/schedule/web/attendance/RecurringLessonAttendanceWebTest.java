package com.ssams.schedule.web.attendance;

import com.ssams.account.application.AccountLanguagePreferenceService;
import com.ssams.auth.config.SecurityConfig;
import com.ssams.auth.web.RoleBasedAuthenticationSuccessHandler;
import com.ssams.auth.web.SafeAccessDeniedHandler;
import com.ssams.auth.web.SafeAuthenticationEntryPoint;
import com.ssams.auth.web.SafeAuthenticationFailureHandler;
import com.ssams.global.i18n.LanguageSession;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SafeHtmlNotFoundForwarder;
import com.ssams.schedule.application.AttendanceState;
import com.ssams.schedule.application.RecurringLessonAttendanceCommand;
import com.ssams.schedule.application.RecurringLessonAttendanceService;
import com.ssams.schedule.application.RecurringLessonAttendanceService.AttendanceDay;
import com.ssams.schedule.application.RecurringLessonAttendanceService.AttendanceRegister;
import com.ssams.schedule.application.RecurringLessonAttendanceService.LessonSummary;
import com.ssams.schedule.application.RecurringLessonAttendanceService.StudentAttendance;
import com.ssams.schedule.application.ScheduleNotFoundException;
import com.ssams.schedule.application.ScheduleValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.stringContainsInOrder;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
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
        LocalizedMessages.class
})
@WebMvcTest(RecurringLessonAttendanceController.class)
@DisplayName("정규수업 출석부 웹 테스트")
class RecurringLessonAttendanceWebTest {

    private static final long LESSON_ID = 7L;
    private static final LocalDate LESSON_DATE = LocalDate.of(2026, 9, 2);
    private static final LocalDate TODAY = LocalDate.of(2026, 9, 10);
    private static final String PATH =
            "/attendance/lessons/7/occurrences/2026-09-02";

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    UserDetailsService userDetailsService;

    @MockitoBean
    LanguageSession languageSession;

    @MockitoBean
    AccountLanguagePreferenceService accountLanguagePreferenceService;

    @MockitoBean
    RecurringLessonAttendanceService attendanceService;

    @MockitoBean
    Clock clock;

    @BeforeEach
    void provideRegisterByDefault() {
        reset(attendanceService);
        when(attendanceService.findRegister(LESSON_ID, LESSON_DATE))
                .thenReturn(register(5L));
        when(attendanceService.findDay(any(LocalDate.class))).thenAnswer(invocation -> {
            LocalDate date = invocation.getArgument(0);
            return new AttendanceDay(date, List.of(
                    new LessonSummary(LESSON_ID, date, LocalTime.of(16, 0), 5L, 3, 1, 1, 1)
            ));
        });
        when(clock.withZone(ZoneId.of("Asia/Seoul")))
                .thenReturn(Clock.fixed(Instant.parse("2026-09-09T15:30:00Z"), ZoneId.of("Asia/Seoul")));
    }

    @ParameterizedTest(name = "{0}은 선택 날짜의 출석부와 날짜 이동을 바로 볼 수 있다")
    @ValueSource(strings = {"ADMIN", "COACH"})
    void staffCanOpenSelectedDateRegisterWithoutChoosingLesson(String role) throws Exception {
        // given: 과거 선택 날짜에 출석·결석·미입력 학생이 있는 수업 하나

        // when: 관리자 또는 강사가 선택 날짜의 출석 화면을 조회
        mockMvc.perform(get("/attendance").param("date", LESSON_DATE.toString())
                        .with(user("staff").roles(role)).locale(Locale.KOREAN))
                // then: 수업 선택 없이 학생 명단과 저장 폼을 바로 표시하고 날짜 이동과 no-store를 제공
                .andExpect(status().isOk())
                .andExpect(view().name("attendance/manage"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(model().attribute("attendanceReadOnly", false))
                .andExpect(model().attribute("attendanceReturnTo", "/attendance?date=2026-09-02"))
                .andExpect(content().string(containsString("action=\"" + PATH + "\"")))
                .andExpect(content().string(containsString("김출석")))
                .andExpect(content().string(containsString("data-attendance-submit")))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .doesNotContain("날짜별 출석부", "수업 목록", "attendance-lesson-options"))
                .andExpect(content().string(containsString("href=\"/attendance?date=2026-09-01\"")))
                .andExpect(content().string(containsString("href=\"/attendance?date=2026-09-03\"")))
                .andExpect(content().string(containsString("href=\"/attendance\"")))
                .andExpect(content().string(containsString("value=\"2026-09-02\"")));
        verify(attendanceService).findDay(LESSON_DATE);
        verify(attendanceService).findRegister(LESSON_ID, LESSON_DATE);
    }

    @Test
    void missingDateDefaultsToKoreanTodayEvenBeforeUtcMidnight() throws Exception {
        // given: UTC로는 전날이지만 한국은 9월 10일인 시각과 오늘 수업이 없는 상태
        when(attendanceService.findDay(TODAY)).thenReturn(new AttendanceDay(TODAY, List.of()));

        // when: 날짜 없이 출석 화면을 열음
        mockMvc.perform(get("/attendance").with(user("admin").roles("ADMIN")).locale(Locale.KOREAN))
                // then: 같은 출석부 화면에 수업 없음 안내와 날짜 이동을 제공하고 저장 폼은 표시하지 않음
                .andExpect(status().isOk())
                .andExpect(view().name("attendance/manage"))
                .andExpect(model().attribute("attendanceDate", TODAY))
                .andExpect(content().string(containsString("이 날짜에는 수업이 없습니다.")))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .doesNotContain("data-attendance-form", "data-attendance-submit"))
                .andExpect(content().string(containsString("href=\"/attendance?date=2026-09-11\"")));
        verify(attendanceService).findDay(TODAY);
        verify(attendanceService, never()).findRegister(org.mockito.ArgumentMatchers.anyLong(), any());
    }

    @Test
    void movingToAnotherDateOpensThatDatesLessonAndRosterDirectly() throws Exception {
        // given: 다음 날짜에는 ID와 학생 명단이 다른 수업 하나가 운영됨
        LocalDate nextDate = LESSON_DATE.plusDays(1);
        when(attendanceService.findDay(nextDate)).thenReturn(new AttendanceDay(nextDate, List.of(
                new LessonSummary(8L, nextDate, LocalTime.of(17, 0), 0, 1, 0, 0, 1)
        )));
        when(attendanceService.findRegister(8L, nextDate)).thenReturn(new AttendanceRegister(
                8L, nextDate, LocalTime.of(17, 0), 0,
                List.of(new StudentAttendance(20L, "다음날 학생", AttendanceState.UNRECORDED))
        ));

        // when: 날짜 이동 링크의 다음 날짜로 출석부를 요청
        mockMvc.perform(get("/attendance").param("date", nextDate.toString())
                        .with(user("admin").roles("ADMIN")))
                // then: 이전 수업을 유지하지 않고 선택 날짜의 수업과 학생을 바로 표시
                .andExpect(status().isOk())
                .andExpect(view().name("attendance/manage"))
                .andExpect(content().string(containsString("다음날 학생")))
                .andExpect(content().string(containsString(
                        "action=\"/attendance/lessons/8/occurrences/2026-09-03\"")));
        verify(attendanceService).findRegister(8L, nextDate);
        verify(attendanceService, never()).findRegister(LESSON_ID, LESSON_DATE);
    }

    @Test
    void existingMultipleLessonsRemainAccessibleOnTheSameRegisterPage() throws Exception {
        // given: 예외적으로 같은 날짜에 수업 두 개가 저장되어 있고 두 번째 수업을 직접 선택한 상태
        when(attendanceService.findDay(LESSON_DATE)).thenReturn(new AttendanceDay(LESSON_DATE, List.of(
                new LessonSummary(LESSON_ID, LESSON_DATE, LocalTime.of(16, 0), 5, 3, 1, 1, 1),
                new LessonSummary(8L, LESSON_DATE, LocalTime.of(17, 0), 0, 1, 0, 0, 1)
        )));
        when(attendanceService.findRegister(8L, LESSON_DATE)).thenReturn(new AttendanceRegister(
                8L, LESSON_DATE, LocalTime.of(17, 0), 0,
                List.of(new StudentAttendance(20L, "두번째 수업 학생", AttendanceState.UNRECORDED))
        ));

        // when: 두 번째 수업의 출석부로 진입
        mockMvc.perform(get("/attendance/lessons/8/occurrences/2026-09-02")
                        .with(user("admin").roles("ADMIN")))
                // then: 선택한 명단과 저장 대상을 유지하며 같은 페이지에서 다른 수업으로 이동 가능
                .andExpect(status().isOk())
                .andExpect(view().name("attendance/manage"))
                .andExpect(content().string(containsString("두번째 수업 학생")))
                .andExpect(content().string(containsString("href=\"" + PATH + "\"")))
                .andExpect(content().string(containsString(
                        "action=\"/attendance/lessons/8/occurrences/2026-09-02\"")));
    }

    @Test
    void scheduledLessonWithoutStudentsExplainsEmptyRosterOnRegisterPage() throws Exception {
        // given: 선택 날짜에 수업은 있지만 참여 학생이 없는 상태
        when(attendanceService.findRegister(LESSON_ID, LESSON_DATE)).thenReturn(new AttendanceRegister(
                LESSON_ID, LESSON_DATE, LocalTime.of(16, 0), 0, List.of()
        ));

        // when: 해당 날짜의 출석부를 열음
        mockMvc.perform(get("/attendance").param("date", LESSON_DATE.toString())
                        .with(user("admin").roles("ADMIN")).locale(Locale.KOREAN))
                // then: 수업은 유지하고 대상 학생 없음 안내를 제공하며 저장 폼을 표시하지 않음
                .andExpect(status().isOk())
                .andExpect(view().name("attendance/manage"))
                .andExpect(content().string(containsString("이 수업일의 출석 대상 학생이 없습니다.")))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .doesNotContain("data-attendance-form", "data-attendance-submit"));
    }

    @ParameterizedTest(name = "잘못된 날짜 {0}은 오늘로 대체하지 않고 거부한다")
    @ValueSource(strings = {"not-a-date", "2026-02-30"})
    void malformedDateIsRejectedWithoutQueryingAttendance(String date) throws Exception {
        // given: 형식이 틀리거나 실제로 존재하지 않는 날짜

        // when: 해당 날짜로 출석 목록을 요청
        mockMvc.perform(get("/attendance").param("date", date)
                        .with(user("admin").roles("ADMIN")))
                // then: 오늘 출석으로 대체하지 않고 no-store 400을 반환
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        verifyNoInteractions(attendanceService);
    }

    @ParameterizedTest(name = "지원 범위 밖 날짜 {0}은 400으로 응답한다")
    @ValueSource(strings = {"0999-12-31", "+10000-01-01"})
    void unsupportedDateReturnsBadRequest(String date) throws Exception {
        // given: 서비스가 거부하는 지원 연도 밖 날짜
        when(attendanceService.findDay(LocalDate.parse(date)))
                .thenThrow(new ScheduleValidationException(ScheduleValidationException.Reason.INVALID_ATTENDANCE));

        // when: 지원 범위 밖 날짜의 목록을 요청
        mockMvc.perform(get("/attendance").param("date", date)
                        .with(user("admin").roles("ADMIN")))
                // then: 오류 상세 노출 없이 no-store 400을 반환
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
    }

    @ParameterizedTest(name = "경계 날짜 {0}에서는 지원 범위를 벗어나는 이동을 표시하지 않는다")
    @ValueSource(strings = {"1000-01-01", "9999-12-31"})
    void boundaryDatesDoNotLinkOutsideSupportedRange(String value) throws Exception {
        // given: 조회 가능한 최소 또는 최대 날짜의 빈 수업 목록
        LocalDate date = LocalDate.parse(value);
        when(attendanceService.findDay(date)).thenReturn(new AttendanceDay(date, List.of()));

        // when: 경계 날짜로 출석 목록을 조회
        mockMvc.perform(get("/attendance").param("date", value)
                        .with(user("admin").roles("ADMIN")))
                // then: 범위 밖으로 이동하는 탐색 값과 링크를 제공하지 않음
                .andExpect(status().isOk())
                .andExpect(model().attribute(date.getYear() == 1000
                        ? "attendancePreviousDate" : "attendanceNextDate", nullValue()))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .doesNotContain("date=0999-12-31", "date=+10000-01-01"));
    }

    @Test
    void parentCannotReadDailyAttendance() throws Exception {
        // given: 날짜별 출석 URL을 알고 있는 학부모

        // when: 학부모 권한으로 특정 날짜 목록을 요청
        mockMvc.perform(get("/attendance").param("date", LESSON_DATE.toString())
                        .with(user("parent").roles("PARENT")))
                // then: 출석 조회 없이 접근을 거부
                .andExpect(status().isForbidden());
        verifyNoInteractions(attendanceService);
    }

    @Test
    void anonymousUserCannotReadDailyAttendance() throws Exception {
        // given: 로그인하지 않은 방문자

        // when: 날짜별 출석 목록을 요청
        mockMvc.perform(get("/attendance"))
                // then: 출석 조회 없이 로그인 페이지로 이동
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
        verifyNoInteractions(attendanceService);
    }

    @Test
    void registerOffersDateNavigationAndPlacesHomeLinkAfterRoster() throws Exception {
        // given: 수정 가능한 과거 수업의 출석부

        // when: 출석부를 조회
        mockMvc.perform(get(PATH).with(user("admin").roles("ADMIN")).locale(Locale.KOREAN))
                // then: 날짜를 바로 이동할 수 있고 홈 버튼은 명단 아래에 위치하며 목록 복귀 단계가 없음
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("href=\"/attendance?date=2026-09-01\"")))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .doesNotContain("같은 날짜 수업 목록"))
                .andExpect(content().string(stringContainsInOrder(
                        "data-attendance-student", "data-attendance-submit", "admin-page-actions", "홈으로 돌아가기"
                )));
    }

    @ParameterizedTest(name = "미래 출석부 {0}은 조회만 허용한다")
    @ValueSource(strings = {"/attendance?date=2026-09-11", "/attendance/lessons/7/occurrences/2026-09-11"})
    void futureRegisterIsReadOnlyAndHasNoSaveOrBulkAction(String path) throws Exception {
        // given: 내일 열릴 수업과 출석을 입력하지 않은 학생
        LocalDate tomorrow = TODAY.plusDays(1);
        when(attendanceService.findRegister(LESSON_ID, tomorrow)).thenReturn(new AttendanceRegister(
                LESSON_ID, tomorrow, LocalTime.of(16, 0), 0,
                List.of(new StudentAttendance(11L, "예정 학생", AttendanceState.UNRECORDED))
        ));

        // when: 미래 수업의 출석부를 조회
        mockMvc.perform(get(path)
                        .with(user("admin").roles("ADMIN")))
                // then: 명단을 조회하되 상태 입력은 비활성화하고 저장과 일괄 변경을 제공하지 않음
                .andExpect(status().isOk())
                .andExpect(model().attribute("attendanceReadOnly", true))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .contains("예정 학생")
                        .containsPattern("<fieldset\\b[^>]*disabled")
                        .doesNotContain("data-attendance-form", "data-attendance-submit", "data-attendance-unrecorded-present"));
    }

    @ParameterizedTest(name = "{0}은 출석부를 조회할 수 있다")
    @ValueSource(strings = {"ADMIN", "COACH"})
    void staffCanOpenRegisterWithAccessibleThreeStateControls(String role) throws Exception {
        // given: 출석·결석·미입력 학생이 포함된 실제 수업일 출석부

        // when: 출석 권한이 있는 현재 역할로 출석부를 조회
        mockMvc.perform(get(PATH)
                        .with(user("staff").roles(role))
                        .locale(Locale.KOREAN))
                // then: no-store·CSRF 폼과 짧은 저장 문구를 제공하고 출석·결석·미입력 순서를 유지
                .andExpect(status().isOk())
                .andExpect(view().name("attendance/manage"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("김출석")))
                .andExpect(content().string(containsString("이결석")))
                .andExpect(content().string(containsString("박미입력")))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(containsString("href=\"/css/attendance.css\"")))
                .andExpect(content().string(containsString("src=\"/js/attendance-form.js\"")))
                .andExpect(content().string(containsString("data-attendance-student=\"true\"")))
                .andExpect(content().string(containsString(
                        "data-unchanged-message=\"변경할 출석 상태를\n선택해 주세요.\""
                )))
                .andExpect(content().string(containsString(
                        "data-pending-message=\"선택한 변경사항이 아직 저장되지 않았습니다.\""
                )))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .containsPattern("<button\\b[^>]*data-attendance-submit[^>]*>\\s*저장\\s*</button>"))
                .andExpect(content().string(stringContainsInOrder(
                        "attendance-11-present",
                        "attendance-11-absent",
                        "attendance-11-unrecorded",
                        "attendance-12-present",
                        "attendance-12-absent",
                        "attendance-12-unrecorded",
                        "attendance-13-present",
                        "attendance-13-absent",
                        "attendance-13-unrecorded"
                )));
        verify(attendanceService).findRegister(LESSON_ID, LESSON_DATE);
    }

    @Test
    void parentCannotReadAttendanceRegister() throws Exception {
        // given: 출석부 URL을 알고 있는 PARENT 사용자

        // when: PARENT 권한으로 출석부를 조회
        mockMvc.perform(get(PATH).with(user("parent").roles("PARENT")))
                // then: 서비스 호출 전에 접근을 거부하고 접근 거부 화면으로 전달
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
        verifyNoInteractions(attendanceService);
    }

    @Test
    void parentCannotWriteAttendance() throws Exception {
        // given: 유효한 CSRF 토큰과 출석 일괄 입력을 갖춘 PARENT 사용자

        // when: PARENT가 직접 출석 저장 URL로 요청
        mockMvc.perform(post(PATH)
                        .with(user("parent").roles("PARENT"))
                        .with(csrf())
                        .param("expectedRevision", "5")
                        .param("entries[0].childId", "11")
                        .param("entries[0].state", "PRESENT"))
                // then: 보안 계층에서 쓰기를 거부하고 출석 서비스는 호출하지 않음
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
        verify(attendanceService, never()).save(
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void anonymousUserIsRedirectedToLogin() throws Exception {
        // given: 로그인하지 않은 출석부 방문자

        // when: 보호된 출석부 URL을 조회
        mockMvc.perform(get(PATH))
                // then: 출석부 내용을 노출하지 않고 로그인 화면으로 이동
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
        verifyNoInteractions(attendanceService);
    }

    @ParameterizedTest(name = "{0}은 세 상태를 한 요청으로 저장할 수 있다")
    @ValueSource(strings = {"ADMIN", "COACH"})
    void staffCanSaveAllThreeStatesInOnePost(String role) throws Exception {
        // given: 최신 revision과 전체 학생 명단을 가진 출석부 입력
        RecurringLessonAttendanceCommand expectedCommand = command();

        // when: 출석·결석·미입력을 유효한 CSRF 토큰과 함께 한 번에 제출
        mockMvc.perform(post(PATH)
                        .with(user("staff").roles(role))
                        .with(csrf())
                        .param("expectedRevision", "5")
                        .param("entries[0].childId", "11")
                        .param("entries[0].state", "PRESENT")
                        .param("entries[1].childId", "12")
                        .param("entries[1].state", "ABSENT")
                        .param("entries[2].childId", "13")
                        .param("entries[2].state", "UNRECORDED"))
                // then: 하나의 일괄 명령으로 저장하고 같은 출석부 GET으로 이동
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(PATH))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        verify(attendanceService).save(LESSON_ID, LESSON_DATE, 5L, expectedCommand);
    }

    @Test
    void saveRequiresCsrfToken() throws Exception {
        // given: CSRF 토큰이 없는 유효한 출석 일괄 입력

        // when: ADMIN이 토큰 없이 출석 저장을 요청
        mockMvc.perform(post(PATH)
                        .with(user("admin").roles("ADMIN"))
                        .param("expectedRevision", "5")
                        .param("entries[0].childId", "11")
                        .param("entries[0].state", "PRESENT"))
                // then: 보안 계층에서 요청을 거부하고 출석 서비스는 호출하지 않음
                .andExpect(status().isForbidden());
        verify(attendanceService, never()).save(
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void staleSaveRendersLatestRegisterWithConflictStatus() throws Exception {
        // given: 다른 사용자가 먼저 저장해 제출 revision이 오래된 출석부
        doThrow(new ScheduleValidationException(
                ScheduleValidationException.Reason.ATTENDANCE_STALE
        )).when(attendanceService).save(
                LESSON_ID,
                LESSON_DATE,
                5L,
                command()
        );
        when(attendanceService.findRegister(LESSON_ID, LESSON_DATE))
                .thenReturn(register(6L));

        // when: ADMIN이 오래된 전체 명단을 저장
        mockMvc.perform(post(PATH)
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .locale(Locale.KOREAN)
                        .param("expectedRevision", "5")
                        .param("entries[0].childId", "11")
                        .param("entries[0].state", "PRESENT")
                        .param("entries[1].childId", "12")
                        .param("entries[1].state", "ABSENT")
                        .param("entries[2].childId", "13")
                        .param("entries[2].state", "UNRECORDED"))
                // then: 최신 revision으로 다시 그리고 조용히 덮어쓰지 않는 409를 반환
                .andExpect(status().isConflict())
                .andExpect(view().name("attendance/manage"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("다른 사용자가 먼저 출석을 변경했습니다.")))
                .andExpect(content().string(containsString("value=\"6\"")));
    }

    @Test
    void malformedFormIsRejectedWithoutSaving() throws Exception {
        // given: 상태 값이 누락된 변조 출석 요청과 서버의 최신 출석부

        // when: ADMIN이 불완전한 전체 명단을 제출
        mockMvc.perform(post(PATH)
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .locale(Locale.KOREAN)
                        .param("expectedRevision", "5")
                        .param("entries[0].childId", "11"))
                // then: 최신 명단을 다시 표시하는 no-store 400이며 저장은 실행하지 않음
                .andExpect(status().isBadRequest())
                .andExpect(view().name("attendance/manage"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("출석 정보를 다시 확인해 주세요.")));
        verify(attendanceService, never()).save(
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()
        );
    }

    @Test
    void missingRosterEntryIsRejectedWithoutPartialSave() throws Exception {
        // given: 실제 세 학생 중 마지막 학생이 누락된 전체 명단 요청
        RecurringLessonAttendanceCommand missingRoster = new RecurringLessonAttendanceCommand(
                List.of(
                        new RecurringLessonAttendanceCommand.Entry(
                                11L,
                                AttendanceState.PRESENT
                        ),
                        new RecurringLessonAttendanceCommand.Entry(
                                12L,
                                AttendanceState.ABSENT
                        )
                )
        );
        doThrow(new ScheduleValidationException(
                ScheduleValidationException.Reason.ATTENDANCE_ROSTER_MISMATCH
        )).when(attendanceService).save(LESSON_ID, LESSON_DATE, 5L, missingRoster);

        // when: ADMIN이 누락된 명단을 제출
        mockMvc.perform(post(PATH)
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .locale(Locale.KOREAN)
                        .param("expectedRevision", "5")
                        .param("entries[0].childId", "11")
                        .param("entries[0].state", "PRESENT")
                        .param("entries[1].childId", "12")
                        .param("entries[1].state", "ABSENT"))
                // then: 일부 저장 없이 최신 전체 명단을 표시하는 400을 반환
                .andExpect(status().isBadRequest())
                .andExpect(view().name("attendance/manage"))
                .andExpect(content().string(containsString("박미입력")));
        verify(attendanceService).save(LESSON_ID, LESSON_DATE, 5L, missingRoster);
    }

    @Test
    void duplicateRosterEntryIsRejectedWithoutPartialSave() throws Exception {
        // given: 같은 학생 ID가 두 번 포함된 변조 출석 명단
        RecurringLessonAttendanceCommand duplicateRoster = new RecurringLessonAttendanceCommand(
                List.of(
                        new RecurringLessonAttendanceCommand.Entry(
                                11L,
                                AttendanceState.PRESENT
                        ),
                        new RecurringLessonAttendanceCommand.Entry(
                                11L,
                                AttendanceState.ABSENT
                        ),
                        new RecurringLessonAttendanceCommand.Entry(
                                13L,
                                AttendanceState.UNRECORDED
                        )
                )
        );
        doThrow(new ScheduleValidationException(
                ScheduleValidationException.Reason.INVALID_ATTENDANCE
        )).when(attendanceService).save(LESSON_ID, LESSON_DATE, 5L, duplicateRoster);

        // when: ADMIN이 중복 학생이 있는 명단을 제출
        mockMvc.perform(post(PATH)
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf())
                        .locale(Locale.KOREAN)
                        .param("expectedRevision", "5")
                        .param("entries[0].childId", "11")
                        .param("entries[0].state", "PRESENT")
                        .param("entries[1].childId", "11")
                        .param("entries[1].state", "ABSENT")
                        .param("entries[2].childId", "13")
                        .param("entries[2].state", "UNRECORDED"))
                // then: 일부 저장 없이 권위 있는 최신 명단을 표시하는 400을 반환
                .andExpect(status().isBadRequest())
                .andExpect(view().name("attendance/manage"))
                .andExpect(content().string(containsString("출석 정보를 다시 확인해 주세요.")));
        verify(attendanceService).save(LESSON_ID, LESSON_DATE, 5L, duplicateRoster);
    }

    @Test
    void bulkActionOnlyChangesCurrentlyUnrecordedRowsLocally() throws Exception {
        // given: 출석부의 미입력 일괄 출석 브라우저 스크립트
        ClassPathResource script = new ClassPathResource("static/js/attendance-form.js");

        // when: 브라우저에 제공되는 스크립트 원문을 확인
        String source = script.getContentAsString(StandardCharsets.UTF_8);

        // then: 현재 미입력 행만 골라 로컬 PRESENT 선택으로 바꾸고 자동 제출하지 않음
        assertThat(source)
                .contains("selectedState(row) !== 'UNRECORDED'")
                .contains(".attendance-state-input[value=\"PRESENT\"]")
                .contains("present.checked = true")
                .doesNotContain("form.submit()", "form.requestSubmit()");
    }

    @Test
    void unknownLessonReturnsSafeNotFoundPage() throws Exception {
        // given: 존재하지 않는 수업 ID의 출석부 경로
        when(attendanceService.findRegister(LESSON_ID, LESSON_DATE))
                .thenThrow(new ScheduleNotFoundException());

        // when: ADMIN이 해당 출석부를 조회
        mockMvc.perform(get(PATH).with(user("admin").roles("ADMIN")))
                // then: 내부 정보 없이 no-store 404 화면을 반환
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
    }

    private static AttendanceRegister register(long revision) {
        return new AttendanceRegister(
                LESSON_ID,
                LESSON_DATE,
                LocalTime.of(16, 0),
                revision,
                List.of(
                        new StudentAttendance(11L, "김출석", AttendanceState.PRESENT),
                        new StudentAttendance(12L, "이결석", AttendanceState.ABSENT),
                        new StudentAttendance(13L, "박미입력", AttendanceState.UNRECORDED)
                )
        );
    }

    private static RecurringLessonAttendanceCommand command() {
        return new RecurringLessonAttendanceCommand(List.of(
                new RecurringLessonAttendanceCommand.Entry(11L, AttendanceState.PRESENT),
                new RecurringLessonAttendanceCommand.Entry(12L, AttendanceState.ABSENT),
                new RecurringLessonAttendanceCommand.Entry(13L, AttendanceState.UNRECORDED)
        ));
    }
}
