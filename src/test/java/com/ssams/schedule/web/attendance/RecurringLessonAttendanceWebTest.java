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
import com.ssams.schedule.application.RecurringLessonAttendanceService.AttendanceRegister;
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
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.stringContainsInOrder;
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

    @BeforeEach
    void provideRegisterByDefault() {
        reset(attendanceService);
        when(attendanceService.findRegister(LESSON_ID, LESSON_DATE))
                .thenReturn(register(5L));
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
