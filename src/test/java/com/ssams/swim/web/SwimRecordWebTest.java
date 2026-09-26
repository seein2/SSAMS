package com.ssams.swim.web;

import com.ssams.account.application.AccountSettingsService;
import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.auth.config.SecurityConfig;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.auth.web.RoleBasedAuthenticationSuccessHandler;
import com.ssams.auth.web.SafeAccessDeniedHandler;
import com.ssams.auth.web.SafeAuthenticationEntryPoint;
import com.ssams.auth.web.SafeAuthenticationFailureHandler;
import com.ssams.child.domain.ChildStatus;
import com.ssams.global.i18n.LanguageSession;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SafeHtmlNotFoundForwarder;
import com.ssams.swim.application.SwimRecordNotFoundException;
import com.ssams.swim.application.SwimRecordService;
import com.ssams.swim.application.SwimRecordValidationException;
import com.ssams.swim.domain.SwimStroke;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import({SecurityConfig.class, RoleBasedAuthenticationSuccessHandler.class, SafeAccessDeniedHandler.class,
        SafeAuthenticationEntryPoint.class, SafeAuthenticationFailureHandler.class,
        SafeHtmlNotFoundForwarder.class, LocalizedMessages.class})
@WebMvcTest(SwimRecordController.class)
class SwimRecordWebTest {

    private static final LocalDate DATE = LocalDate.of(2026, 9, 3);
    private static final String PATH = "/records/main";
    @Autowired MockMvc mvc;
    @MockitoBean UserDetailsService users;
    @MockitoBean LanguageSession languageSession;
    @MockitoBean AccountSettingsService languagePreference;
    @MockitoBean SwimRecordService records;
    @MockitoBean AppUserRepository appUserRepository;

    @BeforeEach
    void prepareRecords() {
        when(appUserRepository.existsByIdAndStatus(anyLong(), any(UserStatus.class))).thenReturn(true);
        when(records.today()).thenReturn(DATE);
        when(records.findRegister(DATE, SwimStroke.FREESTYLE, 50)).thenReturn(register());
        when(records.find(91L)).thenReturn(detail(3));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "COACH"})
    void bothStaffRolesSeeRosterPrefillAndAllTimePb(String role) throws Exception {
        // given: 기존 기록과 전체기간 PB가 있는 학생 및 비활성 학생이 포함된 명단

        // when: ADMIN 또는 COACH가 공통 기록 화면에 접근
        mvc.perform(get(PATH).with(user(principal(role))).locale(Locale.KOREAN))
                // then: 간결한 기록 입력·저장 문구와 기존 시간, PB, CSRF 및 개인정보 보호 헤더를 제공
                .andExpect(status().isOk()).andExpect(view().name("swim/manage"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("<title>기록 관리</title>")))
                .andExpect(content().string(containsString("<h1>기록 관리</h1>")))
                .andExpect(content().string(containsString("value=\"IM\">IM(개인혼영)</option>")))
                .andExpect(model().attribute("recordDistances", List.of(25, 50, 100, 200)))
                .andExpect(content().string(not(containsString("메인 기록"))))
                .andExpect(content().string(containsString(">기록 입력</h2>")))
                .andExpect(content().string(containsString(">저장</button>")))
                .andExpect(content().string(not(containsString("학생별 측정 결과"))))
                .andExpect(content().string(not(containsString("기록 시간"))))
                .andExpect(content().string(not(containsString("한 번에 저장"))))
                .andExpect(content().string(containsString("김활성")))
                .andExpect(content().string(containsString("박비활성")))
                .andExpect(content().string(containsString("value=\"1:20.12\"")))
                .andExpect(content().string(containsString("PB: 1:19.00")))
                .andExpect(content().string(not(containsString("기존 기록</span>"))))
                .andExpect(content().string(not(containsString("측정일과 영법·거리를 선택하고 여러 학생의 결과를 한 번에 입력하세요."))))
                .andExpect(content().string(not(containsString("소수 두 자리까지 입력하세요."))))
                .andExpect(content().string(not(containsString("swim-format-hint"))))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(not(containsString("대표 학부모"))))
                .andExpect(content().string(containsString("/records/main/history")))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString()
                        .contains("data-record-delete")).isEqualTo(role.equals("ADMIN")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "COACH"})
    void staffFragmentReturnsOnlyTheFormWithTheSelectedConditionsRecordAndPb(String role) throws Exception {
        // given: 전날 개인혼영 200m 조건에 저장된 기록과 전체기간 PB
        LocalDate measuredOn = DATE.minusDays(1);
        when(records.findRegister(measuredOn, SwimStroke.IM, 200)).thenReturn(
                new SwimRecordService.Register(measuredOn, SwimStroke.IM, 200, List.of(
                        new SwimRecordService.StudentRow(11, "김활성", ChildStatus.ACTIVE, 191L, 7L, 81230, 70000))));

        // when: 직원이 바꾼 날짜·영법·거리의 기록 입력 부분만 요청
        String html = mvc.perform(get(PATH).with(user(principal(role))).locale(Locale.KOREAN)
                        .param("fragment", "true").param("measuredOn", measuredOn.toString())
                        .param("stroke", "IM").param("distanceM", "200"))
                .andExpect(status().isOk()).andExpect(view().name("swim/manage :: recordBatch"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn().getResponse().getContentAsString();

        // then: 조건·기록 ID·버전·시간·PB·CSRF가 일치하는 폼만 반환하고 전체 화면 요소는 제외
        assertThat(html.strip()).startsWith("<form").endsWith("</form>");
        assertThat(html).contains("data-record-batch", "김활성", "PB: 1:10.00", "name=\"_csrf\"",
                        "/records/main/191/edit?inline=true")
                .doesNotContain("<html", "<head", "<nav", "data-record-filters", "1:20.12", "PB: 1:19.00");
        Map.of("measuredOn", "2026-09-02", "stroke", "IM", "distanceM", "200",
                "entries[0].childId", "11", "entries[0].recordId", "191",
                "entries[0].expectedVersion", "7", "entries[0].time", "1:21.23")
                .forEach((name, value) -> assertThat(html).containsPattern("<input(?=[^>]*name=\""
                        + Pattern.quote(name) + "\")(?=[^>]*value=\"" + Pattern.quote(value) + "\")[^>]*>"));
        assertThat(html.contains("/records/main/191/delete?inline=true")).isEqualTo(role.equals("ADMIN"));
        verify(records).findRegister(measuredOn, SwimStroke.IM, 200);
    }

    @ParameterizedTest
    @CsvSource({"measuredOn, not-a-date", "stroke, UNKNOWN", "distanceM, not-a-number"})
    void malformedFragmentFiltersReturnNoStore400WithoutLookingUpRecords(String field, String value) throws Exception {
        // given: 날짜·영법·거리 중 하나가 형식에 맞지 않는 부분 조회 조건

        // when: 강사가 잘못된 조건으로 기록 입력 폼만 요청
        mvc.perform(get(PATH).with(user(principal("COACH"))).param("fragment", "true").param(field, value))
                // then: 학생 정보를 조회하거나 폼을 렌더링하지 않고 캐시 금지 400 응답을 반환
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(not(containsString("data-record-batch"))));
        verifyNoInteractions(records);
    }

    @Test
    void englishRosterUsesEnglishMessages() throws Exception {
        // given: 영어로 기록 관리를 사용하는 강사

        // when: 영어 로케일로 공통 기록 명단을 조회
        mvc.perform(get(PATH).with(user(principal("COACH"))).locale(Locale.ENGLISH))
                // then: 간결해진 입력·저장 문구와 PB·영법을 영어로 표시하고 불필요한 안내는 생략
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<title>Record management</title>")))
                .andExpect(content().string(containsString("<h1>Record management</h1>")))
                .andExpect(content().string(not(containsString("Main record"))))
                .andExpect(content().string(containsString(">Record entry</h2>")))
                .andExpect(content().string(containsString(">Save</button>")))
                .andExpect(content().string(not(containsString("Student results"))))
                .andExpect(content().string(not(containsString("Record time"))))
                .andExpect(content().string(not(containsString("Save results"))))
                .andExpect(content().string(containsString("Freestyle")))
                .andExpect(content().string(containsString("IM (Individual medley)")))
                .andExpect(content().string(containsString("PB: 1:19.00")))
                .andExpect(content().string(not(containsString("Existing record"))))
                .andExpect(content().string(not(containsString("exactly two decimal places"))));
    }

    @ParameterizedTest
    @CsvSource({
            "/history, ko, 전체 기록 이력",
            "/91/edit, ko, 기록 수정",
            "/91/delete, ko, 기록 삭제 확인",
            "/history, en, Full record history",
            "/91/edit, en, Edit record",
            "/91/delete, en, Confirm record deletion"
    })
    void relatedPageTitlesOmitMainInBothLanguages(String suffix, String language, String title) throws Exception {
        // given: 한국어 또는 영어로 열 수 있는 기록 이력·수정·삭제 화면
        if (suffix.equals("/history")) {
            when(records.findHistory(0, null, "", null, null)).thenReturn(new PageImpl<>(List.of(detail(3))));
        }

        // when: 관리자가 지정한 언어로 해당 기록 화면을 조회
        String html = mvc.perform(get(PATH + suffix).with(user(principal("ADMIN")))
                        .locale(Locale.forLanguageTag(language)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // then: 브라우저 제목과 화면 제목에서 메인 구분을 제거하고 사용자에게도 같은 명칭을 표시
        assertThat(html).contains("<title>" + title + "</title>", "<h1>" + title + "</h1>");
        assertThat(html.replaceAll("<[^>]+>", " ")).doesNotContain("메인")
                .doesNotContainPattern("(?i)\\bmain\\b");
    }

    @Test
    void saveButtonStaysInsideRecordInputCardWithoutSeparateBar() throws Exception {
        // given: 기록을 입력할 학생이 포함된 명단

        // when: 관리자가 기록 입력 화면을 조회
        String html = mvc.perform(get(PATH).with(user(principal("ADMIN"))).locale(Locale.KOREAN))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // then: 기록 입력 카드 안에서 별도 저장 바 없이 학생 명단 뒤에 폼의 마지막 자식인 저장 버튼을 표시
        var card = Pattern.compile("(?s)<section\\b[^>]*aria-labelledby=\"swim-roster-heading\"[^>]*>(.*?)</section>")
                .matcher(html);
        assertThat(card.find()).isTrue();
        assertThat(card.group(1)).contains(">기록 입력</h2>");
        var form = Pattern.compile("(?s)<form\\b[^>]*\\bdata-record-batch\\b[^>]*>(.*?)</form>").matcher(card.group(1));
        assertThat(form.find()).isTrue();
        assertThat(form.group(1)).doesNotContain("swim-save-bar")
                .containsPattern("(?s)</fieldset>\\s*</div>\\s*<button class=\"button primary swim-save-button\""
                        + "[^>]*type=\"submit\"[^>]*data-record-submit[^>]*>저장</button>\\s*$");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void emptyRosterDoesNotShowSaveButtonInFullPageOrFragment(boolean fragment) throws Exception {
        // given: 기록을 입력할 학생이 없는 명단
        when(records.findRegister(DATE, SwimStroke.FREESTYLE, 50))
                .thenReturn(new SwimRecordService.Register(DATE, SwimStroke.FREESTYLE, 50, List.of()));

        // when: 관리자가 빈 기록 입력 화면 전체 또는 폼만 조회
        mvc.perform(get(PATH).with(user(principal("ADMIN"))).locale(Locale.KOREAN)
                        .param("fragment", Boolean.toString(fragment)))
                // then: 빈 명단 안내만 표시하며 저장 버튼과 별도 저장 바는 노출하지 않음
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("기록을 입력할 활성 학생이 없습니다.")))
                .andExpect(content().string(not(containsString("data-record-submit"))))
                .andExpect(content().string(not(containsString("swim-save-bar"))));
    }

    @Test
    void rosterPlacesAccessibleInputsBeforeSecondaryDetailsWithoutEmptyMetadata() throws Exception {
        // given: 기존 기록·PB가 있는 학생과 기록이 없는 신규 학생 및 비활성 학생 명단

        // when: 강사가 한국어 기록 입력 화면을 조회
        String html = mvc.perform(get(PATH).with(user(principal("COACH"))).locale(Locale.KOREAN))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // then: 학생 이름과 연결된 입력을 먼저 배치하고 부가 정보는 입력 뒤에 필요한 경우에만 표시
        List<String> rows = Pattern.compile("(?s)<fieldset\\b[^>]*>(.*?)</fieldset>")
                .matcher(html).results().map(result -> result.group(1)).toList();
        assertThat(rows).hasSize(3);
        List<String> names = List.of("김활성", "이신규", "박비활성");
        for (int index = 0; index < rows.size(); index++) {
            assertThat(rows.get(index)).containsSubsequence(
                    "<legend>" + names.get(index) + "</legend>",
                    "<label class=\"visually-hidden\" for=\"entries" + index + ".time\">기록</label>",
                    "id=\"entries" + index + ".time\"");
            assertThat(rows.get(index)).contains("name=\"entries[" + index + "].time\"")
                    .doesNotContain("aria-describedby");
        }
        assertThat(rows.getFirst()).containsSubsequence("id=\"entries0.time\"",
                "class=\"swim-row-meta\"", "PB: 1:19.00");
        assertThat(rows.getFirst())
                .contains("data-record-id", "data-record-version", "data-record-actions",
                        "data-record-edit", "data-record-feedback", "aria-live=\"polite\"",
                        "data-record-pb")
                .doesNotContain("기존 기록", "swim-roster-time-help", "data-record-delete");
        assertThat(rows.get(1)).doesNotContain("swim-row-meta", "data-record-actions",
                "data-record-edit", "data-record-delete");
        assertThat(rows.get(2)).containsSubsequence("id=\"entries2.time\"",
                "class=\"swim-row-meta\"", "비활성");
        assertThat(rows.get(2)).contains("data-record-actions", "data-record-edit").doesNotContain("data-record-delete");
    }

    @ParameterizedTest
    @CsvSource({"ADMIN, FREESTYLE", "COACH, FREESTYLE", "ADMIN, IM", "COACH, IM"})
    void batchUsesSessionActorAndPreservesBlankNewRows(String role, SwimStroke stroke) throws Exception {
        // given: 기존 기록 수정과 빈 신규 행을 포함하며 작성자 ID를 위조한 요청
        var request = post(PATH).with(user(principal(role))).with(csrf()).locale(Locale.KOREAN)
                .param("measuredOn", DATE.toString()).param("stroke", stroke.name()).param("distanceM", "50")
                .param("entries[0].childId", "11").param("entries[0].recordId", "91")
                .param("entries[0].expectedVersion", "3").param("entries[0].time", "1:21.23")
                .param("actorId", "999")
                .param("entries[1].childId", "12").param("entries[1].time", "");

        // when: 유효한 CSRF와 함께 일괄 저장
        mvc.perform(request)
                // then: 같은 측정 조건으로 이동하며 작성자는 세션에서만, 시간은 정수 ms로 전달
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("recordSuccess", "기록을 저장했습니다."))
                .andExpect(redirectedUrl(PATH + "?measuredOn=2026-09-03&stroke=" + stroke + "&distanceM=50"));
        verify(records).saveBatch(42L, new SwimRecordService.BatchCommand(DATE, stroke, 50,
                List.of(new SwimRecordService.Entry(11, 91L, 3L, 81230),
                        new SwimRecordService.Entry(12, null, null, null))));
    }

    @ParameterizedTest
    @CsvSource(value = {"1'04|64000", "1'22|82000", "30.4|30400", "43.7|43700", "1:20.3|80300", "50.4|50400"},
            delimiter = '|', quoteCharacter = '"')
    void batchAcceptsPoolsideTimeNotationAsIntegerMilliseconds(String time, int elapsedMs) throws Exception {
        // given: 분 구분 기호 또는 초 단위 소수로 작성한 현장 기록

        // when: 운영자가 해당 표기로 학생 기록을 일괄 저장
        mvc.perform(batch("COACH", time))
                .andExpect(status().is3xxRedirection());

        // then: 입력 표기와 무관하게 동일한 정수 밀리초를 저장 명령에 전달
        verify(records).saveBatch(42L, new SwimRecordService.BatchCommand(DATE, SwimStroke.FREESTYLE, 50,
                List.of(new SwimRecordService.Entry(11, 91L, 3L, elapsedMs))));
    }

    @Test
    void clearingExistingTimePreservesSavedRecord() throws Exception {
        // given: 기존 기록의 시간만 비운 행

        // when: 빈 기존 값을 일괄 저장
        mvc.perform(batch("ADMIN", ""))
                // then: 기존 기록을 유지하는 null 시간을 전달하고 삭제하지 않음
                .andExpect(status().is3xxRedirection());
        verify(records).saveBatch(eq(42L), argThat(command -> command.entries().getFirst().elapsedMs() == null));
        verify(records, never()).delete(anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    void invalidTimeKeepsOtherEnteredValuesAndOriginalVersion() throws Exception {
        // given: 잘못된 시간과 저장 가능한 신규 학생 시간이 함께 입력된 명단

        // when: 한 행에 소수 세 자리를 입력해 저장
        mvc.perform(batch("ADMIN", "1:20.123")
                        .param("entries[1].childId", "12").param("entries[1].time", "2:10.55"))
                // then: 전체 저장을 거부하고 양쪽 입력값과 원래 버전 3을 유지
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("value=\"1:20.123\"")))
                .andExpect(content().string(containsString("value=\"2:10.55\"")))
                .andExpect(content().string(containsString("aria-describedby=\"record-time-help-0\"")))
                .andExpect(content().string(containsString("id=\"record-time-help-0\"")))
                .andExpect(content().string(containsString("data-record-error-summary")))
                .andExpect(content().string(containsString("data-record-field-error")))
                .andExpect(content().string(not(containsString("data-record-common-error"))))
                .andExpect(content().string(not(containsString("swim-roster-time-help"))))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .containsPattern("name=\"entries\\[0]\\.expectedVersion\"[^>]*value=\"3\""));
        verify(records, never()).saveBatch(anyLong(), any());
    }

    @Test
    void staleBatchShowsConflictWithoutUpgradingSubmittedVersion() throws Exception {
        // given: 제출 이후 다른 사용자가 기록 버전을 4로 변경한 상황
        doThrow(new SwimRecordValidationException(SwimRecordValidationException.Reason.STALE_RECORD, 0))
                .when(records).saveBatch(anyLong(), any());
        when(records.findRegister(DATE, SwimStroke.FREESTYLE, 50)).thenReturn(new SwimRecordService.Register(
                DATE, SwimStroke.FREESTYLE, 50, List.of(new SwimRecordService.StudentRow(
                11, "김활성", ChildStatus.ACTIVE, 91L, 4L, 83000, 79000))));

        // when: 버전 3과 사용자가 입력한 1:21.23을 저장
        mvc.perform(batch("COACH", "1:21.23"))
                // then: 409와 명시적 재조회 링크를 표시하며 입력값과 원래 버전을 보존
                .andExpect(status().isConflict())
                .andExpect(content().string(containsString("value=\"1:21.23\"")))
                .andExpect(content().string(containsString("입력을 버리고 최신 기록 불러오기")))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .containsPattern("name=\"entries\\[0]\\.expectedVersion\"[^>]*value=\"3\""));
    }

    @Test
    void malformedCommonFieldsRenderSafeRosterWithoutSaving() throws Exception {
        // given: 날짜·영법·거리 바인딩을 모두 위반한 요청과 유효한 행 시간

        // when: 잘못된 공통 조건으로 저장
        mvc.perform(post(PATH).with(user(principal("ADMIN"))).with(csrf())
                        .param("measuredOn", "not-a-date").param("stroke", "UNKNOWN").param("distanceM", "bad")
                        .param("entries[0].childId", "11").param("entries[0].time", "1:20.00"))
                // then: 400이며 서버에서 얻은 안전한 명단과 원래 시간 입력을 보존
                .andExpect(status().isBadRequest()).andExpect(view().name("swim/manage"))
                .andExpect(content().string(containsString("value=\"1:20.00\"")));
        verify(records, never()).saveBatch(anyLong(), any());
    }

    @Test
    void threeHundredRowsAreNotTruncatedAtSpringDefaultLimit() throws Exception {
        // given: 기본 자동확장 한도 256을 넘는 300명의 합법적인 학생 입력
        var request = post(PATH).with(user(principal("ADMIN"))).with(csrf())
                .param("measuredOn", DATE.toString()).param("stroke", "FREESTYLE").param("distanceM", "50");
        IntStream.range(0, 300).forEach(index -> request
                .param("entries[" + index + "].childId", Integer.toString(index + 1))
                .param("entries[" + index + "].time", "1:20.00"));

        // when: 300개 기록 행을 한 요청으로 저장
        mvc.perform(request)
                // then: 정상적으로 300개 명령을 전달하고 리다이렉트
                .andExpect(status().is3xxRedirection());
        verify(records).saveBatch(eq(42L), argThat(command -> command.entries().size() == 300));
    }

    @Test
    void sparseIndexIsRejectedWithoutStudentData() throws Exception {
        // given: 앞의 학생 행을 생략하고 두 번째 인덱스만 보내는 비정상 요청

        // when: 희소 인덱스 요청을 전송
        mvc.perform(post(PATH).with(user(principal("ADMIN"))).with(csrf())
                        .param("measuredOn", DATE.toString()).param("stroke", "FREESTYLE").param("distanceM", "50")
                        .param("entries[2].childId", "11").param("entries[2].time", "1:20.00"))
                // then: 400으로 거부하며 응답에 학생 명단을 넣지 않음
                .andExpect(status().isBadRequest())
                .andExpect(content().string(not(containsString("김활성"))));
        verify(records, never()).saveBatch(anyLong(), any());
    }

    @Test
    void oversizedIndexIsRejectedWithoutStudentData() throws Exception {
        // given: 기술적 요청 한계를 넘어선 인덱스

        // when: 10000번 인덱스로 바인딩을 요청
        mvc.perform(post(PATH).with(user(principal("ADMIN"))).with(csrf())
                        .param("entries[10000].childId", "11"))
                // then: 메모리 확장과 기록 저장 대신 개인정보 없는 400을 반환
                .andExpect(status().isBadRequest())
                .andExpect(content().string(not(containsString("김활성"))));
        verify(records, never()).saveBatch(anyLong(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "?fragment=true", "/history", "/91/edit", "/91/delete"})
    void parentCannotAccessAnyManagementPage(String suffix) throws Exception {
        // given: 운영 기록 화면 URL을 알고 있는 학부모

        // when: 학부모 권한으로 기록 관리 화면이나 입력 폼을 조회
        mvc.perform(get(PATH + suffix).with(user("parent").roles("PARENT")))
                // then: 서비스에 접근하기 전에 403으로 차단
                .andExpect(status().isForbidden());
        verifyNoInteractions(records);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "?fragment=true"})
    void anonymousUserIsRedirectedToLoginForFullPageAndFragment(String suffix) throws Exception {
        // given: 로그인하지 않은 방문자

        // when: 기록 입력 화면 전체 또는 폼만 조회
        mvc.perform(get(PATH + suffix))
                // then: 학생·기록 정보 없이 로그인 화면으로 이동
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login"));
        verifyNoInteractions(records);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/91/edit", "/91/delete", "/91/edit?inline=true", "/91/delete?inline=true"})
    void writesRequireCsrf(String suffix) throws Exception {
        // given: CSRF 토큰을 포함하지 않은 관리자 쓰기 요청

        // when: 배치·개별 수정·삭제 중 해당 경로로 POST
        mvc.perform(post(PATH + suffix).with(user(principal("ADMIN"))))
                // then: 보안 계층이 403으로 차단하고 서비스 미호출
                .andExpect(status().isForbidden());
        verifyNoInteractions(records);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/91/edit", "/91/delete", "/91/edit?inline=true", "/91/delete?inline=true"})
    void parentCannotWriteEvenWithCsrf(String suffix) throws Exception {
        // given: 유효한 CSRF 토큰을 갖춘 PARENT

        // when: 운영 기록의 쓰기 경로에 직접 POST
        mvc.perform(post(PATH + suffix).with(user("parent").roles("PARENT")).with(csrf()))
                // then: 모든 쓰기 경로에서 403과 서비스 미호출을 보장
                .andExpect(status().isForbidden());
        verifyNoInteractions(records);
    }

    @Test
    void historyShowsOldRecordsAndPagination() throws Exception {
        // given: 3개월보다 오래된 비활성 학생 기록이 포함된 전체 이력 두 번째 페이지
        var old = new SwimRecordService.RecordDetail(91, 11, "박비활성", ChildStatus.INACTIVE,
                LocalDate.of(2020, 1, 1), SwimStroke.FREESTYLE, 50, 80120, 3);
        when(records.findHistory(1, null, "", null, null))
                .thenReturn(new PageImpl<>(List.of(old), PageRequest.of(1, 20), 41));

        // when: 전체 이력의 두 번째 페이지를 조회
        mvc.perform(get(PATH + "/history").param("page", "1").with(user(principal("COACH"))))
                // then: 기간 제한 없는 오래된 기록과 앞뒤 페이지·수정 링크 표시
                .andExpect(status().isOk()).andExpect(view().name("swim/history"))
                .andExpect(content().string(containsString("2020-01-01")))
                .andExpect(content().string(containsString("1:20.12")))
                .andExpect(content().string(containsString("/records/main/history?page=0")))
                .andExpect(content().string(containsString("/records/main/history?page=2")))
                .andExpect(content().string(not(containsString("기간 제한 없이 최신 측정일부터 표시합니다."))))
                .andExpect(model().attribute("recordReturnTo",
                        PATH + "/history?page=1&measuredOn=&childName=&distanceM=&stroke="))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        verify(records).findHistory(1, null, "", null, null);
    }

    @ParameterizedTest
    @EnumSource(value = SwimStroke.class, names = {"FREESTYLE", "IM"})
    void historySearchPreservesAllFiltersInPaginationAndLanguageReturnPath(SwimStroke stroke) throws Exception {
        // given: 날짜·이름·거리·영법으로 검색한 결과의 두 번째 페이지
        var record = new SwimRecordService.RecordDetail(91, 11, "김활성", ChildStatus.ACTIVE,
                DATE, stroke, 50, 80120, 3);
        when(records.findHistory(1, DATE, "김", 50, stroke))
                .thenReturn(new PageImpl<>(List.of(record), PageRequest.of(1, 20), 41));
        String query = "&measuredOn=2026-09-03&childName=%EA%B9%80&distanceM=50&stroke=" + stroke;

        // when: 이름 앞뒤 공백을 포함한 네 가지 검색 조건을 제출
        String html = mvc.perform(get(PATH + "/history").with(user(principal("COACH"))).locale(Locale.KOREAN)
                        .param("page", "1").param("measuredOn", DATE.toString())
                        .param("childName", "  김  ").param("distanceM", "50").param("stroke", stroke.name()))
                .andExpect(status().isOk())
                .andExpect(model().attribute("historyMeasuredOn", DATE))
                .andExpect(model().attribute("historyChildName", "김"))
                .andExpect(model().attribute("historyDistanceM", 50))
                .andExpect(model().attribute("historyStroke", stroke))
                .andExpect(model().attribute("recordReturnTo", PATH + "/history?page=1" + query))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn().getResponse().getContentAsString();

        // then: 검색값을 서비스·입력칸에 유지하고 페이지 이동·언어 전환도 같은 조건을 사용
        verify(records).findHistory(1, DATE, "김", 50, stroke);
        assertThat(html).contains("name=\"measuredOn\"", "name=\"childName\"", "value=\"김\"",
                        "name=\"distanceM\"", "name=\"stroke\"")
                .contains("href=\"" + PATH + "/history?page=0" + query.replace("&", "&amp;") + "\"",
                        "href=\"" + PATH + "/history?page=2" + query.replace("&", "&amp;") + "\"",
                        "value=\"" + PATH + "/history?page=1" + query.replace("&", "&amp;") + "\"",
                        "href=\"" + PATH + "/history\"");
    }

    @Test
    void historySearchEscapesStudentNameWithoutDiscardingSearchText() throws Exception {
        // given: HTML 속성이나 태그로 해석되면 안 되는 이름 검색어와 빈 검색 결과
        String name = "\"><script>alert(1)</script>";
        when(records.findHistory(0, null, name, null, null)).thenReturn(new PageImpl<>(List.of()));
        String returnTo = PATH + "/history?page=0&measuredOn=&childName="
                + URLEncoder.encode(name, StandardCharsets.UTF_8) + "&distanceM=&stroke=";

        // when: 특수문자를 포함한 이름으로 검색
        String html = mvc.perform(get(PATH + "/history").with(user(principal("ADMIN"))).param("childName", name))
                .andExpect(status().isOk())
                .andExpect(model().attribute("historyChildName", name))
                .andExpect(model().attribute("recordReturnTo", returnTo))
                .andReturn().getResponse().getContentAsString();

        // then: 검색어를 그대로 전달하되 입력값은 HTML 이스케이프하고 복귀 URL은 인코딩
        verify(records).findHistory(0, null, name, null, null);
        assertThat(html).contains("value=\"&quot;&gt;&lt;script&gt;alert(1)&lt;/script&gt;\"")
                .contains(returnTo.replace("&", "&amp;"))
                .doesNotContain("<script>alert(1)</script>");
    }

    @ParameterizedTest
    @CsvSource({"measuredOn, not-a-date", "stroke, UNKNOWN", "distanceM, not-a-number"})
    void malformedHistoryFilterReturnsNoStore400WithoutAccessingRecords(String field, String value) throws Exception {
        // given: 날짜·거리·영법 중 하나가 지정된 형식에 맞지 않는 검색 조건

        // when: 잘못된 조건으로 전체 기록 검색을 요청
        mvc.perform(get(PATH + "/history").with(user(principal("COACH"))).param(field, value))
                // then: 학생 정보 없이 400과 캐시 금지를 반환하고 조회 서비스를 호출하지 않음
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(not(containsString("김활성"))));
        verifyNoInteractions(records);
    }

    @Test
    void rejectedHistoryNameLengthReturnsNoStore400WithoutRenderingStudentData() throws Exception {
        // given: 서비스가 허용 길이 100자를 넘는 이름 검색어를 거부하는 상황
        String name = "김".repeat(101);
        when(records.findHistory(0, null, name, null, null))
                .thenThrow(new SwimRecordValidationException(SwimRecordValidationException.Reason.INVALID_INPUT));

        // when: 너무 긴 이름으로 검색
        mvc.perform(get(PATH + "/history").with(user(principal("COACH"))).param("childName", name))
                // then: 검색 화면이나 학생 명단 대신 개인정보 없는 400과 캐시 금지 응답
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(not(containsString("김활성"))));
        verify(records).findHistory(0, null, name, null, null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "COACH"})
    void inlineUpdateReturnsNormalizedTimeVersionAndPersonalBestWithoutSavingOtherRows(String role)
            throws Exception {
        // given: 대상 기록 수정값과 함께 전송된 다른 학생의 아직 저장하지 않은 입력
        var command = new SwimRecordService.UpdateCommand(11, 3L, DATE, SwimStroke.FREESTYLE, 50, 64_000);
        when(records.update(42L, 91L, command)).thenReturn(4L);
        when(records.findPersonalBest(11L, SwimStroke.FREESTYLE, 50)).thenReturn(63_990);

        // when: ADMIN 또는 COACH가 대상 행의 현장 표기 시간을 인라인 수정
        mvc.perform(inlineEdit(role, "1'04")
                        .param("entries[1].childId", "12")
                        .param("entries[1].time", "2:10.55"))
                // then: 대상 행만 수정하고 정규화 시간·저장 버전·갱신된 PB를 캐시 금지 JSON으로 반환
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.message").value("기록을 수정했습니다."))
                .andExpect(jsonPath("$.time").value("1:04.00"))
                .andExpect(jsonPath("$.version").value(4))
                .andExpect(jsonPath("$.personalBest").value("1:03.99"));
        verify(records).update(42L, 91L, command);
        verify(records).findPersonalBest(11L, SwimStroke.FREESTYLE, 50);
        verify(records, never()).saveBatch(anyLong(), any());
    }

    @Test
    void adminInlineDeleteReturnsEmptyRecordSnapshotWithoutSavingOtherRows() throws Exception {
        // given: 삭제할 기존 기록과 함께 전송된 다른 학생의 아직 저장하지 않은 입력
        when(records.findPersonalBest(11L, SwimStroke.FREESTYLE, 50)).thenReturn(null);

        // when: 관리자가 확인을 마친 대상 행만 인라인 삭제
        mvc.perform(inlineDelete("ADMIN")
                        .param("entries[1].childId", "12")
                        .param("entries[1].time", "2:10.55"))
                // then: 삭제된 값·버전은 비우고 PB가 없음을 빈 문자열로 알리는 캐시 금지 JSON을 반환
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.message").value("기록을 삭제했습니다."))
                .andExpect(jsonPath("$.time").value(""))
                .andExpect(jsonPath("$.version").value(nullValue()))
                .andExpect(jsonPath("$.personalBest").value(""));
        verify(records).find(91L);
        verify(records).delete(42L, 91L, 11L, 3L);
        verify(records).findPersonalBest(11L, SwimStroke.FREESTYLE, 50);
        verify(records, never()).saveBatch(anyLong(), any());
    }

    @Test
    void invalidInlineTimeReturnsBadRequestWithNoRecordSnapshot() throws Exception {
        // given: 허용하는 소수 둘째 자리를 넘긴 인라인 수정 시간

        // when: 관리자가 잘못된 시간을 인라인 수정으로 제출
        mvc.perform(inlineEdit("ADMIN", "1:20.123"))
                // then: 저장 서비스 없이 입력 오류와 null 스냅샷을 캐시 금지 JSON으로 반환
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.message").value(containsString("기록을 확인해 주세요.")))
                .andExpect(jsonPath("$.time").value(nullValue()))
                .andExpect(jsonPath("$.version").value(nullValue()))
                .andExpect(jsonPath("$.personalBest").value(nullValue()));
        verify(records, never()).update(anyLong(), anyLong(), any());
        verify(records, never()).findPersonalBest(anyLong(), any(), anyInt());
        verify(records, never()).saveBatch(anyLong(), any());
    }

    @Test
    void staleInlineUpdateReturnsConflictWithoutRefreshingTheSubmittedSnapshot() throws Exception {
        // given: 화면을 연 뒤 다른 운영자가 먼저 변경해 제출 버전이 오래된 기록
        doThrow(new SwimRecordValidationException(SwimRecordValidationException.Reason.STALE_RECORD))
                .when(records).update(anyLong(), anyLong(), any());

        // when: 강사가 이전 버전으로 인라인 수정을 제출
        mvc.perform(inlineEdit("COACH", "1:21.23"))
                // then: 최신값을 자동 조회하지 않고 충돌 안내와 null 스냅샷을 캐시 금지 JSON으로 반환
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.message").value(containsString("최신 기록을 확인해 주세요.")))
                .andExpect(jsonPath("$.time").value(nullValue()))
                .andExpect(jsonPath("$.version").value(nullValue()))
                .andExpect(jsonPath("$.personalBest").value(nullValue()));
        verify(records, never()).find(anyLong());
        verify(records, never()).findPersonalBest(anyLong(), any(), anyInt());
    }

    @Test
    void staleInlineDeleteReturnsConflictWithoutRefreshingTheRecordSnapshot() throws Exception {
        // given: 삭제 확인 뒤 다른 운영자가 먼저 수정해 제출 버전이 오래된 기존 기록
        doThrow(new SwimRecordValidationException(SwimRecordValidationException.Reason.STALE_RECORD))
                .when(records).delete(42L, 91L, 11L, 3L);

        // when: 관리자가 이전 버전으로 인라인 삭제를 제출
        mvc.perform(inlineDelete("ADMIN"))
                // then: 삭제 후 조회나 자동 재시도 없이 충돌 안내와 null 스냅샷을 반환
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.message").value(containsString("최신 기록을 확인해 주세요.")))
                .andExpect(jsonPath("$.time").value(nullValue()))
                .andExpect(jsonPath("$.version").value(nullValue()))
                .andExpect(jsonPath("$.personalBest").value(nullValue()));
        verify(records).find(91L);
        verify(records).delete(42L, 91L, 11L, 3L);
        verify(records, never()).findPersonalBest(anyLong(), any(), anyInt());
    }

    @Test
    void alreadyDeletedInlineRecordReturnsConflictBeforeAnotherDeleteAttempt() throws Exception {
        // given: 확인 뒤 다른 운영자가 먼저 물리 삭제해 더는 조회할 수 없는 기록
        when(records.find(91L)).thenThrow(new SwimRecordNotFoundException());

        // when: 관리자가 이전 화면에서 해당 기록의 인라인 삭제를 제출
        mvc.perform(inlineDelete("ADMIN"))
                // then: 두 번째 삭제를 실행하지 않고 충돌 안내와 null 스냅샷을 반환
                .andExpect(status().isConflict())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.message").value(containsString("최신 기록을 확인해 주세요.")))
                .andExpect(jsonPath("$.time").value(nullValue()))
                .andExpect(jsonPath("$.version").value(nullValue()))
                .andExpect(jsonPath("$.personalBest").value(nullValue()));
        verify(records).find(91L);
        verify(records, never()).delete(anyLong(), anyLong(), anyLong(), any());
        verify(records, never()).findPersonalBest(anyLong(), any(), anyInt());
    }

    @ParameterizedTest
    @CsvSource({"ADMIN, BACKSTROKE", "COACH, BACKSTROKE", "ADMIN, IM", "COACH, IM"})
    void eitherRoleCanCorrectDateStrokeDistanceAndTime(String role, SwimStroke stroke) throws Exception {
        // given: 기존 학생 ID와 버전, 정정할 측정 조건과 시간

        // when: 다른 작성자의 기록을 포함해 운영자가 개별 수정
        mvc.perform(post(PATH + "/91/edit").with(user(principal(role))).with(csrf()).locale(Locale.KOREAN)
                        .param("childId", "11").param("expectedVersion", "3")
                        .param("measuredOn", "2026-08-01").param("stroke", stroke.name())
                        .param("distanceM", "100").param("time", "2:20.99"))
                // then: 시간과 측정 조건 정정 명령을 전달하고 전체 이력으로 복귀
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(PATH + "/history"))
                .andExpect(flash().attribute("recordSuccess", "기록을 수정했습니다."));
        verify(records).update(42L, 91L, new SwimRecordService.UpdateCommand(11, 3L,
                LocalDate.of(2026, 8, 1), stroke, 100, 140990));
    }

    @ParameterizedTest
    @CsvSource(value = {"1'04|64000", "1'22|82000", "30.4|30400", "43.7|43700", "1:20.3|80300", "50.4|50400"},
            delimiter = '|', quoteCharacter = '"')
    void editingAcceptsPoolsideTimeNotationAsIntegerMilliseconds(String time, int elapsedMs) throws Exception {
        // given: 현장에서 쓰는 분·초 또는 초 단위 소수 표기로 정정할 기록

        // when: 운영자가 해당 표기로 기존 기록을 수정
        mvc.perform(post(PATH + "/91/edit").with(user(principal("COACH"))).with(csrf())
                        .param("childId", "11").param("expectedVersion", "3")
                        .param("measuredOn", DATE.toString()).param("stroke", "FREESTYLE")
                        .param("distanceM", "50").param("time", time))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(PATH + "/history"));

        // then: 원래 학생·버전을 유지하며 시간만 정수 밀리초로 전달
        verify(records).update(42L, 91L, new SwimRecordService.UpdateCommand(11, 3L,
                DATE, SwimStroke.FREESTYLE, 50, elapsedMs));
    }

    @Test
    void editPageShowsInactiveRecordWithoutParentContactInformation() throws Exception {
        // given: 비활성 학생의 기존 기록
        when(records.find(91L)).thenReturn(new SwimRecordService.RecordDetail(91, 11, "박비활성", ChildStatus.INACTIVE,
                DATE, SwimStroke.FREESTYLE, 50, 80120, 3));

        // when: 강사가 기록 수정 화면을 조회
        mvc.perform(get(PATH + "/91/edit").with(user(principal("COACH"))).locale(Locale.KOREAN))
                // then: 비활성 안내와 수정 폼을 제공하며 삭제 링크와 학부모 연락처는 노출하지 않음
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("비활성 학생입니다")))
                .andExpect(content().string(not(containsString("/records/main/91/delete"))))
                .andExpect(content().string(not(containsString("swim-edit-time-help"))))
                .andExpect(content().string(not(containsString("aria-describedby=\"time-error\""))))
                .andExpect(content().string(not(containsString("m:ss.SS 형식"))))
                .andExpect(content().string(not(containsString("대표 학부모"))));
    }

    @Test
    void editValidationPreservesEnteredValueAndVersion() throws Exception {
        // given: 사용자가 기존 시간을 잘못 입력한 수정 폼

        // when: 세 자리 소수를 포함한 개별 기록 수정 요청
        mvc.perform(post(PATH + "/91/edit").with(user(principal("COACH"))).with(csrf())
                        .param("childId", "11").param("expectedVersion", "3")
                        .param("measuredOn", DATE.toString()).param("stroke", "FREESTYLE")
                        .param("distanceM", "50").param("time", "1:20.123"))
                // then: 400과 사용자가 입력한 값을 유지하며 DB 수정 미호출
                .andExpect(status().isBadRequest()).andExpect(view().name("swim/edit"))
                .andExpect(content().string(containsString("value=\"1:20.123\"")))
                .andExpect(content().string(containsString("aria-describedby=\"time-error\"")))
                .andExpect(content().string(containsString("id=\"time-error\"")))
                .andExpect(content().string(not(containsString("swim-edit-time-help"))))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .containsPattern("name=\"expectedVersion\"[^>]*value=\"3\""));
        verify(records, never()).update(anyLong(), anyLong(), any());
    }

    @Test
    void adminEditPageExposesDeleteConfirmationLink() throws Exception {
        // given: 삭제 권한이 있는 관리자와 기존 수영 기록

        // when: 기록 수정 화면을 조회
        mvc.perform(get(PATH + "/91/edit").with(user(principal("ADMIN"))))
                // then: 별도 삭제 확인 화면으로 이동할 링크를 제공
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/records/main/91/delete")));
    }

    @Test
    void coachCannotOpenDeleteConfirmation() throws Exception {
        // given: 수영 기록을 수정할 수 있지만 삭제 권한은 없는 강사

        // when: 삭제 확인 화면 URL로 직접 접근
        mvc.perform(get(PATH + "/91/delete").with(user(principal("COACH"))))
                // then: 기록을 조회하기 전에 요청을 거부
                .andExpect(status().isForbidden());
        verifyNoInteractions(records);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void coachCannotDeleteEvenWithCsrfAndCurrentVersion(boolean inline) throws Exception {
        // given: 강사 계정과 올바른 CSRF·기록 ID·학생 ID·버전
        var request = post(PATH + "/91/delete").with(user(principal("COACH"))).with(csrf())
                .param("childId", "11").param("expectedVersion", "3");
        if (inline) {
            request.queryParam("inline", "true").accept(MediaType.APPLICATION_JSON);
        }

        // when: 일반 확인 또는 인라인 삭제 요청을 직접 전송
        mvc.perform(request)
                // then: 삭제 서비스를 호출하지 않고 403으로 거부
                .andExpect(status().isForbidden());
        verifyNoInteractions(records);
    }

    @Test
    void deleteGetOnlyShowsExplicitConfirmation() throws Exception {
        // given: 삭제 여부를 확인하려는 관리자와 기존 기록

        // when: 삭제 확인 GET 화면 조회
        mvc.perform(get(PATH + "/91/delete").with(user(principal("ADMIN"))).locale(Locale.KOREAN))
                // then: 영구 삭제 경고·기록 시간·CSRF 폼만 표시하고 삭제하지 않음
                .andExpect(status().isOk()).andExpect(view().name("swim/delete"))
                .andExpect(content().string(containsString("이 기록 영구 삭제")))
                .andExpect(content().string(containsString("1:20.12")))
                .andExpect(content().string(containsString("name=\"_csrf\"")));
        verify(records, never()).delete(anyLong(), anyLong(), anyLong(), any());
    }

    @Test
    void adminCanConfirmDeletion() throws Exception {
        // given: 삭제할 기록 ID·학생 ID·확인 시점 버전

        // when: 명시적 확인 폼을 POST로 제출
        mvc.perform(post(PATH + "/91/delete").with(user(principal("ADMIN"))).with(csrf()).locale(Locale.KOREAN)
                        .param("childId", "11").param("expectedVersion", "3"))
                // then: 세션 작성자로 삭제하고 이력 화면으로 복귀
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(PATH + "/history"))
                .andExpect(flash().attribute("recordSuccess", "기록을 삭제했습니다."));
        verify(records).delete(42, 91, 11, 3L);
    }

    @Test
    void staleDeleteKeepsOldVersionAndRequiresNewConfirmation() throws Exception {
        // given: 삭제 확인 후 다른 운영자가 버전 4로 수정한 기록
        doThrow(new SwimRecordValidationException(SwimRecordValidationException.Reason.STALE_RECORD))
                .when(records).delete(42, 91, 11, 3L);
        when(records.find(91L)).thenReturn(detail(4));

        // when: 버전 3으로 삭제 요청
        mvc.perform(post(PATH + "/91/delete").with(user(principal("ADMIN"))).with(csrf()).locale(Locale.KOREAN)
                        .param("childId", "11").param("expectedVersion", "3"))
                // then: 409에서 기존 버전을 유지하고 최신 내용 재확인을 요구하며 삭제 버튼은 비활성
                .andExpect(status().isConflict())
                .andExpect(content().string(containsString("최신 기록 다시 확인")))
                .andExpect(content().string(containsString("disabled=\"disabled\"")))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .containsPattern("name=\"expectedVersion\"[^>]*value=\"3\""));
    }

    @Test
    void concurrentlyDeletedEditReturnsConflictAndKeepsSubmittedTime() throws Exception {
        // given: 수정하는 사이 다른 사용자가 기록을 완전히 삭제한 상황
        doThrow(new SwimRecordValidationException(SwimRecordValidationException.Reason.STALE_RECORD))
                .when(records).update(anyLong(), anyLong(), any());
        when(records.find(91L)).thenThrow(new SwimRecordNotFoundException());

        // when: 삭제된 기록의 원래 버전과 사용자 입력으로 수정 요청
        mvc.perform(post(PATH + "/91/edit").with(user(principal("COACH"))).with(csrf())
                        .param("childId", "11").param("expectedVersion", "3")
                        .param("measuredOn", DATE.toString()).param("stroke", "FREESTYLE")
                        .param("distanceM", "50").param("time", "1:21.23"))
                // then: 404로 바꾸지 않고 409에서 입력을 보존하며 명시적 최신 이력 조회 제공
                .andExpect(status().isConflict()).andExpect(view().name("swim/missing"))
                .andExpect(content().string(containsString("1:21.23")))
                .andExpect(content().string(containsString("/records/main/history")))
                .andExpect(content().string(not(containsString("action=\"/records/main/91/edit\""))));
    }

    @Test
    void concurrentlyDeletedDeleteReturnsConflictInsteadOf404() throws Exception {
        // given: 다른 사용자가 먼저 같은 기록의 삭제를 완료한 상황
        doThrow(new SwimRecordValidationException(SwimRecordValidationException.Reason.STALE_RECORD))
                .when(records).delete(42, 91, 11, 3L);
        when(records.find(91L)).thenThrow(new SwimRecordNotFoundException());

        // when: 이전 삭제 확인 폼으로 다시 삭제 요청
        mvc.perform(post(PATH + "/91/delete").with(user(principal("ADMIN"))).with(csrf()).locale(Locale.KOREAN)
                        .param("childId", "11").param("expectedVersion", "3"))
                // then: 409 안내로 충돌을 알려주고 전체 이력 재조회 경로 제공
                .andExpect(status().isConflict()).andExpect(view().name("swim/missing"))
                .andExpect(content().string(containsString("기록 변경 충돌")))
                .andExpect(content().string(containsString("/records/main/history")));
    }

    @Test
    void unknownRecordReturnsNoStore404() throws Exception {
        // given: 존재하지 않는 기록 ID
        when(records.find(999L)).thenThrow(new SwimRecordNotFoundException());

        // when: 해당 기록 수정 화면 조회
        mvc.perform(get(PATH + "/999/edit").with(user(principal("COACH"))))
                // then: 404 화면과 캐시 금지를 제공
                .andExpect(status().isNotFound()).andExpect(view().name("error/404"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
    }

    private static MockHttpServletRequestBuilder batch(String role, String time) {
        return post(PATH).with(user(principal(role))).with(csrf()).locale(Locale.KOREAN)
                .param("measuredOn", DATE.toString()).param("stroke", "FREESTYLE").param("distanceM", "50")
                .param("entries[0].childId", "11").param("entries[0].recordId", "91")
                .param("entries[0].expectedVersion", "3").param("entries[0].time", time);
    }

    private static MockHttpServletRequestBuilder inlineEdit(String role, String time) {
        return post(PATH + "/91/edit").queryParam("inline", "true")
                .with(user(principal(role))).with(csrf()).locale(Locale.KOREAN)
                .param("childId", "11").param("expectedVersion", "3")
                .param("measuredOn", DATE.toString()).param("stroke", "FREESTYLE")
                .param("distanceM", "50").param("time", time);
    }

    private static MockHttpServletRequestBuilder inlineDelete(String role) {
        return post(PATH + "/91/delete").queryParam("inline", "true")
                .with(user(principal(role))).with(csrf()).locale(Locale.KOREAN)
                .param("childId", "11").param("expectedVersion", "3");
    }

    private static SsamsPrincipal principal(String role) {
        AppUser staff = role.equals("ADMIN") ? AppUser.createAdmin("admin", "encoded", "관리자")
                : AppUser.createCoach("coach", "encoded", "강사");
        ReflectionTestUtils.setField(staff, "id", 42L);
        return SsamsPrincipal.from(staff);
    }

    private static SwimRecordService.Register register() {
        return new SwimRecordService.Register(DATE, SwimStroke.FREESTYLE, 50, List.of(
                new SwimRecordService.StudentRow(11, "김활성", ChildStatus.ACTIVE, 91L, 3L, 80120, 79000),
                new SwimRecordService.StudentRow(12, "이신규", ChildStatus.ACTIVE, null, null, null, null),
                new SwimRecordService.StudentRow(13, "박비활성", ChildStatus.INACTIVE, 93L, 1L, 85000, 85000)));
    }

    private static SwimRecordService.RecordDetail detail(long version) {
        return new SwimRecordService.RecordDetail(91, 11, "김활성", ChildStatus.ACTIVE, DATE,
                SwimStroke.FREESTYLE, 50, 80120, version);
    }
}
