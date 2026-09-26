package com.ssams.swim.web;

import com.ssams.account.application.AccountSettingsService;
import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.auth.config.SecurityConfig;
import com.ssams.child.application.ChildRecordSelectionService;
import com.ssams.child.domain.ChildStatus;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.auth.web.RoleBasedAuthenticationSuccessHandler;
import com.ssams.auth.web.SafeAccessDeniedHandler;
import com.ssams.auth.web.SafeAuthenticationEntryPoint;
import com.ssams.auth.web.SafeAuthenticationFailureHandler;
import com.ssams.global.i18n.LanguageSession;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SafeHtmlNotFoundForwarder;
import com.ssams.swim.application.IntervalRecordService;
import com.ssams.swim.application.SwimRecordNotFoundException;
import com.ssams.swim.application.SwimRecordValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@WebMvcTest(IntervalRecordController.class)
@Import({SecurityConfig.class, RoleBasedAuthenticationSuccessHandler.class, SafeAccessDeniedHandler.class,
        SafeAuthenticationEntryPoint.class, SafeAuthenticationFailureHandler.class,
        SafeHtmlNotFoundForwarder.class, LocalizedMessages.class})
class IntervalRecordWebTest {

    private static final String PATH = "/records/interval";
    private static final String SESSION_ID = "826b2d04-c3b3-4573-bfba-a3b58d305a2a";
    private static final long LARGE_ID = 9_007_199_254_740_993L;
    private static final LocalDate DATE = LocalDate.of(2026, 9, 12);
    private static final Instant COMPLETED_AT = Instant.parse("2026-09-12T01:20:00Z");
    private static final IntervalRecordService.Config CONFIG =
            new IntervalRecordService.Config(50, "자유형", 90_000, 3);
    @Autowired MockMvc mvc;
    @MockitoBean UserDetailsService users;
    @MockitoBean LanguageSession languageSession;
    @MockitoBean AccountSettingsService languagePreference;
    @MockitoBean IntervalRecordService results;
    @MockitoBean ChildRecordSelectionService children;
    @MockitoBean AppUserRepository appUserRepository;

    @BeforeEach
    void allowActiveTestAccounts() {
        when(appUserRepository.existsByIdAndStatus(anyLong(), any(UserStatus.class))).thenReturn(true);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "COACH"})
    void staffSaveWithTheirAccountAsAuthorAndReceiveStringIdWithoutCaching(String role) throws Exception {
        // given: 큰 학생 ID가 포함된 완료 세션과 로그인한 관리자 또는 강사
        when(results.save(eq(42L), any())).thenReturn(LARGE_ID);

        // when: CSRF 토큰을 포함해 결과 저장을 요청
        var result = mvc.perform(post(PATH).with(user(principal(role))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(payload()));

        // then: 로그인 계정으로 전달하고 숫자 정밀도를 잃지 않은 결과 링크와 캐시 금지를 반환
        result.andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(Long.toString(LARGE_ID)))
                .andExpect(jsonPath("$.url").value(PATH + "/" + LARGE_ID))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        verify(results).save(eq(42L), argThat(command -> command.clientSessionId().equals(SESSION_ID)
                && command.completedAt() == COMPLETED_AT.toEpochMilli()
                && command.config().equals(CONFIG)
                && command.students().getFirst().id().equals(Long.toString(LARGE_ID))
                && command.students().getFirst().records().getFirst().status().equals("complete")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"missingConfig", "nullStudent", "nullRound", "emptyStudents", "missingInterval", "invalidTimestamp", "malformedJson"})
    void malformedOrIncompleteResultIsRejectedBeforeSaving(String scenario) throws Exception {
        // given: JSON 문법 또는 필수 중첩 값이 잘못된 결과 요청
        String invalid = switch (scenario) {
            case "missingConfig" -> payload().replace("\"config\":", "\"ignoredConfig\":");
            case "nullStudent" -> payload().replaceFirst("\"students\":.*", "\"students\":[null]}");
            case "nullRound" -> payload().replaceFirst("\"records\":.*", "\"records\":[null]}]}");
            case "emptyStudents" -> payload().replaceFirst("\"students\":.*", "\"students\":[]}");
            case "missingInterval" -> payload().replace("\"interval\":90000", "\"interval\":null");
            case "invalidTimestamp" -> payload().replace("\"start\":" + (COMPLETED_AT.toEpochMilli() - 45_678), "\"start\":\"bad\"");
            default -> "{";
        };

        // when: 로그인한 강사가 해당 결과를 저장
        var result = mvc.perform(post(PATH).with(user(principal("COACH"))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(invalid));

        // then: 저장 서비스에 전달하지 않고 입력 오류와 캐시 금지를 반환
        result.andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        verifyNoInteractions(results);
    }

    @Test
    void changedDuplicateSessionReturnsConflictWithoutExposingSubmittedValues() throws Exception {
        // given: 같은 세션 ID로 다른 결과를 재제출한 요청
        when(results.save(eq(42L), any())).thenThrow(new SwimRecordValidationException(
                SwimRecordValidationException.Reason.SUBMISSION_CONFLICT));

        // when: 해당 결과의 저장을 요청
        var result = mvc.perform(post(PATH).with(user(principal("COACH"))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(payload()));

        // then: 중복 결과를 덮어쓰지 않았음을 충돌 응답으로 알려주며 입력값을 노출하지 않음
        String body = result.andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).contains("이미 저장된 세션과 결과가 다릅니다.").doesNotContain(SESSION_ID, Long.toString(LARGE_ID));
    }

    @Test
    void invalidSessionReturnsBadRequestWithoutCaching() throws Exception {
        // given: 형식은 맞지만 학생 또는 측정 데이터가 유효하지 않은 세션
        when(results.save(eq(42L), any())).thenThrow(new SwimRecordValidationException(
                SwimRecordValidationException.Reason.INVALID_STUDENT));

        // when: 해당 결과의 저장을 요청
        var result = mvc.perform(post(PATH).with(user(principal("COACH"))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(payload()));

        // then: 입력 오류를 반환하고 결과를 캐시하지 않음
        result.andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "COACH"})
    void staffCanFilterSharedHistoryByDateAndStudentWithPreservedPagination(String role) throws Exception {
        // given: 여러 강사가 같은 날짜에 저장하여 앞뒤 페이지가 있는 공유 내역
        var history = new PageImpl<>(List.of(summary(91L), summary(92L)), PageRequest.of(1, 2), 5);
        when(results.findHistory(42L, 1, DATE, "김 & 이")).thenReturn(history);

        // when: 훈련 날짜와 학생 이름 및 페이지를 지정해 인터벌 내역을 조회
        var result = mvc.perform(get(PATH).with(user(principal(role))).param("performedOn", DATE.toString()).param("page", "1").param("childName", "  김 & 이  "));

        // then: 종료 시각 없이 세션 조건을 표시하고 날짜와 학생 검색어가 유지되는 페이지 링크 및 캐시 금지 제공
        String html = result.andExpect(status().isOk()).andExpect(view().name("swim/interval/manage"))
                .andExpect(model().attribute("sessionHistory", history))
                .andExpect(model().attribute("historyPerformedOn", DATE))
                .andExpect(model().attribute("historyChildName", "김 & 이"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("세션 #91", "세션 #92", PATH + "/91", PATH + "/92", "1:30 × 3회", "5명",
                "?page=0&amp;performedOn=2026-09-12&amp;childName=%EA%B9%80+%26+%EC%9D%B4", "?page=2&amp;performedOn=2026-09-12&amp;childName=%EA%B9%80+%26+%EC%9D%B4")
                .doesNotContain("종료", "2026-09-12 10:20", "CSV", "수정·삭제", "저장한 결과", "submissionToken", "interval-record-form.js");
        verify(results).findHistory(42L, 1, DATE, "김 & 이");
    }

    @Test
    void historyWithoutDateShowsAllDatesAndAnEmptyState() throws Exception {
        // given: 저장된 세션이 없는 상태
        when(results.findHistory(42L, 0, null, "")).thenReturn(new PageImpl<>(List.of()));

        // when: 날짜를 선택하지 않고 저장 내역을 조회
        var result = mvc.perform(get(PATH).with(user(principal("COACH"))));

        // then: 전체 날짜를 조회하고 저장 결과가 없음을 안내
        result.andExpect(status().isOk())
                .andExpect(content().string(containsString("저장된 세션 결과가 없습니다.")))
                .andExpect(content().string(containsString("전체 보기")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        verify(results).findHistory(42L, 0, null, "");
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-13-01", "not-a-date"})
    void invalidHistoryDateReturnsBadRequestWithoutQueryingResults(String date) throws Exception {
        // given: 달력 날짜로 해석할 수 없는 수행일

        // when: 잘못된 날짜를 넣어 저장 결과 내역을 조회
        var result = mvc.perform(get(PATH).with(user(principal("COACH"))).param("performedOn", date));

        // then: 서비스 조회 없이 입력 오류와 캐시 금지를 반환
        result.andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        verifyNoInteractions(results);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "COACH"})
    void detailPreservesStudentOrderAndOnlyRendersElapsedTimesAndCompletionStates(String role) throws Exception {
        // given: 완주·미출발·미완주 기록과 이름에 특수문자가 있는 저장 결과
        when(results.find(42L, 91L)).thenReturn(detail());

        // when: 강사 또는 관리자가 공유 결과 표를 조회
        var result = mvc.perform(get(PATH + "/91").with(user(principal(role))));

        // then: 저장한 순서·경과 시간·완주 평균을 표시하고 이름을 이스케이프하며 종료 시각과 실제 회차 시각은 노출하지 않음
        String html = result.andExpect(status().isOk()).andExpect(view().name("swim/interval/session-result"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("학생별 전체 기록", "&lt;script&gt;김학생&lt;/script&gt; &amp; 친구", "00:45.6", "미출발", "미완주", "평균",
                "?page=0&amp;performedOn=2026-09-12")
                .doesNotContain("종료", "2026-09-12 10:20", "<script>김학생</script>", "출발 시각", "도착 시각", "CSV", "수정", "직전 입력",
                        Long.toString(COMPLETED_AT.toEpochMilli()), Long.toString(COMPLETED_AT.toEpochMilli() - 45_678));
        assertThat(html.indexOf("&lt;script&gt;김학생")).isLessThan(html.indexOf("이학생"));
        verify(results).find(42L, 91L);
    }

    @Test
    void missingResultReturnsNotFoundWithoutCaching() throws Exception {
        // given: 해당 결과가 존재하지 않는 상태
        when(results.find(42L, 99L)).thenThrow(new SwimRecordNotFoundException());

        // when: 해당 결과 주소를 직접 조회
        var result = mvc.perform(get(PATH + "/99").with(user(principal("COACH"))));

        // then: 개인정보 없이 공통 404와 캐시 금지를 반환
        result.andExpect(status().isNotFound()).andExpect(view().name("error/404"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        verify(results).find(42L, 99L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/91"})
    void parentCannotReadStaffResultPages(String suffix) throws Exception {
        // given: 자녀 전용 화면을 이용해야 하는 학부모 계정

        // when: 저장 내역 또는 결과 표를 요청
        var result = mvc.perform(get(PATH + suffix).with(user("parent").roles("PARENT")));

        // then: 저장 결과를 조회하지 않고 접근을 거부
        result.andExpect(status().isForbidden());
        verifyNoInteractions(results);
    }

    @Test
    void parentCannotSaveResultsEvenWithCsrfToken() throws Exception {
        // given: CSRF 토큰이 있지만 강사 권한이 없는 학부모 계정

        // when: 인터벌 결과 저장을 요청
        var result = mvc.perform(post(PATH).with(user("parent").roles("PARENT")).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(payload()));

        // then: 저장 서비스를 호출하지 않고 접근을 거부
        result.andExpect(status().isForbidden());
        verifyNoInteractions(results);
    }

    @Test
    void savingWithoutCsrfTokenIsForbidden() throws Exception {
        // given: 강사 계정과 CSRF 토큰이 없는 결과 요청

        // when: 세션 결과를 저장
        var result = mvc.perform(post(PATH).with(user(principal("COACH")))
                .contentType(MediaType.APPLICATION_JSON).content(payload()));

        // then: 토큰 확인에서 차단하여 저장하지 않음
        result.andExpect(status().isForbidden());
        verifyNoInteractions(results);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/91"})
    void anonymousHistoryRequestsRequireLogin(String suffix) throws Exception {
        // given: 인증되지 않은 요청

        // when: 저장 내역 또는 결과 표를 조회
        var result = mvc.perform(get(PATH + suffix));

        // then: 저장 결과를 조회하지 않고 로그인 화면으로 이동
        result.andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login"));
        verifyNoInteractions(results);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "COACH"})
    void bothStaffRolesSeeActiveStudentsAndAccountScopeWithoutLoadingRecords(String role) throws Exception {
        // given: 타이머를 사용할 관리자 또는 강사와 활성 학생 두 명
        var students = List.of(
                new ChildRecordSelectionService.Option(11, "김활성", ChildStatus.ACTIVE),
                new ChildRecordSelectionService.Option(9_007_199_254_740_993L, "이활성", ChildStatus.ACTIVE));
        when(children.findActiveChildren()).thenReturn(students);

        // when: 레인 인터벌 진행 화면을 조회
        var result = mvc.perform(get(PATH + "/session").with(user(principal(role))).locale(Locale.KOREAN));

        // then: 활성 학생 ID·이름과 계정 구분값을 제공하고 기록 조회 없이 캐시를 금지
        result.andExpect(status().isOk())
                .andExpect(view().name("swim/interval/session"))
                .andExpect(model().attribute("sessionStudents", students))
                .andExpect(model().attribute("sessionOwnerId", 42L))
                .andExpect(model().attribute("recordReturnTo", PATH + "/session"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("레인 인터벌")))
                .andExpect(content().string(containsString("data-session-owner=\"42\"")))
                .andExpect(content().string(containsString("<option value=\"11\">김활성</option>")))
                .andExpect(content().string(containsString("<option value=\"9007199254740993\">이활성</option>")))
                .andExpect(content().string(containsString("/js/interval-session.js")));
        verify(children).findActiveChildren();
        verifyNoInteractions(results);
    }

    @Test
    void sessionEscapesStudentNamesBeforePassingThemToTheBrowser() throws Exception {
        // given: HTML 태그와 특수문자가 포함된 활성 학생 이름
        when(children.findActiveChildren()).thenReturn(List.of(
                new ChildRecordSelectionService.Option(11, "<script>학생</script> & 친구", ChildStatus.ACTIVE)));

        // when: 강사가 인터벌 진행 화면을 조회
        String html = mvc.perform(get(PATH + "/session").with(user(principal("COACH"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then: 학생 이름을 실행 가능한 태그 없이 이스케이프한 선택지로 전달
        assertThat(html).contains("<option value=\"11\">&lt;script&gt;학생&lt;/script&gt; &amp; 친구</option>")
                .doesNotContain("<script>학생</script>");
        verifyNoInteractions(results);
    }

    @Test
    void sessionRendersAnEmptyRosterWhenThereAreNoActiveStudents() throws Exception {
        // given: 활성 학생이 없는 상태
        when(children.findActiveChildren()).thenReturn(List.of());

        // when: 관리자가 인터벌 진행 화면을 조회
        var result = mvc.perform(get(PATH + "/session").with(user(principal("ADMIN"))))
                .andExpect(status().isOk()).andReturn();

        // then: 예시 학생으로 대체하지 않고 빈 학생 목록을 화면에 전달
        assertThat(result.getModelAndView().getModel().get("sessionStudents")).isEqualTo(List.of());
        var roster = Pattern.compile("<select[^>]*id=\"session-students\"[^>]*>([\\s\\S]*?)</select>")
                .matcher(result.getResponse().getContentAsString());
        assertThat(roster.find()).isTrue();
        assertThat(roster.group(1)).doesNotContain("<option");
        verify(children).findActiveChildren();
        verifyNoInteractions(results);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/history", "/students", "/91/edit", "/91/delete", "/session/results", "/session/results/91"})
    void removedManualRegistrationAndSeparateHistoryRoutesAreNotAvailable(String suffix) throws Exception {
        // given: 직접 등록과 별도 저장 내역 화면이 제거된 상태

        // when: 강사가 이전 주소를 조회
        var result = mvc.perform(get(PATH + suffix).with(user(principal("COACH"))));

        // then: 기존 기능으로 이어지지 않고 404를 반환
        result.andExpect(status().isNotFound());
        verifyNoInteractions(results, children);
    }

    @Test
    void oldFormSubmissionCannotCreateRecords() throws Exception {
        // given: 직접 등록에 쓰였던 폼 값과 유효한 강사 및 CSRF

        // when: 이전 방식으로 인터벌을 등록
        var result = mvc.perform(post(PATH).with(user(principal("COACH"))).with(csrf())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("performedOn", "2026-09-12").param("childIds", "12")
                .param("targetInterval", "1:30").param("plannedRepetitions", "6"));

        // then: JSON 측정 결과만 지원하므로 예전 폼은 서비스 호출 없이 거부
        result.andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(results, children);
    }

    private static String payload() {
        return "{\"clientSessionId\":\"" + SESSION_ID + "\",\"completedAt\":" + COMPLETED_AT.toEpochMilli()
                + ",\"config\":{\"distance\":50,\"stroke\":\"자유형\",\"interval\":90000,\"repetitions\":3},"
                + "\"students\":[{\"id\":\"" + LARGE_ID + "\",\"records\":[{\"status\":\"complete\",\"start\":"
                + (COMPLETED_AT.toEpochMilli() - 45_678) + ",\"finish\":" + COMPLETED_AT.toEpochMilli()
                + "},{\"status\":\"dns\",\"start\":null,\"finish\":null},{\"status\":\"dnf\",\"start\":"
                + COMPLETED_AT.toEpochMilli() + ",\"finish\":null}]}]}";
    }

    private static IntervalRecordService.Summary summary(long id) {
        return new IntervalRecordService.Summary(id, DATE, COMPLETED_AT, CONFIG, 5);
    }

    private static IntervalRecordService.Detail detail() {
        var rows = List.of(new IntervalRecordService.RoundResult("complete", COMPLETED_AT.toEpochMilli() - 45_678,
                        COMPLETED_AT.toEpochMilli(), 45_678L),
                new IntervalRecordService.RoundResult("dns", null, null, null),
                new IntervalRecordService.RoundResult("dnf", COMPLETED_AT.toEpochMilli(), null, null));
        return new IntervalRecordService.Detail(91L, DATE, COMPLETED_AT, CONFIG, List.of(
                new IntervalRecordService.StudentResult(Long.toString(LARGE_ID), "<script>김학생</script> & 친구", rows, 45_678L),
                new IntervalRecordService.StudentResult("12", "이학생", rows, null)));
    }

    private static SsamsPrincipal principal(String role) {
        AppUser staff = role.equals("ADMIN") ? AppUser.createAdmin("admin", "encoded", "관리자")
                : AppUser.createCoach("coach", "encoded", "강사");
        ReflectionTestUtils.setField(staff, "id", 42L);
        return SsamsPrincipal.from(staff);
    }
}
