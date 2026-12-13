package com.ssams.swim.web.parent;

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
import com.ssams.child.application.ChildDashboardNotFoundException;
import com.ssams.child.application.MyChildSummary;
import com.ssams.child.application.ParentChildDashboard;
import com.ssams.child.application.ParentChildDashboardService;
import com.ssams.child.application.UnavailableParentAccountException;
import com.ssams.child.domain.SwimLevel;
import com.ssams.global.i18n.LanguageSession;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SafeHtmlNotFoundForwarder;
import com.ssams.swim.application.ParentRecordService;
import com.ssams.swim.web.SwimRecordGraph;
import com.ssams.swim.application.IntervalRecordService;
import com.ssams.swim.application.ParentRecordService.IntervalRecords;
import com.ssams.swim.application.SwimRecordGraphService.MainEntry;
import com.ssams.swim.application.ParentRecordService.MainRecords;
import com.ssams.swim.application.SwimRecordValidationException;
import com.ssams.swim.domain.SwimStroke;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static com.ssams.swim.application.SwimRecordValidationException.Reason.INVALID_INPUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.stringContainsInOrder;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@WebMvcTest(value = ParentRecordController.class, properties = "ssams.parent-record.interval-visible=true")
@Import({SecurityConfig.class, RoleBasedAuthenticationSuccessHandler.class,
        SafeAccessDeniedHandler.class, SafeAuthenticationEntryPoint.class,
        SafeAuthenticationFailureHandler.class, SafeHtmlNotFoundForwarder.class, LocalizedMessages.class})
@DisplayName("학부모 기록 웹 테스트")
class ParentRecordWebIntegrationTest {

    private static final long PARENT_ID = 31L;
    private static final long CHILD_ID = 42L;
    private static final LocalDate TODAY = LocalDate.of(2026, 9, 3);
    private static final String PATH = "/parent/children/42/records";

    @Autowired
    MockMvc mvc;

    @MockitoBean
    UserDetailsService userDetailsService;

    @MockitoBean
    LanguageSession languageSession;

    @MockitoBean
    AccountSettingsService languagePreferenceService;

    @MockitoBean
    ParentRecordService records;

    @MockitoBean
    ParentChildDashboardService dashboards;

    @MockitoBean
    AppUserRepository appUserRepository;

    private SsamsPrincipal parent;

    @BeforeEach
    void setUp() {
        reset(records);
        when(appUserRepository.existsByIdAndStatus(anyLong(), any(UserStatus.class))).thenReturn(true);
        AppUser account = AppUser.createInvitedParent("학부모", null, null);
        account.completeInvitation("parent.records", "{noop}password");
        ReflectionTestUtils.setField(account, "id", PARENT_ID);
        parent = SsamsPrincipal.from(account);
        when(records.findMain(anyLong(), anyLong(), any(), anyInt(), anyInt()))
                .thenReturn(main(List.of(new MainEntry(TODAY.minusDays(1), 65_010),
                        new MainEntry(TODAY, 64_250)), 64_250));
        when(records.findIntervals(anyLong(), anyLong(), anyInt()))
                .thenReturn(new IntervalRecords(dashboard("가은"), new PageImpl<>(List.of(
                        day(interval(TODAY, "자유형 발차기", 50))))));
    }

    @Test
    @DisplayName("기본 조회는 자유형 50m 메인 기록과 전체 PB·고정 소수 두 자리 이력을 표시한다")
    void defaultsShowMainRecordsAndCanonicalLinks() throws Exception {
        // given: 날짜별 메인 기록 두 건과 전체 기간 PB

        // when: 학부모가 필터를 생략하고 자녀 기록을 조회
        // then: 기본 선택값과 자녀 전환 링크, no-store, 정확한 시간 표시를 제공함
        mvc.perform(get(PATH).locale(Locale.KOREAN).with(user(parent)))
                .andExpect(status().isOk())
                .andExpect(view().name("swim/parent/records"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(content().string(containsString("href=\"/css/parent-record-chart.css\"")))
                .andExpect(content().string(containsString("메인 기록")))
                .andExpect(content().string(containsString("자유형 50m 최고 기록 (PB)")))
                .andExpect(content().string(matchesPattern("(?s).*value=\"FREESTYLE\"\\s+selected=\"selected\".*")))
                .andExpect(content().string(matchesPattern("(?s).*value=\"50\"\\s+selected=\"selected\".*")))
                .andExpect(content().string(not(containsString("class=\"language-switcher\""))))
                .andExpect(content().string(containsString("href=\"/parent/children/43/records?tab=main&amp;stroke=FREESTYLE&amp;distanceM=50&amp;page=0\"")))
                .andExpect(content().string(containsString("aria-label=\"자녀 선택\"")))
                .andExpect(content().string(containsString("1:04.25")))
                .andExpect(content().string(containsString("1:05.01")))
                .andExpect(content().string(not(containsString("class=\"selector-label\""))))
                .andExpect(content().string(not(containsString(
                        "선택한 영법과 거리의 기록을 최신 측정일 순으로 표시합니다."))))
                .andExpect(content().string(not(containsString("/edit"))))
                .andExpect(content().string(not(containsString("/delete"))))
                .andExpect(content().string(not(containsString("createdBy"))))
                .andExpect(content().string(not(containsString("recordId"))));
        verify(records).findMain(PARENT_ID, CHILD_ID, SwimStroke.FREESTYLE, 50, 0);
    }

    @Test
    @DisplayName("메인 기록은 홈과 공유하는 마스킹된 그래프 표현 모델을 사용한다")
    void mainRecordsUseSharedRedactedGraphPresenter() throws Exception {
        // given: 최근 측정일과 시간이 포함된 메인 기록 두 건

        // when: 학부모가 메인 기록 화면을 조회
        var result = mvc.perform(get(PATH).with(user(parent)))
                .andExpect(status().isOk())
                .andReturn();

        // then: 공용 그래프 모델로 좌표를 전달하되 문자열 표현에는 기록 원문을 노출하지 않음
        Object model = result.getModelAndView().getModel().get("recordGraph");
        assertThat(model).isInstanceOf(SwimRecordGraph.class);
        SwimRecordGraph graph = (SwimRecordGraph) model;
        assertThat(graph.points()).hasSize(2);
        assertThat(graph.toString()).isEqualTo("SwimRecordGraph{records=[REDACTED]}")
                .doesNotContain(TODAY.toString(), "1:04.25");
        assertThat(graph.points().getFirst().toString()).isEqualTo("Point{record=[REDACTED]}")
                .doesNotContain(TODAY.minusDays(1).toString(), "1:05.01");
        var sourcePoints = new ArrayList<>(graph.points());
        var copiedGraph = new SwimRecordGraph(sourcePoints, graph.line(), graph.upperTime(), graph.middleTime(),
                graph.lowerTime(), graph.firstDate(), graph.lastDate(), graph.markedDate());
        sourcePoints.clear();
        assertThat(copiedGraph.points()).hasSize(2);
        assertThatThrownBy(copiedGraph.points()::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    @ParameterizedTest(name = "[{index}] 비학부모 역할 {0}")
    @ValueSource(strings = {"ADMIN", "COACH"})
    @DisplayName("ADMIN·COACH는 학부모 기록 URL에 접근할 수 없다")
    void otherRolesAreDenied(String role) throws Exception {
        // given: 학부모가 아닌 관리용 역할

        // when: 해당 역할이 학부모 기록 URL을 요청
        // then: 저장소 조회 없이 안전한 403을 반환함
        mvc.perform(get(PATH).with(user("staff").roles(role)))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
        verifyNoInteractions(records);
    }

    @Test
    @DisplayName("익명 학부모 기록 요청은 로그인으로 이동한다")
    void anonymousRequiresLogin() throws Exception {
        // given: 로그인하지 않은 요청

        // when: 자녀 기록 페이지를 조회
        // then: 기록 조회 없이 로그인으로 이동함
        mvc.perform(get(PATH)).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login"));
        verifyNoInteractions(records);
    }

    @ParameterizedTest(name = "[{index}] {0}={1}")
    @MethodSource("invalidParameters")
    @DisplayName("잘못된 탭·영법·거리·페이지는 입력 내용을 노출하지 않는 400으로 거부한다")
    void invalidQueriesReturnSafeBadRequest(String parameter, String value) throws Exception {
        // given: 허용되지 않은 필터나 잘못된 숫자 형식

        // when: 학부모가 쿼리 값으로 제출
        // then: 조회하지 않고 캐시되지 않는 400 응답을 반환함
        mvc.perform(get(PATH).queryParam(parameter, value).with(user(parent)))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"));
        verifyNoInteractions(records);
    }

    @Test
    @DisplayName("저장소 페이지 상한을 초과한 요청도 안전한 400으로 반환한다")
    void applicationValidationBecomesBadRequest() throws Exception {
        // given: JPA offset 범위를 초과해 거절된 페이지 요청
        when(records.findMain(PARENT_ID, CHILD_ID, SwimStroke.FREESTYLE, 50, 85_899_346))
                .thenThrow(new SwimRecordValidationException(INVALID_INPUT));

        // when: 웹이 유효한 정수이나 너무 큰 페이지를 조회
        // then: 내부 오류가 아닌 no-store 400 응답을 반환함
        mvc.perform(get(PATH).queryParam("page", "85899346").with(user(parent)))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"));
    }

    @ParameterizedTest(name = "[{index}] 미연결 자녀 {0} 탭")
    @ValueSource(strings = {"main", "interval"})
    @DisplayName("타인·미연결·없는 자녀는 공통 학부모 404로 처리한다")
    void inaccessibleChildUsesSameNotFound(String tab) throws Exception {
        // given: 자녀 접근 경계에서 대상 자녀 조회를 거절
        when(records.findMain(anyLong(), anyLong(), any(), anyInt(), anyInt()))
                .thenThrow(new ChildDashboardNotFoundException());
        when(records.findIntervals(anyLong(), anyLong(), anyInt()))
                .thenThrow(new ChildDashboardNotFoundException());

        // when: 각 탭에서 접근 불가능한 자녀를 조회
        // then: 계정·자녀 정보 없이 동일한 404 화면과 no-store를 반환함
        mvc.perform(get(PATH).queryParam("tab", tab).with(user(parent)))
                .andExpect(status().isNotFound())
                .andExpect(view().name("child/parent/not-found"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"));
    }

    @Test
    @DisplayName("세션 후 비활성화된 학부모 계정은 현재 계정 상태에 따라 403으로 거절한다")
    void unavailableParentIsForbidden() throws Exception {
        // given: 현재 계정 상태를 확인한 조회 서비스가 계정 이용 불가를 반환
        when(records.findMain(anyLong(), anyLong(), any(), anyInt(), anyInt()))
                .thenThrow(new UnavailableParentAccountException());

        // when: 기존 세션으로 기록을 조회
        // then: 캐시되지 않는 안전한 접근 거절 화면으로 처리함
        mvc.perform(get(PATH).with(user(parent)))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"));
    }

    @Test
    @DisplayName("개인혼영 기록 페이지 이동은 필터를 보존하고 탭·자녀·필터 전환은 첫 페이지부터 시작한다")
    void navigationPreservesFiltersAndResetsChangedContext() throws Exception {
        // given: 개인혼영 100m 전체 이력의 두 번째 페이지
        List<MainEntry> content = Collections.nCopies(25, new MainEntry(TODAY, 91_020));
        when(records.findMain(PARENT_ID, CHILD_ID, SwimStroke.IM, 100, 1)).thenReturn(
                new MainRecords(dashboard("가은"), TODAY, TODAY.minusMonths(3), SwimStroke.IM, 100,
                        91_020, TODAY, List.of(new MainEntry(TODAY, 91_020)),
                        new PageImpl<>(content, PageRequest.of(1, 25), 60), List.of(), null));

        // when: 개인혼영의 두 번째 이력 페이지를 조회
        String html = mvc.perform(get(PATH).queryParam("stroke", "IM").queryParam("distanceM", "100")
                        .queryParam("page", "1").locale(Locale.KOREAN).with(user(parent))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // then: 개인혼영 표시와 필터를 유지하고 이력 이동만 페이지를 증가시키며 탭·자녀 전환은 페이지 0을 사용함
        assertThat(html).contains(
                "IM(개인혼영) 100m 최고 기록 (PB)",
                "href=\"/parent/children/42/records?tab=main&amp;stroke=IM&amp;distanceM=100&amp;page=2\"",
                "href=\"/parent/children/42/records?tab=interval&amp;stroke=IM&amp;distanceM=100&amp;page=0\"",
                "href=\"/parent/children/43/records?tab=main&amp;stroke=IM&amp;distanceM=100&amp;page=0\"");
        assertThat(html).containsPattern("value=\"IM\"\\s+selected=\"selected\"\\s*>IM\\(개인혼영\\)</option>");
        String filter = html.substring(html.indexOf("class=\"parent-record-filters\""), html.indexOf("</form>", html.indexOf("class=\"parent-record-filters\"")));
        assertThat(filter).doesNotContain("name=\"page\"").contains("name=\"tab\" value=\"main\"");
        verify(records).findMain(PARENT_ID, CHILD_ID, SwimStroke.IM, 100, 1);
    }

    @ParameterizedTest(name = "[{index}] 범위 밖 {0} 이력")
    @ValueSource(strings = {"main", "interval"})
    @DisplayName("마지막 페이지 삭제나 범위 밖 요청은 선택 조건을 유지한 첫 페이지로 복귀한다")
    void emptyLaterPageRedirectsToFirstPage(String tab) throws Exception {
        // given: 레코드 삭제로 인해 비어 버린 두 번째 이력 페이지
        when(records.findMain(anyLong(), anyLong(), any(), anyInt(), anyInt())).thenReturn(
                new MainRecords(dashboard("가은"), TODAY, TODAY.minusMonths(3), SwimStroke.BACKSTROKE, 100,
                        null, null, List.of(), new PageImpl<>(List.of(), PageRequest.of(1, 25), 0), List.of(), null));
        when(records.findIntervals(anyLong(), anyLong(), anyInt())).thenReturn(new IntervalRecords(
                dashboard("가은"), new PageImpl<>(List.of(), PageRequest.of(1, 25), 0)));

        // when: 기존 두 번째 페이지 링크로 이력을 조회
        // then: 캐시되지 않는 응답으로 자녀·탭·선택 필터를 보존한 첫 페이지로 이동함
        mvc.perform(get(PATH).queryParam("tab", tab).queryParam("stroke", "BACKSTROKE")
                        .queryParam("distanceM", "100").queryParam("page", "1").with(user(parent)))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(PATH + "?tab=" + tab + "&stroke=BACKSTROKE&distanceM=100&page=0"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"));
    }

    @Test
    @DisplayName("인터벌은 날짜별 카드로 묶고 첫 훈련만 펼쳐 회차 기록과 미완주·미출발을 표시한다")
    void intervalHistoryShowsRoundTimesAndStatusesForEverySession() throws Exception {
        // given: 같은 날 두 건과 전날 한 건에 완주·미완주·미출발이 포함된 인터벌
        var entry = interval(TODAY, "접영", 25);
        when(records.findIntervals(PARENT_ID, CHILD_ID, 0)).thenReturn(
                new IntervalRecords(dashboard("가은"), new PageImpl<>(List.of(day(entry, entry),
                        day(interval(TODAY.minusDays(1), "자유형", 50))))));

        // when: 개인혼영 100m 메인 선택 상태에서 인터벌 탭을 조회
        String html = mvc.perform(get(PATH).queryParam("tab", "interval").queryParam("stroke", "IM")
                        .queryParam("distanceM", "100").locale(Locale.KOREAN).with(user(parent)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then: 날짜 카드 두 개의 첫 훈련만 펼치고 모든 회차를 보존하며 안내 문구·실제 시각은 노출하지 않음
        assertThat(html).contains("접영", "25 m", "목표 인터벌", "반복 횟수", "1:20", "3회",
                        "00:45.2", "미출발", "미완주", "평균")
                .contains("aria-label=\"목표 인터벌 1:20\"", "aria-label=\"반복 횟수 3\"")
                .contains("href=\"/parent/children/42/records?tab=main&amp;stroke=IM&amp;distanceM=100&amp;page=0\"")
                .doesNotContain("1:20.00", "parent-record-filters", "parent-record-graph", "/edit", "/delete", "기록 #", "1788393600000", "1788393645250",
                        "최근 훈련부터 자녀의 회차별 측정 결과를 확인할 수 있습니다.");
        assertThat(html.split("class=\"parent-record-interval-day\"", -1)).hasSize(3);
        assertThat(html.split("class=\"parent-record-interval-entry\"", -1)).hasSize(4);
        assertThat(html.split("open=\"open\"", -1)).hasSize(2);
        assertThat(html.split("datetime=\"2026-09-03\"", -1)).hasSize(2);
        verify(records).findIntervals(PARENT_ID, CHILD_ID, 0);
    }

    @Test
    @DisplayName("완주가 없는 인터벌은 미출발·미완주 상태와 빈 평균을 표시한다")
    void intervalWithoutCompletedRoundsShowsNoAverage() throws Exception {
        // given: 미완주와 미출발만 남아 완주 평균이 없는 자녀 결과
        var entry = new IntervalRecordService.ChildResult(102, TODAY, Instant.parse("2026-09-03T01:00:00Z"),
                new IntervalRecordService.Config(50, "자유형", 80_000, 2),
                new IntervalRecordService.StudentResult(Long.toString(CHILD_ID), "가은", List.of(
                        new IntervalRecordService.RoundResult("dnf", 1_788_393_600_000L, null, null),
                        new IntervalRecordService.RoundResult("dns", null, null, null)), null));
        when(records.findIntervals(PARENT_ID, CHILD_ID, 0)).thenReturn(
                new IntervalRecords(dashboard("가은"), new PageImpl<>(List.of(day(entry)))));

        // when: 학부모가 해당 자녀의 인터벌 탭을 조회
        String html = mvc.perform(get(PATH).queryParam("tab", "interval").locale(Locale.KOREAN).with(user(parent)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then: 실패 없이 두 상태와 빈 평균을 표시하고 가짜 완주 기록을 만들지 않음
        assertThat(html).contains("미완주", "미출발", "평균", "—").doesNotContain("00:00.0", "1788393600000");
    }

    @Test
    @DisplayName("기간 밖의 PB·이력은 유지하면서 최근 3개월 그래프의 빈 상태를 별도 안내한다")
    void noRecentGraphDoesNotHideAllTimePersonalBestOrHistory() throws Exception {
        // given: 최근 3개월 이전에만 존재하는 메인 기록
        when(records.findMain(anyLong(), anyLong(), any(), anyInt(), anyInt())).thenReturn(
                new MainRecords(dashboard("가은"), TODAY, TODAY.minusMonths(3), SwimStroke.FREESTYLE, 50,
                        62_500, TODAY.minusMonths(4), List.of(),
                        new PageImpl<>(List.of(new MainEntry(TODAY.minusMonths(4), 62_500))), List.of(), null));

        // when: 메인 기록 화면을 조회
        // then: 기간 내 그래프만 비우고 과거 PB 및 전체 이력을 표시함
        mvc.perform(get(PATH).locale(Locale.KOREAN).with(user(parent))).andExpect(status().isOk())
                .andExpect(content().string(containsString("최근 3개월에 측정한 기록이 없습니다.")))
                .andExpect(content().string(containsString("1:02.50")))
                .andExpect(content().string(containsString("2026-05-03")))
                .andExpect(content().string(not(containsString("아직 기록이 없습니다."))))
                .andExpect(content().string(not(containsString("class=\"parent-record-line\""))));
    }

    @Test
    @DisplayName("기록이 전혀 없으면 PB·그래프·전체 이력의 빈 상태를 각각 표시한다")
    void entirelyEmptyMainRecordsHaveExplicitEmptyStates() throws Exception {
        // given: 선택 조건에 저장된 기록이 없음
        when(records.findMain(anyLong(), anyLong(), any(), anyInt(), anyInt())).thenReturn(main(List.of(), null));

        // when: 메인 기록 화면을 조회
        // then: 숫자 0을 실제 기록처럼 쓰지 않고 각 빈 상태를 안내함
        mvc.perform(get(PATH).locale(Locale.KOREAN).with(user(parent))).andExpect(status().isOk())
                .andExpect(content().string(containsString("아직 기록이 없습니다.")))
                .andExpect(content().string(containsString("최근 3개월에 측정한 기록이 없습니다.")))
                .andExpect(content().string(containsString("표시할 기록이 없습니다.")))
                .andExpect(content().string(not(containsString("class=\"parent-record-line\""))))
                .andExpect(content().string(not(containsString("0:00.00"))));
    }

    @Test
    @DisplayName("인터벌 빈 상태는 메인 PB나 그래프 없이 표시한다")
    void emptyIntervalHistoryIsExplicit() throws Exception {
        // given: 인터벌 기록이 없는 자녀
        when(records.findIntervals(anyLong(), anyLong(), anyInt())).thenReturn(
                new IntervalRecords(dashboard("가은"), Page.empty()));

        // when: 인터벌 기록 화면을 조회
        // then: 빈 이력을 안내하고 메인용 PB나 그래프를 렌더링하지 않음
        mvc.perform(get(PATH).queryParam("tab", "interval").locale(Locale.KOREAN).with(user(parent)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("아직 인터벌 기록이 없습니다.")))
                .andExpect(content().string(not(containsString("parent-record-pb"))))
                .andExpect(content().string(not(containsString("class=\"parent-record-line\""))));
    }

    @Test
    @DisplayName("기록 한 건은 가운데 점과 정확한 값·날짜로 나타낸다")
    void singleMeasurementHasCenteredPointAndAccessibleValue() throws Exception {
        // given: 측정 기록 한 건만 존재
        when(records.findMain(anyLong(), anyLong(), any(), anyInt(), anyInt())).thenReturn(
                main(List.of(new MainEntry(TODAY, 64_250)), 64_250));

        // when: 그래프를 포함한 메인 기록 화면을 조회
        String html = mvc.perform(get(PATH).locale(Locale.KOREAN).with(user(parent))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // then: 가짜 추세선이나 중복 설명 없이 중앙 점·정확한 값·접근 가능한 그래프 정보를 제공함
        assertThat(html).containsOnlyOnce("class=\"parent-record-point\"")
                .contains("left:50.0000%;top:50.0000%", "parent-record-single-value",
                        "1:04.25", "2026-09-03", "그래프 날짜별 기록", "전체 기록 이력",
                        "role=\"img\" aria-labelledby=\"parent-record-graph-title parent-record-graph-description\"")
                .doesNotContain("<polyline", "NaN", "Infinity", "<details", "<summary",
                        "parent-record-graph-data", "그래프 날짜별 기록 보기",
                        "측정 기록이 1건이어서 점 하나로 표시합니다.");
    }

    @Test
    @DisplayName("짧은 기록 기간은 날짜 간격에 비례한 선과 최신 기록의 점만 표시한다")
    void shortDateRangeUsesActualDaySpacing() throws Exception {
        // given: 4일 중 첫날·둘째날·넷째날에 측정한 기록
        when(records.findMain(anyLong(), anyLong(), any(), anyInt(), anyInt())).thenReturn(main(List.of(
                new MainEntry(TODAY.minusDays(3), 65_000), new MainEntry(TODAY.minusDays(2), 64_000),
                new MainEntry(TODAY, 63_000)), 63_000));

        // when: 그래프를 렌더링
        String html = mvc.perform(get(PATH).locale(Locale.KOREAN).with(user(parent))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // then: 측정 월·일과 날짜 간격에 비례한 선을 표시하고 최신 기록만 점으로 표시함
        assertThat(html).contains("left:100.0000%;", "<polyline",
                        "points=\"0.0000,50.0000 333.3333,100.0000 1000.0000,150.0000\"")
                .containsOnlyOnce("class=\"parent-record-point\"")
                .doesNotContain("left:0.0000%;", "left:33.3333%;", "parent-record-single-value", "NaN", "Infinity");
        String xAxis = html.substring(html.indexOf("class=\"parent-record-x-axis\""),
                html.indexOf("</div>", html.indexOf("class=\"parent-record-x-axis\"")));
        assertThat(xAxis).contains("<time datetime=\"2026-08-31\">8월 31일</time>",
                "<time datetime=\"2026-09-03\">9월 3일</time>");
    }

    @ParameterizedTest(name = "[{index}] 동일 시간 {0}ms")
    @ValueSource(ints = {10, 64_250, 2_147_483_640})
    @DisplayName("모든 시간이 같거나 최대·최소 입력값이어도 그래프는 유한한 좌표를 표시한다")
    void equalAndExtremeTimesProduceFiniteVisiblePoints(int elapsed) throws Exception {
        // given: 같은 시간의 기록 두 건
        when(records.findMain(anyLong(), anyLong(), any(), anyInt(), anyInt())).thenReturn(main(List.of(
                new MainEntry(TODAY.minusDays(1), elapsed), new MainEntry(TODAY, elapsed)), elapsed));

        // when: 값의 분산이 없는 그래프를 렌더링
        String html = mvc.perform(get(PATH).with(user(parent))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // then: 0으로 나누거나 정수 범위를 넘지 않으며 최신 점과 추세선을 유지함
        assertThat(html).contains("left:100.0000%;", "<polyline")
                .containsOnlyOnce("class=\"parent-record-point\"")
                .doesNotContain("NaN", "Infinity", "top:-");
    }

    @Test
    @DisplayName("메인 전체 이력은 전달된 최신순을 그대로 표시한다")
    void historyUsesNewestFirstOrder() throws Exception {
        // given: 서비스가 최신 측정일부터 반환한 세 건의 이력
        when(records.findMain(anyLong(), anyLong(), any(), anyInt(), anyInt())).thenReturn(new MainRecords(
                dashboard("가은"), TODAY, TODAY.minusMonths(3), SwimStroke.FREESTYLE, 50, 62_000, TODAY,
                List.of(), new PageImpl<>(List.of(new MainEntry(TODAY, 62_000),
                new MainEntry(TODAY.minusDays(1), 63_000), new MainEntry(TODAY.minusDays(2), 64_000))), List.of(), null));

        // when: 전체 기록 이력을 렌더링
        // then: 날짜별 최신순과 각 기록의 소수 두 자리를 유지함
        mvc.perform(get(PATH).with(user(parent))).andExpect(status().isOk())
                .andExpect(content().string(stringContainsInOrder("datetime=\"2026-09-03\"", "1:02.00",
                        "datetime=\"2026-09-02\"", "1:03.00", "datetime=\"2026-09-01\"", "1:04.00")));
    }

    @Test
    @DisplayName("학생 이름에 HTML이 있어도 실행 가능한 마크업으로 표시하지 않는다")
    void childNamesAreEscaped() throws Exception {
        // given: HTML과 따옴표를 포함한 자녀 표시 이름
        when(records.findIntervals(anyLong(), anyLong(), anyInt())).thenReturn(new IntervalRecords(
                dashboard("<script>alert(1)</script>\""), Page.empty()));

        // when: 자녀 선택을 포함한 기록 페이지를 표시
        // then: 이름을 텍스트로 이스케이프하고 스크립트 태그를 만들지 않음
        mvc.perform(get(PATH).queryParam("tab", "interval").with(user(parent)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("&lt;script&gt;alert(1)&lt;/script&gt;&quot;")))
                .andExpect(content().string(not(containsString("<script>alert(1)</script>"))));
    }

    @Test
    @DisplayName("영어 메인 기록은 PB·기간·접근 가능한 그래프 설명을 번역한다")
    void englishMainCopyIsLocalized() throws Exception {
        // given: 영어 로케일의 학부모와 메인 기록

        // when: 영어 기록 페이지를 조회
        // then: 제목·필터·PB·그래프 안내·표 제목을 영어로 제공함
        mvc.perform(get(PATH).locale(Locale.ENGLISH).with(user(parent)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("lang=\"en\"")))
                .andExpect(content().string(containsString("Freestyle 50m Personal Best (PB)")))
                .andExpect(content().string(containsString("Achieved on Sep 3, 2026")))
                .andExpect(content().string(containsString("<time datetime=\"2026-09-02\">Sep 2</time>")))
                .andExpect(content().string(containsString("IM (Individual medley)")))
                .andExpect(content().string(containsString(
                        "Exact values are available in the full record history below.")))
                .andExpect(content().string(containsString("Full record history")))
                .andExpect(content().string(not(containsString("View chart records by date"))))
                .andExpect(content().string(not(containsString("??parentRecord"))));
    }

    @Test
    @DisplayName("영어 인터벌 기록도 목표 인터벌과 회차별 측정값·미출발·미완주를 번역한다")
    void englishIntervalCopyUsesAgreedTerminology() throws Exception {
        // given: 영어 로케일의 학부모와 인터벌 기록

        // when: 영어 인터벌 페이지를 조회
        // then: 목표 인터벌·종목·반복 횟수와 회차별 상태를 영어로 표시함
        mvc.perform(get(PATH).queryParam("tab", "interval").locale(Locale.ENGLISH).with(user(parent)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Interval record history")))
                .andExpect(content().string(containsString("Target interval")))
                .andExpect(content().string(containsString("Repetitions")))
                .andExpect(content().string(containsString("Round 1")))
                .andExpect(content().string(containsString("Not started")))
                .andExpect(content().string(containsString("Unfinished")))
                .andExpect(content().string(containsString("00:45.2")))
                .andExpect(content().string(containsString("Freestyle kick")))
                .andExpect(content().string(containsString("1:20")))
                .andExpect(content().string(not(containsString("1:20.00"))))
                .andExpect(content().string(not(containsString("Target departure"))))
                .andExpect(content().string(not(containsString("View your child’s measured results for each round"))))
                .andExpect(content().string(not(containsString("??parentRecord"))));
    }

    private static IntervalRecordService.ChildTrainingDay day(IntervalRecordService.ChildResult... entries) {
        return new IntervalRecordService.ChildTrainingDay(entries[0].performedOn(), List.of(entries));
    }

    private static IntervalRecordService.ChildResult interval(LocalDate date, String stroke, int distance) {
        long start = 1_788_393_600_000L;
        return new IntervalRecordService.ChildResult(101, date, Instant.ofEpochMilli(start + 180_000),
                new IntervalRecordService.Config(distance, stroke, 80_000, 3),
                new IntervalRecordService.StudentResult(Long.toString(CHILD_ID), "가은", List.of(
                        new IntervalRecordService.RoundResult("complete", start, start + 45_250, 45_250L),
                        new IntervalRecordService.RoundResult("dnf", start + 80_000, null, null),
                        new IntervalRecordService.RoundResult("dns", null, null, null)), 45_250L));
    }

    private static Stream<Arguments> invalidParameters() {
        return Stream.of(Arguments.of("tab", ""), Arguments.of("tab", "MAIN"), Arguments.of("tab", "<script>"),
                Arguments.of("stroke", ""), Arguments.of("stroke", "freestyle"), Arguments.of("stroke", "FREESTYLE_KICK"),
                Arguments.of("distanceM", ""), Arguments.of("distanceM", "30"), Arguments.of("distanceM", "050"),
                Arguments.of("page", ""), Arguments.of("page", "-1"), Arguments.of("page", "1.0"),
                Arguments.of("page", "2147483648"), Arguments.of("page", "+1"), Arguments.of("page", " 1 "));
    }

    private static ParentChildDashboard dashboard(String childName) {
        return new ParentChildDashboard(childName, SwimLevel.BLUE, List.of(
                new MyChildSummary(CHILD_ID, childName, SwimLevel.BLUE),
                new MyChildSummary(43L, "나은", SwimLevel.RED)));
    }

    private static MainRecords main(List<MainEntry> graph, Integer personalBest) {
        List<MainEntry> newestFirst = graph.reversed();
        return new MainRecords(dashboard("가은"), TODAY, TODAY.minusMonths(3), SwimStroke.FREESTYLE, 50,
                personalBest, personalBest == null ? null : TODAY, graph, new PageImpl<>(newestFirst), List.of(), null);
    }
}
