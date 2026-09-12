package com.ssams.swim.web;

import com.ssams.account.application.AccountLanguagePreferenceService;
import com.ssams.account.domain.AppUser;
import com.ssams.auth.config.SecurityConfig;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.auth.web.RoleBasedAuthenticationSuccessHandler;
import com.ssams.auth.web.SafeAccessDeniedHandler;
import com.ssams.auth.web.SafeAuthenticationEntryPoint;
import com.ssams.auth.web.SafeAuthenticationFailureHandler;
import com.ssams.child.application.ChildRecordSelectionService;
import com.ssams.child.domain.ChildStatus;
import com.ssams.global.i18n.LanguageSession;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SafeHtmlNotFoundForwarder;
import com.ssams.swim.application.IntervalRecordService;
import com.ssams.swim.application.SwimRecordNotFoundException;
import com.ssams.swim.application.SwimRecordValidationException;
import com.ssams.swim.domain.IntervalStroke;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import({SecurityConfig.class, RoleBasedAuthenticationSuccessHandler.class, SafeAccessDeniedHandler.class,
        SafeAuthenticationEntryPoint.class, SafeAuthenticationFailureHandler.class,
        SafeHtmlNotFoundForwarder.class, LocalizedMessages.class})
@WebMvcTest(IntervalRecordController.class)
class IntervalRecordWebTest {

    private static final String PATH = "/records/interval";
    private static final String TOKEN = "672e5b1a-3779-4d1e-bb41-e8d7e040d155";
    private static final LocalDate DATE = LocalDate.of(2026, 9, 3);
    @Autowired MockMvc mvc;
    @MockitoBean UserDetailsService users;
    @MockitoBean LanguageSession languageSession;
    @MockitoBean AccountLanguagePreferenceService languagePreference;
    @MockitoBean IntervalRecordService records;
    @MockitoBean ChildRecordSelectionService children;

    @BeforeEach
    void prepareRecords() {
        when(records.today()).thenReturn(DATE);
        when(records.findStudents(DATE)).thenReturn(List.of(
                new ChildRecordSelectionService.Option(11, "김활성", ChildStatus.ACTIVE),
                new ChildRecordSelectionService.Option(12, "이활성", ChildStatus.ACTIVE)));
        when(records.findStudents(null)).thenThrow(new SwimRecordValidationException(SwimRecordValidationException.Reason.INVALID_INPUT));
        when(records.find(91L)).thenReturn(detail(91, ChildStatus.ACTIVE));
        when(records.findHistory(0, null, "", null, null)).thenReturn(new PageImpl<>(List.of(detail(91, ChildStatus.ACTIVE))));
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
        verifyNoInteractions(records);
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
        verifyNoInteractions(records);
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
        verifyNoInteractions(records);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "COACH"})
    void bothStaffRolesSeeEightStrokesFourDistancesAndActiveStudentSelection(String role) throws Exception {
        // given: 공통 기록 영역을 이용할 수 있는 관리자 또는 강사와 활성 학생 두 명

        // when: 인터벌 신규 입력 화면을 조회
        var result = mvc.perform(get(PATH).with(user(principal(role))).locale(Locale.KOREAN))
                .andExpect(status().isOk()).andExpect(view().name("swim/interval/manage"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();

        // then: 종목·거리 선택, m:ss 안내, 학생 체크박스, CSRF와 신규 제출 토큰을 제공하고 PB·연락처는 노출하지 않음
        String html = result.getResponse().getContentAsString();
        assertThat(html).contains("김활성", "이활성",
                "name=\"_csrf\"", "name=\"childIds\"", "value=\"2026-09-03\"", "/records/main");
        for (IntervalStroke stroke : IntervalStroke.values()) {
            assertThat(html).contains("value=\"" + stroke.name() + "\"");
        }
        for (int distance : List.of(25, 50, 100, 200)) {
            assertThat(html).contains("value=\"" + distance + "\"");
        }
        assertThat(html).doesNotContain("PB:", "대표 학부모");
        var form = (IntervalRecordForm.Batch) result.getModelAndView().getModel().get("intervalBatchForm");
        assertThat(form.getSubmissionToken()).isEqualTo(UUID.fromString(form.getSubmissionToken()).toString());
        assertThat(form.getTargetInterval()).isNull();
        assertThat(form.getPlannedRepetitions()).isNull();
    }

    @Test
    void initialFormDisplaysStudentsInTodaysLessonOrder() throws Exception {
        // given: 오늘 수업에 참여하는 이활성 학생을 먼저 반환하는 학생 명단
        when(records.findStudents(DATE)).thenReturn(List.of(
                new ChildRecordSelectionService.Option(12, "이활성", ChildStatus.ACTIVE),
                new ChildRecordSelectionService.Option(11, "김활성", ChildStatus.ACTIVE)));

        // when: 강사가 인터벌 신규 등록 화면을 조회
        String html = mvc.perform(get(PATH).with(user(principal("COACH"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then: 오늘 날짜의 수강 우선순위와 날짜 변경용 주소를 화면에 제공
        assertThat(html.indexOf("이활성")).isLessThan(html.indexOf("김활성"));
        assertThat(html).contains("data-students-url=\"/records/interval/students\"");
        verify(records).findStudents(DATE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "COACH"})
    void dateLookupReturnsOrderedStringIdsWithoutCaching(String role) throws Exception {
        // given: 다른 날짜에 수강하는 학생과 자바스크립트 정수 정밀도를 넘는 학생 ID
        LocalDate performedOn = DATE.minusDays(1);
        when(records.findStudents(performedOn)).thenReturn(List.of(
                new ChildRecordSelectionService.Option(9_007_199_254_740_993L, "수강생", ChildStatus.ACTIVE),
                new ChildRecordSelectionService.Option(11, "비수강생", ChildStatus.ACTIVE)));

        // when: 직원이 변경한 날짜의 학생 표시 순서를 조회
        var result = mvc.perform(get(PATH + "/students").with(user(principal(role)))
                .param("performedOn", performedOn.toString()));

        // then: 개인정보와 정밀도 손실 없이 순서대로 문자열 ID만 반환하며 캐시를 금지
        result.andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string("[\"9007199254740993\",\"11\"]"));
        verify(records).findStudents(performedOn);
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-date", "2026-02-30", ""})
    void malformedDateLookupIsRejectedWithoutLookingUpStudents(String date) throws Exception {
        // given: 날짜 형식이 잘못되었거나 비어 있는 수행일

        // when: 강사가 잘못된 날짜의 학생 순서를 요청
        var result = mvc.perform(get(PATH + "/students").with(user(principal("COACH"))).param("performedOn", date));

        // then: 학생 조회 없이 400 오류와 캐시 금지를 반환
        result.andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        verify(records, never()).findStudents(any());
    }

    @Test
    void failedSubmissionKeepsInputsAndSelectionInTheSubmittedDatesOrder() throws Exception {
        // given: 전날에는 이활성 학생이 수강 중이며 페이스 형식만 잘못된 제출
        LocalDate performedOn = DATE.minusDays(1);
        when(records.findStudents(performedOn)).thenReturn(List.of(
                new ChildRecordSelectionService.Option(12, "이활성", ChildStatus.ACTIVE),
                new ChildRecordSelectionService.Option(11, "김활성", ChildStatus.ACTIVE)));
        var request = batch("COACH").with(httpRequest -> {
            httpRequest.setParameter("performedOn", performedOn.toString());
            httpRequest.setParameter("targetInterval", "1:20.00");
            return httpRequest;
        });

        // when: 입력 오류로 제출 화면을 다시 표시
        String html = mvc.perform(request).andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();

        // then: 제출 날짜의 우선순위로 표시하면서 선택·공통 입력·제출 토큰을 보존
        assertThat(html.indexOf("이활성")).isLessThan(html.indexOf("김활성"));
        assertThat(html).contains("value=\"2026-09-02\"", "value=\"1:20.00\"", "value=\"" + TOKEN + "\"")
                .containsPattern("<input(?=[^>]*name=\"childIds\")(?=[^>]*value=\"12\")(?=[^>]*checked=\"checked\")[^>]*>");
        verify(records).findStudents(performedOn);
        verify(records, never()).saveBatch(anyLong(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-date", "0999-12-31", "+10000-01-01", "2026-09-04"})
    void invalidSubmittedDateKeepsTheFormAndUsesTodaysRoster(String date) throws Exception {
        // given: 날짜가 잘못되었고 페이스 오류도 있어 저장되지 않는 원래 제출
        if (!date.equals("not-a-date")) {
            when(records.findStudents(LocalDate.parse(date)))
                    .thenThrow(new SwimRecordValidationException(SwimRecordValidationException.Reason.INVALID_INPUT));
        }
        var request = batch("COACH").with(httpRequest -> {
            httpRequest.setParameter("performedOn", date);
            httpRequest.setParameter("targetInterval", "1:20.00");
            return httpRequest;
        });

        // when: 잘못된 날짜가 포함된 제출을 검증
        String html = mvc.perform(request).andExpect(status().isBadRequest())
                .andExpect(view().name("swim/interval/manage")).andReturn().getResponse().getContentAsString();

        // then: 오류 화면에서 기존 토큰·페이스·체크 상태를 유지하고 오늘 명단을 제공
        assertThat(html).contains("김활성", "이활성", "value=\"1:20.00\"", "value=\"" + TOKEN + "\"")
                .containsPattern("<input(?=[^>]*name=\"childIds\")(?=[^>]*value=\"11\")(?=[^>]*checked=\"checked\")[^>]*>");
        verify(records).findStudents(DATE);
        verify(records, never()).saveBatch(anyLong(), any());
    }

    @ParameterizedTest
    @CsvSource({
            "ko,인터벌 기록 관리,페이스,횟수,학생 선택,저장",
            "en,Interval record management,Pace,Repetitions,Select students,Save"
    })
    void managementUsesConciseLocalizedLabelsAndKeepsSaveInsideStudentCard(
            String language, String title, String pace, String repetitions, String students, String save) throws Exception {
        // given: 한국어 또는 영어로 인터벌을 입력할 활성 학생 명단

        // when: 강사가 지정 언어로 인터벌 관리 화면을 조회
        String html = mvc.perform(get(PATH).with(user(principal("COACH")))
                        .locale(Locale.forLanguageTag(language)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then: 간결한 제목·필드명을 표시하고 공통 조건 제목 없이 학생 선택 카드 안에 저장 버튼을 배치
        assertThat(html).contains("<title>" + title + "</title>", "<h1>" + title + "</h1>",
                        "<label for=\"targetInterval\">" + pace + "</label>",
                        "<label for=\"plannedRepetitions\">" + repetitions + "</label>")
                .doesNotContain("인터벌 목표 기록", "Interval targets", "공통 훈련 조건", "Shared training settings",
                        "목표 출발 간격", "Target send-off interval", "훈련한 학생 선택", "Select students who trained",
                        "선택 학생에게 등록", "Register for selected students", "interval-conditions-heading");
        var studentCard = Pattern.compile("(?s)<fieldset\\b[^>]*class=\"[^\"]*\\binterval-students\\b[^\"]*\"[^>]*>(.*?)</fieldset>")
                .matcher(html);
        assertThat(studentCard.find()).isTrue();
        assertThat(studentCard.group(1)).contains("<legend>" + students + "</legend>")
                .containsPattern("(?s)<button[^>]*class=\"button primary swim-save-button\"[^>]*type=\"submit\"[^>]*>"
                        + Pattern.quote(save) + "</button>\\s*$");
    }

    @Test
    void newGetIssuesDifferentSubmissionIdentityForAnotherIdenticalTraining() throws Exception {
        // given: 동일 훈련 조건으로 별개 훈련을 새로 등록할 강사

        // when: 신규 등록 화면을 두 번 요청
        var first = mvc.perform(get(PATH).with(user(principal("COACH")))).andReturn();
        var second = mvc.perform(get(PATH).with(user(principal("COACH")))).andReturn();

        // then: 업무 조건이 같아도 새 제출 토큰을 제공하여 정상 복수 기록을 구별
        var firstForm = (IntervalRecordForm.Batch) first.getModelAndView().getModel().get("intervalBatchForm");
        var secondForm = (IntervalRecordForm.Batch) second.getModelAndView().getModel().get("intervalBatchForm");
        assertThat(firstForm.getSubmissionToken()).isNotEqualTo(secondForm.getSubmissionToken());
    }

    @ParameterizedTest
    @CsvSource({"ko,인터벌을 등록할 활성 학생이 없습니다.", "en,There are no active students available for new interval records."})
    void emptyActiveRosterHasLocalizedGuidanceAndDisabledSave(String language, String message) throws Exception {
        // given: 신규 등록 가능한 활성 학생이 없는 상태
        when(records.findStudents(DATE)).thenReturn(List.of());

        // when: 지정 언어로 신규 등록 화면을 조회
        String html = mvc.perform(get(PATH).with(user(principal("COACH"))).locale(Locale.forLanguageTag(language)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then: 번역된 빈 상태를 제공하고 학생 없는 제출 버튼을 비활성화
        assertThat(html).contains(message).containsPattern("(?s)<button[^>]*disabled=\"disabled\"[^>]*>");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "COACH"})
    void staffBatchUsesSessionActorAndConvertsSendOffToWholeSecondMilliseconds(String role) throws Exception {
        // given: 두 활성 학생에게 등록할 50m 자유형 발차기 1:20 × 5회
        when(records.saveBatch(eq(42L), any())).thenReturn(2);

        // when: 공통 조건과 학생 선택을 일괄 제출
        mvc.perform(batch(role).param("createdBy", "999")).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(PATH)).andExpect(flash().attributeExists("intervalSuccess"));

        // then: 최초 입력자는 세션에서 받고 제출 식별자·두 학생·정수 80000ms를 서비스에 전달
        verify(records).saveBatch(eq(42L), argThat(command -> command.submissionToken().equals(TOKEN)
                && command.performedOn().equals(DATE) && command.stroke() == IntervalStroke.FREESTYLE_KICK
                && command.distanceM() == 50 && command.targetIntervalMs() == 80_000
                && command.plannedRepetitions() == 5 && command.childIds().equals(List.of(11L, 12L))));
    }

    @Test
    void replayAcknowledgementDoesNotClaimANewBatchWasCreated() throws Exception {
        // given: 이미 완료된 제출에 대해 서비스가 새 저장 0건을 반환
        when(records.saveBatch(eq(42L), any())).thenReturn(0);

        // when: 같은 제출이 재전송됨
        mvc.perform(batch("COACH"))
                // then: 중복 등록하지 않았다는 안내와 신규 등록 화면 리다이렉트를 제공
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(PATH))
                .andExpect(flash().attribute("intervalSuccess", "이미 처리한 제출입니다. 인터벌 기록을 중복 등록하지 않았습니다."));
    }

    @ParameterizedTest
    @CsvSource({"targetInterval,1:20.00", "targetInterval,1:2", "targetInterval,35791:24",
            "plannedRepetitions,0", "plannedRepetitions,1.5", "plannedRepetitions,2147483648",
            "performedOn,not-a-date", "stroke,UNKNOWN", "distanceM,not-a-distance", "submissionToken,invalid"})
    void invalidCommonFieldsPreserveInputSelectionAndSubmissionToken(String field, String value) throws Exception {
        // given: 공통 조건 중 한 값만 형식이나 범위를 위반한 일괄 제출
        var request = batch("COACH");
        request.with(httpRequest -> {
            httpRequest.setParameter(field, value);
            return httpRequest;
        });

        // when: 잘못된 조건을 제출
        var result = mvc.perform(request).andExpect(status().isBadRequest())
                .andExpect(view().name("swim/interval/manage"))
                .andExpect(model().attributeHasFieldErrors("intervalBatchForm", field))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store"))).andReturn();

        // then: 쓰기를 호출하지 않고 오류·학생 선택·원래 제출 식별자를 유지
        verify(records, never()).saveBatch(anyLong(), any());
        var form = (IntervalRecordForm.Batch) result.getModelAndView().getModel().get("intervalBatchForm");
        assertThat(form.getChildIds()).containsExactly(11L, 12L);
        assertThat(form.getSubmissionToken()).isEqualTo(field.equals("submissionToken") ? value : TOKEN);
        assertThat(result.getResponse().getContentAsString()).contains("checked=\"checked\"", "입력한 값은 유지됩니다.");
    }

    @ParameterizedTest
    @CsvSource({"batch,stroke,UNKNOWN,ko", "edit,stroke,UNKNOWN,en",
            "batch,stroke,<script>alert(1)</script>,en", "edit,stroke,<script>alert(1)</script>,ko",
            "batch,distanceM,75,ko", "edit,distanceM,75,en",
            "batch,distanceM,not-a-distance,en", "edit,distanceM,not-a-distance,ko"})
    void unsupportedOptionsRequireExplicitReselectionWithoutSilentlyChoosingADefault(
            String action, String field, String value, String language) throws Exception {
        // given: 정상 옵션에 없는 종목 또는 거리를 포함한 신규·수정 요청
        var request = action.equals("batch") ? batch("COACH") : edit("COACH");
        request.locale(Locale.forLanguageTag(language)).with(httpRequest -> {
            httpRequest.setParameter(field, value);
            return httpRequest;
        });
        String formName = action.equals("batch") ? "intervalBatchForm" : "intervalEditForm";

        // when: 지원하지 않는 선택값을 제출
        String html = mvc.perform(request).andExpect(status().isBadRequest())
                .andExpect(model().attributeHasFieldErrors(formName, field))
                .andReturn().getResponse().getContentAsString();

        // then: 다른 입력은 보존하고 해당 선택은 명시적 재선택 상태로 표시하며 원문 HTML을 실행하지 않음
        var select = Pattern.compile("<select[^>]*id=\"" + field + "\"[^>]*>(.*?)</select>", Pattern.DOTALL)
                .matcher(html);
        assertThat(select.find()).isTrue();
        String options = select.group(1);
        assertThat(options).containsPattern("^\\s*<option[^>]*value=\"\"");
        assertThat(options).doesNotContainPattern("<option(?=[^>]*value=\"[^\"]+\")(?=[^>]*selected=\"selected\")[^>]*>");
        String reselectionMessage = language.equals("ko")
                ? (field.equals("stroke") ? "종목을 다시 선택해 주세요." : "거리를 다시 선택해 주세요.")
                : (field.equals("stroke") ? "Choose a stroke or drill again." : "Choose a distance again.");
        assertThat(options).contains(reselectionMessage);
        assertThat(html).contains("value=\"" + (action.equals("batch") ? "1:20" : "1:30") + "\"")
                .doesNotContain("<script>alert(1)</script>", "Failed to convert");
        verify(records, never()).saveBatch(anyLong(), any());
        verify(records, never()).update(anyLong(), anyLong(), any());
    }

    @ParameterizedTest
    @CsvSource({"edit,childId,not-a-number,ko", "edit,childId,not-a-number,en",
            "edit,expectedVersion,9223372036854775808,ko", "edit,expectedVersion,9223372036854775808,en",
            "delete,childId,9223372036854775808,ko", "delete,childId,9223372036854775808,en",
            "delete,expectedVersion,not-a-number,ko", "delete,expectedVersion,not-a-number,en",
            "edit,childId,0,ko", "edit,expectedVersion,-1,en",
            "delete,childId,-1,en", "delete,expectedVersion,-1,ko"})
    void malformedOrOutOfRangeRecordIdentityUsesSafeLocalizedValidation(
            String action, String field, String value, String language) throws Exception {
        // given: 숫자 형식·Long 범위·학생 양수 및 버전 비음수 계약을 위반한 숨은 학생 또는 버전 값
        var request = action.equals("edit") ? edit("COACH")
                : post(PATH + "/91/delete").with(user(principal("ADMIN"))).with(csrf())
                    .param("childId", "11").param("expectedVersion", "3");
        request.locale(Locale.forLanguageTag(language)).with(httpRequest -> {
            httpRequest.setParameter(field, value);
            return httpRequest;
        });

        // when: 변조된 식별값으로 수정 또는 삭제를 요청
        String html = mvc.perform(request).andExpect(status().isBadRequest())
                .andExpect(model().attributeHasFieldErrors(action.equals("edit") ? "intervalEditForm" : "intervalDeleteForm", field))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn().getResponse().getContentAsString();

        // then: 기술 변환 오류 대신 해당 언어의 일반 안내를 표시하고 쓰기 서비스는 호출하지 않음
        String safeMessage = language.equals("ko") ? "기록 정보를 확인할 수 없습니다. 최신 기록을 다시 불러와 주세요."
                : "The record information could not be verified. Reload the latest record.";
        assertThat(html).contains(safeMessage).doesNotContain("Failed to convert", "NumberFormatException", "java.lang");
        verify(records, never()).update(anyLong(), anyLong(), any());
        verify(records, never()).delete(anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    void noStudentSelectionIsRejectedWithoutCallingWriteService() throws Exception {
        // given: 공통 조건은 맞지만 학생을 선택하지 않은 요청
        var request = batch("COACH");
        request.with(httpRequest -> {
            httpRequest.removeParameter("childIds");
            return httpRequest;
        });

        // when: 빈 대상 목록으로 제출
        mvc.perform(request)
                // then: 선택 필드 오류와 기존 공통 값을 돌려주고 어떤 기록도 저장하지 않음
                .andExpect(status().isBadRequest()).andExpect(model().attributeHasFieldErrors("intervalBatchForm", "childIds"))
                .andExpect(content().string(containsString("value=\"1:20\"")));
        verify(records, never()).saveBatch(anyLong(), any());
    }

    @Test
    void inactiveSelectedStudentRemainsVisibleAndCheckedAfterAtomicRejection() throws Exception {
        // given: 화면 조회 이후 선택 학생이 비활성으로 전환되어 전체 저장이 거부됨
        when(records.findStudents(DATE)).thenReturn(List.of(new ChildRecordSelectionService.Option(12, "이활성", ChildStatus.ACTIVE)));
        when(children.findChildrenById(any())).thenReturn(Map.of(11L,
                new ChildRecordSelectionService.Option(11, "김비활성", ChildStatus.INACTIVE)));
        when(records.saveBatch(eq(42L), any())).thenThrow(new SwimRecordValidationException(SwimRecordValidationException.Reason.INACTIVE_CHILD));

        // when: 상태가 바뀐 학생을 포함한 원래 제출을 전송
        String html = mvc.perform(batch("COACH")).andExpect(status().isBadRequest())
                .andExpect(view().name("swim/interval/manage")).andReturn().getResponse().getContentAsString();

        // then: 학생을 조용히 제거하지 않고 비활성 안내·선택·공통 값을 보여 재선택 가능
        assertThat(html).contains("김비활성", "비활성", "해당 학생의 선택을 해제", "value=\"1:20\"", "value=\"" + TOKEN + "\"")
                .containsPattern("<input(?=[^>]*name=\"childIds\")(?=[^>]*value=\"11\")(?=[^>]*checked=\"checked\")[^>]*>");
    }

    @Test
    void conflictingSubmissionReturnsConflictWithoutRotatingTheToken() throws Exception {
        // given: 이미 처리한 토큰에 다른 업무 값이 실려 재전송됨
        when(records.saveBatch(eq(42L), any())).thenThrow(new SwimRecordValidationException(SwimRecordValidationException.Reason.SUBMISSION_CONFLICT));

        // when: 충돌하는 제출을 요청
        mvc.perform(batch("COACH"))
                // then: 409와 새 등록 안내를 표시하고 기존 입력과 토큰을 보존
                .andExpect(status().isConflict()).andExpect(view().name("swim/interval/manage"))
                .andExpect(content().string(containsString("value=\"" + TOKEN + "\"")))
                .andExpect(content().string(containsString("이미 처리한 제출과 내용이 다릅니다.")));
    }

    @ParameterizedTest
    @CsvSource({"ko,인터벌 이력,5회", "en,Interval history,5 repetitions"})
    void historyDisambiguatesIdenticalTrainingWithRecordNumbersAndOmitsPb(String language, String title, String repetitions) throws Exception {
        // given: 조건이 같은 독립된 두 기록과 비활성 학생의 기존 이력
        when(records.findHistory(0, null, "", null, null)).thenReturn(new PageImpl<>(List.of(
                detail(92, ChildStatus.INACTIVE), detail(91, ChildStatus.ACTIVE))));

        // when: 인터벌 이력을 지정 언어로 조회
        String html = mvc.perform(get(PATH + "/history").with(user(principal("COACH"))).locale(Locale.forLanguageTag(language)))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn().getResponse().getContentAsString();

        // then: 각 기록 번호·독립 수정 링크·m:ss·횟수·비활성 상태를 표시하고 메인 PB/소수 표시는 없음
        assertThat(html).contains(title, repetitions, "#92", "#91", "1:20", "/records/interval/92/edit", "/records/interval/91/edit", "2026-09-03")
                .doesNotContain("1:20.00", "PB:", "계획 5회", "5 planned repetitions");
    }

    @Test
    void historyFiltersAndPagingKeepTheCanonicalEncodedSearchPath() throws Exception {
        // given: 이름·날짜·거리·종목으로 검색한 이력 2페이지
        when(records.findHistory(1, DATE, "김 & Park", 50, IntervalStroke.FREESTYLE_KICK))
                .thenReturn(new PageImpl<>(List.of(detail(91, ChildStatus.ACTIVE)), PageRequest.of(1, 25), 60));

        // when: 검색 이력을 조회
        var result = mvc.perform(get(PATH + "/history").with(user(principal("COACH")))
                        .param("page", "1").param("performedOn", DATE.toString()).param("childName", " 김 & Park ")
                        .param("distanceM", "50").param("stroke", "FREESTYLE_KICK"))
                .andExpect(status().isOk()).andReturn();

        // then: 이름을 안전하게 인코딩하고 앞뒤 페이지와 언어 복귀 주소에서 모든 조건을 유지
        Map<String, Object> model = result.getModelAndView().getModel();
        assertThat(model.get("recordReturnTo")).isEqualTo(PATH + "/history?page=1&performedOn=2026-09-03&childName=%EA%B9%80+%26+Park&distanceM=50&stroke=FREESTYLE_KICK");
        assertThat(model.get("intervalHistoryPrevious").toString()).contains("page=0&performedOn=2026-09-03");
        assertThat(model.get("intervalHistoryNext").toString()).contains("page=2&performedOn=2026-09-03");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "COACH"})
    void staffCanEditAnExistingInactiveStudentsRecord(String role) throws Exception {
        // given: 신규 등록은 불가능하지만 기존 이력은 관리 가능한 비활성 학생
        when(records.find(91L)).thenReturn(detail(91, ChildStatus.INACTIVE));

        // when: 해당 기록의 수정 화면을 조회
        mvc.perform(get(PATH + "/91/edit").with(user(principal(role))).locale(Locale.KOREAN))
                // then: 비활성 안내와 수정 폼, 버전, m:ss 원래 값을 제공하고 삭제 링크는 관리자에게만 노출
                .andExpect(status().isOk()).andExpect(view().name("swim/interval/edit"))
                .andExpect(content().string(containsString("비활성 학생입니다.")))
                .andExpect(content().string(containsString("value=\"1:20\"")))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString()
                        .contains("/records/interval/91/delete")).isEqualTo(role.equals("ADMIN")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "COACH"})
    void editPassesImmutableStudentAndExpectedVersionWithSessionActor(String role) throws Exception {
        // given: 작성자와 관계없이 기존 기록을 수정 가능한 직원

        // when: 기록 91의 목표를 수정
        mvc.perform(edit(role)).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(PATH + "/history"));

        // then: 경로의 기록 번호·불변 학생·읽었던 버전과 인증 입력자를 유스케이스에 전달
        verify(records).update(eq(42L), eq(91L), argThat(command -> command.childId() == 11L
                && command.expectedVersion() == 3L && command.targetIntervalMs() == 90_000
                && command.plannedRepetitions() == 6));
    }

    @Test
    void staleEditKeepsInputAndOriginalVersionInsteadOfSilentlyRetrying() throws Exception {
        // given: 다른 사용자가 기록을 먼저 변경하여 제출 버전이 오래됨
        doThrow(new SwimRecordValidationException(SwimRecordValidationException.Reason.STALE_RECORD))
                .when(records).update(eq(42L), eq(91L), any());

        // when: 오래된 버전으로 목표 변경 요청
        var result = mvc.perform(edit("COACH")).andExpect(status().isConflict())
                .andExpect(view().name("swim/interval/edit")).andReturn();

        // then: 입력한 1:30·6회와 원래 버전 3을 보존하며 최신 값 재조회 선택을 안내
        var form = (IntervalRecordForm.Edit) result.getModelAndView().getModel().get("intervalEditForm");
        assertThat(form.getTargetInterval()).isEqualTo("1:30");
        assertThat(form.getPlannedRepetitions()).isEqualTo(6);
        assertThat(form.getExpectedVersion()).isEqualTo(3);
        assertThat(result.getResponse().getContentAsString()).contains("최신 기록을 다시", "value=\"1:30\"");
    }

    @Test
    void coachCannotOpenIntervalDeleteConfirmation() throws Exception {
        // given: 인터벌 기록을 수정할 수 있지만 삭제 권한은 없는 강사

        // when: 삭제 확인 화면 URL로 직접 접근
        mvc.perform(get(PATH + "/91/delete").with(user(principal("COACH"))))
                // then: 기록을 조회하기 전에 403으로 차단
                .andExpect(status().isForbidden());
        verifyNoInteractions(records, children);
    }

    @Test
    void coachCannotDeleteIntervalRecordEvenWithCsrfAndCurrentVersion() throws Exception {
        // given: 강사 계정과 올바른 CSRF·기록 ID·학생 ID·버전

        // when: 삭제 확인 요청을 직접 전송
        mvc.perform(post(PATH + "/91/delete").with(user(principal("COACH"))).with(csrf())
                        .param("childId", "11").param("expectedVersion", "3"))
                // then: 삭제 서비스를 호출하지 않고 403으로 차단
                .andExpect(status().isForbidden());
        verifyNoInteractions(records, children);
    }

    @Test
    void deletionRequiresASeparateConfirmationAndDescribesItsOneRecordScope() throws Exception {
        // given: 같은 일괄 등록의 다른 학생에게 영향 없이 삭제할 한 기록

        // when: 삭제 확인 화면을 조회
        mvc.perform(get(PATH + "/91/delete").with(user(principal("ADMIN"))).locale(Locale.KOREAN))
                // then: 기록 식별자·목표·횟수·복구 불가·한 행 범위와 CSRF 확인 폼을 제공하고 아직 삭제하지 않음
                .andExpect(status().isOk()).andExpect(view().name("swim/interval/delete"))
                .andExpect(content().string(containsString("기록 #91")))
                .andExpect(content().string(containsString("다른 학생의 기록에는 영향을 주지 않습니다.")))
                .andExpect(content().string(containsString("name=\"_csrf\"")));
        verify(records, never()).delete(anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    void adminConfirmedDeletionDelegatesExactlyOneStudentRecord() throws Exception {
        // given: 관리자가 버전 3인 학생 11의 기록 91 삭제를 확인

        // when: CSRF가 포함된 삭제 확인 POST
        mvc.perform(post(PATH + "/91/delete").with(user(principal("ADMIN"))).with(csrf())
                        .param("childId", "11").param("expectedVersion", "3"))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(PATH + "/history"));

        // then: 작성자 제한 없이 요청한 한 기록과 확인 버전만 삭제 서비스에 전달
        verify(records).delete(42L, 91L, 11L, 3L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"edit", "delete"})
    void concurrentlyDeletedRecordReturnsConflictWithoutRecreatingIt(String action) throws Exception {
        // given: 화면을 읽은 뒤 다른 사용자가 해당 기록을 삭제
        when(records.find(91L)).thenThrow(new SwimRecordNotFoundException());
        var stale = new SwimRecordValidationException(SwimRecordValidationException.Reason.STALE_RECORD);
        MockHttpServletRequestBuilder request;
        if (action.equals("edit")) {
            doThrow(stale).when(records).update(eq(42L), eq(91L), any());
            request = edit("COACH");
        } else {
            doThrow(stale).when(records).delete(42L, 91L, 11L, 3L);
            request = post(PATH + "/91/delete").with(user(principal("ADMIN"))).with(csrf())
                    .param("childId", "11").param("expectedVersion", "3");
        }

        // when: 없어진 기록의 수정 또는 삭제 요청
        mvc.perform(request)
                // then: 409 충돌 화면과 제출값을 제공하고 재생성 가능한 제출 폼은 노출하지 않음
                .andExpect(status().isConflict()).andExpect(view().name("swim/interval/missing"))
                .andExpect(model().attributeExists("missingIntervalForm"))
                .andExpect(content().string(not(containsString("action=\"/records/interval/91/"))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/session", "/students?performedOn=2026-09-03", "/history", "/91/edit", "/91/delete"})
    void parentCannotAccessAnyIntervalManagementScreen(String suffix) throws Exception {
        // given: 기록 관리 권한이 없는 학부모

        // when: 인터벌 관리 화면 직접 접근
        mvc.perform(get(PATH + suffix).with(user("parent").roles("PARENT")))
                // then: 서비스 조회 없이 접근 거부
                .andExpect(status().isForbidden());
        verifyNoInteractions(records, children);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/91/edit", "/91/delete"})
    void parentCannotWriteEvenWithCsrf(String suffix) throws Exception {
        // given: 올바른 CSRF 토큰만 가진 학부모

        // when: 일괄 등록·수정·삭제 경로 직접 호출
        mvc.perform(post(PATH + suffix).with(user("parent").roles("PARENT")).with(csrf()))
                // then: 쓰기 서비스에 도달하지 못함
                .andExpect(status().isForbidden());
        verifyNoInteractions(records, children);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/91/edit", "/91/delete"})
    void staffWritesWithoutCsrfAreRejected(String suffix) throws Exception {
        // given: 인증되었지만 CSRF 토큰이 없는 관리자

        // when: 관리 쓰기 요청
        mvc.perform(post(PATH + suffix).with(user(principal("ADMIN"))))
                // then: 요청을 거부하며 저장 로직에 도달하지 않음
                .andExpect(status().isForbidden());
        verifyNoInteractions(records, children);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/session", "/students?performedOn=2026-09-03", "/history", "/91/edit", "/91/delete"})
    void anonymousRequestsAreRedirectedToLogin(String suffix) throws Exception {
        // given: 로그인하지 않은 방문자

        // when: 인터벌 관리 경로 요청
        mvc.perform(get(PATH + suffix))
                // then: 개인정보를 조회하지 않고 로그인으로 이동
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login"));
        verifyNoInteractions(records, children);
    }

    @Test
    void absentRecordReturnsNotFoundAndNoStore() throws Exception {
        // given: 존재하지 않는 인터벌 기록 번호
        when(records.find(999L)).thenThrow(new SwimRecordNotFoundException());

        // when: 수정 화면 요청
        mvc.perform(get(PATH + "/999/edit").with(user(principal("COACH"))))
                // then: 404와 민감 화면 캐시 금지를 제공
                .andExpect(status().isNotFound()).andExpect(view().name("error/404"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
    }

    private static MockHttpServletRequestBuilder batch(String role) {
        return post(PATH).with(user(principal(role))).with(csrf()).locale(Locale.KOREAN)
                .param("submissionToken", TOKEN).param("performedOn", DATE.toString()).param("stroke", "FREESTYLE_KICK")
                .param("distanceM", "50").param("targetInterval", "1:20").param("plannedRepetitions", "5")
                .param("childIds", "11", "12");
    }

    private static MockHttpServletRequestBuilder edit(String role) {
        return post(PATH + "/91/edit").with(user(principal(role))).with(csrf()).locale(Locale.KOREAN)
                .param("childId", "11").param("expectedVersion", "3").param("performedOn", DATE.toString())
                .param("stroke", "FREESTYLE_KICK").param("distanceM", "50")
                .param("targetInterval", "1:30").param("plannedRepetitions", "6");
    }

    private static SsamsPrincipal principal(String role) {
        AppUser staff = role.equals("ADMIN") ? AppUser.createAdmin("admin", "encoded", "관리자")
                : AppUser.createCoach("coach", "encoded", "강사");
        ReflectionTestUtils.setField(staff, "id", 42L);
        return SsamsPrincipal.from(staff);
    }

    private static IntervalRecordService.RecordDetail detail(long id, ChildStatus status) {
        return new IntervalRecordService.RecordDetail(id, 11L, "김학생", status, DATE,
                IntervalStroke.FREESTYLE_KICK, 50, 80_000, 5, 3L);
    }
}
