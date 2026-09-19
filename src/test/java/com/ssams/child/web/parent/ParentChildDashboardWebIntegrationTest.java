package com.ssams.child.web.parent;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.application.MyChildSummary;
import com.ssams.child.application.ParentChildDashboard;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.application.AttendanceState;
import com.ssams.schedule.application.ParentScheduleCalendarService;
import com.ssams.schedule.application.ParentScheduleCalendarService.CalendarEntry;
import com.ssams.schedule.application.ParentScheduleCalendarService.EntryKind;
import com.ssams.schedule.application.ParentScheduleCalendarService.LessonLabel;
import com.ssams.schedule.application.ParentScheduleCalendarService.NextSchedule;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import com.ssams.swim.repository.SwimRecordRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.servlet.i18n.SessionLocaleResolver;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@ExtendWith(OutputCaptureExtension.class)
@Import({TestcontainersConfiguration.class,
        ParentChildDashboardWebIntegrationTest.FixedClockConfiguration.class})
@AutoConfigureMockMvc
@SpringBootTest
@DisplayName("학부모 자녀별 대시보드 통합 테스트")
class ParentChildDashboardWebIntegrationTest {

    private static final String PARENT_HOME_PATH = "/parent";
    private static final String CHILDREN_PATH = "/parent/children";
    private static final LocalDate TODAY = LocalDate.of(2026, 9, 3);
    private static final LocalDate NEXT_DATE = LocalDate.of(2026, 9, 10);
    private static final Pattern CSRF_VALUE = Pattern.compile(
            "(?<=name=\"_csrf\" value=\")[^\"]+"
    );
    private static final Pattern APP_NAVIGATION = Pattern.compile(
            "<nav\\b[^>]*class=\"app-navigation\"[^>]*>.*?</nav>",
            Pattern.DOTALL
    );

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AccountInvitationRepository accountInvitationRepository;

    @Autowired
    SwimRecordRepository swimRecordRepository;

    @MockitoBean
    ParentScheduleCalendarService calendarService;

    @BeforeEach
    void cleanDatabase() {
        swimRecordRepository.deleteAllInBatch();
        accountInvitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
        when(calendarService.findNext(anyLong(), anyLong()))
                .thenReturn(new NextSchedule(TODAY, null));
    }

    @Test
    @DisplayName("익명 사용자는 자녀 대시보드 대신 로그인 화면으로 이동한다")
    void anonymousUserIsRedirectedToLogin() throws Exception {
        // given: 로그인하지 않은 익명 사용자

        // when: 특정 자녀의 학부모 대시보드를 요청
        // then: 자녀 정보를 반환하지 않고 로그인 화면으로 이동함
        mockMvc.perform(get(CHILDREN_PATH + "/1"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
    }

    @ParameterizedTest(name = "{0} 역할은 학부모 자녀 대시보드에 접근할 수 없다")
    @ValueSource(strings = {"ADMIN", "COACH"})
    @DisplayName("학부모가 아닌 인증 사용자는 자녀 대시보드에 접근할 수 없다")
    void nonParentUserCannotAccessChildDashboard(String role) throws Exception {
        // given: 학부모가 아닌 인증 사용자 역할

        // when: 해당 역할로 특정 자녀의 학부모 대시보드를 요청
        // then: 역할 경계를 넘어가지 못하고 403 접근 거부 화면이 반환됨
        mockMvc.perform(get(CHILDREN_PATH + "/1")
                        .with(user(role.toLowerCase()).roles(role)))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
    }

    @Test
    @DisplayName("학부모 진입 경로는 이름과 ID 순 첫 자녀의 홈으로 이동한다")
    void parentEntryPathsRedirectToFirstChildOrderedByNameAndId() throws Exception {
        // given: 이름이 다르고 같은 이름에서는 ID 생성 순서가 다른 본인 자녀들
        AppUser parent = saveActiveParent("redirect.parent", "이동 학부모");
        childRepository.saveAndFlush(Child.create(parent, "나"));
        Child first = childRepository.saveAndFlush(Child.create(parent, "가"));
        childRepository.saveAndFlush(Child.create(parent, "가"));
        String expectedDashboardPath = CHILDREN_PATH + "/" + first.getId();

        // when: 학부모 홈과 자녀 목록 진입 경로를 각각 요청
        MvcResult parentHome = mockMvc.perform(get(PARENT_HOME_PATH)
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(expectedDashboardPath))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();
        MvcResult childrenEntry = mockMvc.perform(get(CHILDREN_PATH)
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(expectedDashboardPath))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();

        // then: 두 진입 경로 모두 동일한 첫 자녀 URL로 이동하고 응답은 저장되지 않음
        assertThat(parentHome.getResponse().getRedirectedUrl())
                .isEqualTo(childrenEntry.getResponse().getRedirectedUrl());
    }

    @Test
    @DisplayName("학부모는 ACTIVE와 INACTIVE인 본인 자녀를 선택해 홈을 전환한다")
    void parentSwitchesBetweenOwnedActiveAndInactiveChildren() throws Exception {
        // given: ACTIVE·INACTIVE 본인 자녀와 다른 학부모의 자녀
        AppUser currentParent = saveActiveParent("current.parent", "현재 학부모");
        AppUser otherParent = saveActiveParent("other.parent", "다른 학부모");
        Child activeChild = childRepository.saveAndFlush(
                Child.create(currentParent, "가은", ChildStatus.ACTIVE, SwimLevel.BLUE)
        );
        Child inactiveChild = childRepository.saveAndFlush(
                Child.create(currentParent, "나은", ChildStatus.INACTIVE, SwimLevel.RED)
        );
        Child foreignChild = childRepository.saveAndFlush(
                Child.create(otherParent, "노출되면 안 되는 학생", ChildStatus.ACTIVE, SwimLevel.BLACK)
        );

        // when: 다른 parentId 쿼리를 붙여 INACTIVE인 본인 자녀 홈을 요청
        MvcResult inactiveDashboard = mockMvc.perform(get(
                        CHILDREN_PATH + "/{childId}", inactiveChild.getId())
                        .queryParam("parentId", otherParent.getId().toString())
                        .with(user(SsamsPrincipal.from(currentParent))))
                .andExpect(status().isOk())
                .andExpect(view().name("child/parent/dashboard"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("나은")))
                .andReturn();

        // then: 세션 학부모의 두 자녀만 선택기에 이름·ID 순으로 표시되고 선택 상태는 숨겨짐
        ParentChildDashboard dashboard = (ParentChildDashboard) inactiveDashboard
                .getModelAndView()
                .getModel()
                .get("dashboard");
        assertThat(dashboard.selectedChildName()).isEqualTo("나은");
        assertThat(dashboard.selectedChildSwimLevel()).isEqualTo(SwimLevel.RED);
        assertThat(dashboard.selectableChildren()).containsExactly(
                new MyChildSummary(activeChild.getId(), "가은", SwimLevel.BLUE),
                new MyChildSummary(inactiveChild.getId(), "나은", SwimLevel.RED)
        );
        assertThat(inactiveDashboard.getModelAndView().getModel().get("selectedChildId"))
                .isEqualTo(inactiveChild.getId());
        assertThat(inactiveDashboard.getResponse().getContentAsString())
                .contains(
                        "href=\"/parent/children/" + activeChild.getId()
                                + "?stroke=FREESTYLE&amp;distanceM=50\"",
                        "href=\"/parent/children/" + inactiveChild.getId()
                                + "?stroke=FREESTYLE&amp;distanceM=50\"",
                        "aria-label=\"자녀 선택\"",
                        "aria-current=\"page\""
                )
                .doesNotContain(
                        foreignChild.getName(),
                        otherParent.getName(),
                        "ACTIVE",
                        "INACTIVE",
                        "dashboard-overview",
                        "summary-label",
                        "현재 수영 단계",
                        "RED",
                        "class=\"selector-label\"",
                        "class=\"parent-navigation\""
                );
        assertThat(dashboard.toString())
                .contains(
                        "selectedChildName=[REDACTED]",
                        "selectableChildren=[REDACTED]"
                )
                .doesNotContain("가은", "나은", activeChild.getId().toString());
        assertThat(dashboard.selectableChildren().getFirst().toString())
                .contains("childId=[REDACTED]", "name=[REDACTED]")
                .doesNotContain("가은", activeChild.getId().toString());

        // when: 선택기에서 ACTIVE인 다른 본인 자녀 홈으로 전환
        MvcResult activeDashboard = mockMvc.perform(get(
                        CHILDREN_PATH + "/{childId}", activeChild.getId())
                        .with(user(SsamsPrincipal.from(currentParent))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("가은")))
                .andReturn();

        // then: URL의 childId를 기준으로 현재 자녀 상세가 변경됨
        ParentChildDashboard switchedDashboard = (ParentChildDashboard) activeDashboard
                .getModelAndView()
                .getModel()
                .get("dashboard");
        assertThat(switchedDashboard.selectedChildName()).isEqualTo("가은");
        assertThat(switchedDashboard.selectedChildSwimLevel()).isEqualTo(SwimLevel.BLUE);
        assertThat(activeDashboard.getModelAndView().getModel().get("selectedChildId"))
                .isEqualTo(activeChild.getId());
    }

    @Test
    @DisplayName("학부모 대시보드는 자녀별 홈·일정·기록·공지 링크를 제공한다")
    void parentDashboardRendersAccessibleIconNavigation() throws Exception {
        // given: 홈 대시보드를 조회할 수 있는 ACTIVE 학부모와 연결 자녀
        AppUser parent = saveActiveParent("navigation.parent", "내비게이션 학부모");
        Child child = childRepository.saveAndFlush(Child.create(parent, "메뉴 확인 학생"));

        // when: 학부모가 선택한 자녀의 홈 대시보드를 요청
        MvcResult result = mockMvc.perform(get(
                        CHILDREN_PATH + "/{childId}", child.getId())
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk())
                .andReturn();
        String html = result.getResponse().getContentAsString();
        String navigation = extractAppNavigation(html);

        // then: 단일 자녀 이름은 정적으로 표시하고 메뉴는 모두 같은 자녀 컨텍스트의 링크로 제공함
        assertThat(html)
                .contains(
                        "<h1>홈</h1>",
                        "class=\"child-selector child-selector-current\"",
                        ">메뉴 확인 학생</p>"
                )
                .doesNotContain(
                        "class=\"lead\"",
                        "class=\"selector-label\"",
                        "class=\"child-selector-list\"",
                        "선택한 자녀의 현재 정보를 확인합니다."
                );
        assertThat(navigation)
                .contains(
                        "aria-label=\"주요 메뉴\"",
                        "href=\"/parent/children/" + child.getId()
                                + "?stroke=FREESTYLE&amp;distanceM=50\"",
                        "href=\"/parent/children/" + child.getId() + "/schedule\"",
                        "href=\"/parent/children/" + child.getId() + "/records\"",
                        "href=\"/parent/children/" + child.getId() + "/notices\"",
                        "aria-current=\"page\"",
                        "app-navigation-icon--home",
                        "app-navigation-icon--schedule",
                        "app-navigation-icon--record",
                        "app-navigation-icon--notice",
                        "data-i18n-ko=\"홈\" data-i18n-en=\"Home\"",
                        "data-i18n-ko=\"일정\" data-i18n-en=\"Schedule\"",
                        "data-i18n-ko=\"기록\" data-i18n-en=\"Records\"",
                        "data-i18n-ko=\"공지\" data-i18n-en=\"Notices\""
                )
                .doesNotContain("aria-disabled=\"true\"", "href=\"/records/main\"", "href=\"/records/interval\"");
        assertThat(Pattern.compile("class=\"app-navigation-icon app-navigation-icon--")
                .matcher(navigation)
                .results())
                .hasSize(4);
        assertThat(Pattern.compile("<svg[^>]*aria-hidden=\"true\"[^>]*focusable=\"false\"")
                .matcher(navigation)
                .results())
                .hasSize(4);
        assertThat(Pattern.compile("class=\"app-navigation-label\"")
                .matcher(navigation)
                .results())
                .hasSize(4);
    }

    @Test
    @DisplayName("홈 기록 카드는 자유형 50m를 기본으로 두고 빈 그래프에서도 상세 링크를 제공한다")
    void recordCardUsesFreestyleFiftyDefaultAndKeepsExplicitEmptyState() throws Exception {
        // given: 최근 메인 기록이 없는 본인 자녀
        AppUser parent = saveActiveParent("empty.record.parent", "기록 없음 학부모");
        Child child = childRepository.saveAndFlush(Child.create(parent, "기록 없음 학생"));

        // when: 기록 필터 없이 자녀 홈을 조회
        MvcResult result = mockMvc.perform(get(CHILDREN_PATH + "/{childId}", child.getId())
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andReturn();

        // then: 요약 카드 없이 자유형 50m 빈 상태를 상세 링크의 접근 가능한 설명으로 제공함
        String body = result.getResponse().getContentAsString();
        String recordCard = extractRecordCard(body);
        assertThat(body).contains("href=\"/css/parent-record-chart.css\"")
                .doesNotContain("dashboard-overview", "summary-label", "dashboard-level");
        assertSelectedOption(recordCard, "FREESTYLE", "자유형");
        assertSelectedOption(recordCard, "50", "50 m");
        assertThat(recordCard).contains(
                        "최근 3개월에 측정한 기록이 없습니다.",
                        "href=\"/parent/children/" + child.getId()
                                + "/records?tab=main&amp;stroke=FREESTYLE&amp;distanceM=50&amp;page=0\"",
                        "기록 상세 보기"
                )
                .doesNotContain("parent-record-line", "parent-record-pb", "전체 기록 이력", "인터벌 기록");
        assertThat(body).contains("name=\"returnTo\" value=\"/parent/children/" + child.getId()
                + "?stroke=FREESTYLE&amp;distanceM=50\"");
        assertThat(extractRecordDetailLink(recordCard))
                .contains("aria-labelledby=\"dashboard-record-detail-label\"",
                        "aria-describedby=\"dashboard-record-empty-message\"",
                        "id=\"dashboard-record-empty-message\"",
                        "최근 3개월에 측정한 기록이 없습니다.", "기록 상세 보기")
                .doesNotContain("<form", "<select");
    }

    @Test
    @DisplayName("홈 개인혼영 필터는 선택 자녀 그래프와 홈 메뉴·자녀·상세 이동 조건에 유지된다")
    void recordFiltersRenderOnlySelectedChildRecentGraphAndPersistAcrossLinks() throws Exception {
        // given: 선택 자녀와 형제 자녀의 기간 안팎 개인혼영 기록 및 자유형 기록
        AppUser parent = saveActiveParent("filtered.record.parent", "기록 조회 학부모");
        Child selected = childRepository.saveAndFlush(Child.create(parent, "선택 학생"));
        Child sibling = childRepository.saveAndFlush(Child.create(parent, "형제 학생"));
        saveMain(parent, selected, TODAY.minusDays(2), SwimStroke.IM, 100, 64_250);
        saveMain(parent, selected, TODAY, SwimStroke.IM, 100, 63_120);
        saveMain(parent, selected, TODAY.minusMonths(3).minusDays(1),
                SwimStroke.IM, 100, 80_000);
        saveMain(parent, selected, TODAY.plusDays(1), SwimStroke.IM, 100, 81_000);
        saveMain(parent, selected, TODAY, SwimStroke.FREESTYLE, 100, 11_110);
        saveMain(parent, sibling, TODAY, SwimStroke.IM, 100, 22_220);

        // when: 개인혼영 100m 조건으로 선택 자녀의 홈을 조회
        MvcResult result = mockMvc.perform(get(CHILDREN_PATH + "/{childId}", selected.getId())
                        .queryParam("stroke", "IM")
                        .queryParam("distanceM", "100")
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk())
                .andReturn();

        // then: 본인 자녀·조건의 그래프와 링크 밖 대체 설명을 제공하고 모든 이동 링크도 조건을 보존함
        String body = result.getResponse().getContentAsString();
        String recordCard = extractRecordCard(body);
        assertSelectedOption(recordCard, "IM", "IM(개인혼영)");
        assertSelectedOption(recordCard, "100", "100 m");
        assertThat(recordCard).contains(
                        "role=\"img\" aria-labelledby=\"dashboard-record-graph-title dashboard-record-graph-description\"",
                        "2026-09-01", "2026-09-03", "1:04.25", "1:03.12",
                        "left:100.0000%;", "<polyline",
                        "그래프 날짜별 기록",
                        "href=\"/parent/children/" + selected.getId()
                                + "/records?tab=main&amp;stroke=IM&amp;distanceM=100&amp;page=0\""
                )
                .doesNotContain("2026-06-02", "2026-09-04", "0:11.11", "0:22.22",
                        "parent-record-pb", "parent-record-table", "parent-record-interval");
        assertThat(recordCard).containsOnlyOnce("class=\"parent-record-point\"")
                .doesNotContain("left:0.0000%;");
        String detailLink = extractRecordDetailLink(recordCard);
        assertThat(detailLink)
                .contains("aria-labelledby=\"dashboard-record-detail-label\"", "기록 상세 보기",
                        "parent-record-graph", "2026-09-01", "1:03.12")
                .doesNotContain("<form", "<select", "dashboard-record-graph-text", "그래프 날짜별 기록",
                        "aria-describedby", "dashboard-record-empty-message");
        assertThat(recordCard.substring(recordCard.indexOf("</a>") + "</a>".length()))
                .contains("class=\"visually-hidden\" id=\"dashboard-record-graph-text\"",
                        "최근 3개월 기록 변화", "가로축은 측정일, 세로축은 실제 기록 시간입니다.", "그래프 날짜별 기록",
                        "<time datetime=\"2026-09-01\">2026-09-01</time>", "<span>1:04.25</span>",
                        "<time datetime=\"2026-09-03\">2026-09-03</time>", "<span>1:03.12</span>");
        assertThat(body).contains(
                "href=\"/parent/children/" + sibling.getId()
                        + "?stroke=IM&amp;distanceM=100\"",
                "name=\"returnTo\" value=\"/parent/children/" + selected.getId()
                        + "?stroke=IM&amp;distanceM=100\""
        );
        assertThat(extractAppNavigation(body))
                .contains("href=\"/parent/children/" + selected.getId()
                        + "?stroke=IM&amp;distanceM=100\"")
                .doesNotContain("href=\"/parent/children/" + selected.getId() + "\"");
    }

    @ParameterizedTest(name = "{0} 언어의 공지 빈 상태")
    @ValueSource(strings = {"ko", "en"})
    @DisplayName("홈 최근 공지가 없으면 현지화된 빈 상태와 같은 자녀의 공지 목록 연결을 제공한다")
    void latestNoticeEmptyStateIsLocalizedAndLinksToSameChildNotices(String language)
            throws Exception {
        // given: 조회할 공지가 없는 본인 자녀와 한국어 또는 영어를 선택한 세션
        AppUser parent = saveActiveParent("empty.notice.parent", "공지 없음 학부모");
        Child child = childRepository.saveAndFlush(Child.create(parent, "공지 없음 학생"));
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionLocaleResolver.LOCALE_SESSION_ATTRIBUTE_NAME,
                Locale.forLanguageTag(language));

        // when: 현재 자녀의 홈을 선택한 언어로 조회
        MvcResult result = mockMvc.perform(get(CHILDREN_PATH + "/{childId}", child.getId())
                        .session(session)
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andReturn();

        // then: 공지 이미지 없이 빈 상태를 알리고 동일 자녀의 공지 목록으로 이동할 수 있음
        String card = extractLatestNoticeCard(result.getResponse().getContentAsString());
        assertThat(card)
                .contains("latest-notice-empty",
                        "href=\"/parent/children/" + child.getId() + "/notices\"",
                        language.equals("ko") ? "최근 공지" : "Latest notice",
                        language.equals("ko") ? "공지사항 없음" : "No notices",
                        language.equals("ko") ? "공지 목록 보기" : "View notices")
                .doesNotContain("<img", "/notice-images/");
    }

    @ParameterizedTest(name = "영법={0}, 거리={1}")
    @MethodSource("invalidRecordFilters")
    @DisplayName("홈 기록 그래프는 비정규 영법·거리 쿼리를 400으로 거부한다")
    void invalidRecordFiltersReturnSafeBadRequest(String stroke, String distanceM) throws Exception {
        // given: 본인 자녀와 허용 목록에 없는 영법 또는 거리 문자열
        AppUser parent = saveActiveParent("invalid.record.parent", "잘못된 기록 조회 학부모");
        Child child = childRepository.saveAndFlush(Child.create(parent, "필터 확인 학생"));

        // when: 비정규 기록 조건으로 자녀 홈을 요청
        MvcResult result = mockMvc.perform(get(CHILDREN_PATH + "/{childId}", child.getId())
                        .queryParam("stroke", stroke)
                        .queryParam("distanceM", distanceM)
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andReturn();

        // then: 홈 정보나 일정을 조회하지 않고 보안 헤더가 있는 오류만 반환함
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain(child.getName(), "dashboard-record-card", "다음 일정");
        verify(calendarService, never()).findNext(parent.getId(), child.getId());
    }

    @ParameterizedTest(name = "{0} 언어의 정규수업 카드")
    @ValueSource(strings = {"ko", "en"})
    @DisplayName("다음 정규수업은 자녀 선택 아래에 현지화된 날짜·시간·요일과 상세 연결을 표시한다")
    void nextRegularLessonRendersLocalizedDateAndLinksToSameChildDetail(String language)
            throws Exception {
        // given: 선택한 자녀의 다음 수업과 한글 또는 영어를 선택한 세션
        AppUser parent = saveActiveParent("next.lesson.parent", "다음 수업 학부모");
        Child child = childRepository.saveAndFlush(Child.create(parent, "수업 확인 학생"));
        when(calendarService.findNext(parent.getId(), child.getId()))
                .thenReturn(new NextSchedule(TODAY, new CalendarEntry(
                        EntryKind.REGULAR, null,
                        new LessonLabel(List.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY)),
                        NEXT_DATE, LocalTime.of(17, 30), AttendanceState.UNRECORDED
                )));
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionLocaleResolver.LOCALE_SESSION_ATTRIBUTE_NAME,
                Locale.forLanguageTag(language));

        // when: 현재 자녀의 홈을 선택한 언어로 조회
        MvcResult result = mockMvc.perform(get(CHILDREN_PATH + "/{childId}", child.getId())
                        .session(session)
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andReturn();

        // then: 날짜·시간과 요일을 표시하고 카드 전체 링크는 같은 자녀·날짜의 기존 모달을 가리킴
        String body = result.getResponse().getContentAsString();
        String card = extractNextScheduleCard(body);
        String recordCard = extractRecordCard(body);
        assertThat(body).contains("href=\"/css/parent-home.css\"");
        assertThat(body.indexOf("dashboard-next-schedule")).isLessThan(body.indexOf("dashboard-record-card"));
        assertThat(body).doesNotContain("dashboard-overview", "summary-label", "dashboard-level");
        assertThat(card).contains(
                "href=\"/parent/children/" + child.getId()
                        + "/schedule?date=2026-09-10#parent-schedule-agenda\"",
                "datetime=\"2026-09-10\"", "datetime=\"2026-09-10T17:30\"", "17:30"
        ).doesNotContain("미입력", "Unrecorded", "next-schedule-empty", "휴관", "Closed");
        if (language.equals("ko")) {
            assertThat(card).contains("다음 일정", "2026년 9월 10일 (목)", "수업",
                    "<span>월</span>", "<span>수</span>", "<span>금</span>", "일정 상세 보기");
            assertThat(recordCard).contains("기록", "aria-label=\"기록 그래프 조건\"", "기록 상세 보기");
        } else {
            assertThat(card).contains("Next schedule", "Thu, Sep 10, 2026", "Lesson",
                    "<span>Mon</span>", "<span>Wed</span>", "<span>Fri</span>", "View schedule details");
            assertThat(recordCard).contains("Records", "aria-label=\"Record chart filters\"", "View record details");
        }
        verify(calendarService).findNext(parent.getId(), child.getId());
    }

    @Test
    @DisplayName("다음 개별 일정은 제목을 이스케이프하고 출석 또는 정규수업 요일을 표시하지 않는다")
    void nextEventEscapesItsTitleWithoutLessonOnlyDetails() throws Exception {
        // given: HTML처럼 보이는 제목을 가진 다음 개별 일정
        AppUser parent = saveActiveParent("next.event.parent", "개별 일정 학부모");
        Child child = childRepository.saveAndFlush(Child.create(parent, "일정 확인 학생"));
        when(calendarService.findNext(parent.getId(), child.getId()))
                .thenReturn(new NextSchedule(TODAY, new CalendarEntry(
                        EntryKind.EVENT, "<img src=x onerror=alert(1)>", null,
                        NEXT_DATE, LocalTime.of(9, 0), null
                )));

        // when: 해당 자녀의 홈 카드를 조회
        MvcResult result = mockMvc.perform(get(CHILDREN_PATH + "/{childId}", child.getId())
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk())
                .andReturn();

        // then: 일정 제목은 안전한 텍스트이고 카드의 시간과 상세 날짜가 개별 일정과 일치함
        String card = extractNextScheduleCard(result.getResponse().getContentAsString());
        assertThat(card).contains(
                "&lt;img src=x onerror=alert(1)&gt;", "09:00",
                "href=\"/parent/children/" + child.getId()
                        + "/schedule?date=2026-09-10#parent-schedule-agenda\""
        ).doesNotContain("<img", "출석", "미입력", "<span>월</span>");
    }

    @Test
    @DisplayName("다음 일정이 없어도 카드를 유지하고 같은 자녀의 KST 오늘 달력으로 연결한다")
    void noUpcomingScheduleKeepsEmptyCardAndLinksToTodayWithoutOpeningModal() throws Exception {
        // given: 다음 일정이 없고 일정 서비스가 KST 오늘을 반환하는 본인 자녀
        AppUser parent = saveActiveParent("empty.schedule.parent", "일정 없음 학부모");
        Child child = childRepository.saveAndFlush(Child.create(parent, "빈 일정 학생"));

        // when: 해당 자녀의 홈을 조회
        MvcResult result = mockMvc.perform(get(CHILDREN_PATH + "/{childId}", child.getId())
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk())
                .andReturn();

        // then: 빈 상태 안내와 오늘 달력 버튼을 유지하되 날짜 상세 모달을 자동으로 열지 않음
        String card = extractNextScheduleCard(result.getResponse().getContentAsString());
        assertThat(card).contains("다음 일정", "예정된 일정이 없습니다.", "일정 보기",
                "href=\"/parent/children/" + child.getId() + "/schedule?date=2026-09-03\"")
                .doesNotContain("#parent-schedule-agenda", "class=\"next-schedule-when\"");
    }

    @Test
    @DisplayName("자녀 홈을 전환하면 선택한 자녀의 다음 일정만 다시 조회해 표시한다")
    void switchingChildrenRefreshesOnlySelectedChildNextSchedule() throws Exception {
        // given: 일정 제목이 서로 다른 본인 자녀 두 명
        AppUser parent = saveActiveParent("switch.schedule.parent", "일정 전환 학부모");
        Child firstChild = childRepository.saveAndFlush(Child.create(parent, "가 학생"));
        Child secondChild = childRepository.saveAndFlush(Child.create(parent, "나 학생"));
        when(calendarService.findNext(parent.getId(), firstChild.getId()))
                .thenReturn(new NextSchedule(TODAY, new CalendarEntry(
                        EntryKind.EVENT, "첫째 수영 대회", null, NEXT_DATE, LocalTime.NOON, null
                )));
        when(calendarService.findNext(parent.getId(), secondChild.getId()))
                .thenReturn(new NextSchedule(TODAY, new CalendarEntry(
                        EntryKind.EVENT, "둘째 수영 대회", null, NEXT_DATE, LocalTime.of(15, 0), null
                )));

        // when: 같은 로그인 세션에서 첫 자녀 홈을 본 후 두 번째 자녀 홈으로 전환
        MockHttpSession session = new MockHttpSession();
        mockMvc.perform(get(CHILDREN_PATH + "/{childId}", firstChild.getId())
                        .session(session).with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk());
        MvcResult result = mockMvc.perform(get(CHILDREN_PATH + "/{childId}", secondChild.getId())
                        .session(session).with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk())
                .andReturn();

        // then: 새 자녀의 일정과 링크만 표시되고 두 요청은 각각의 자녀 ID로 조회됨
        String card = extractNextScheduleCard(result.getResponse().getContentAsString());
        assertThat(card).contains("둘째 수영 대회", "15:00",
                "/parent/children/" + secondChild.getId() + "/schedule?date=2026-09-10")
                .doesNotContain("첫째 수영 대회", "/parent/children/" + firstChild.getId() + "/schedule");
        verify(calendarService).findNext(parent.getId(), firstChild.getId());
        verify(calendarService).findNext(parent.getId(), secondChild.getId());
    }

    @Test
    @DisplayName("타인 자녀와 없는 자녀 요청은 동일한 안전한 404로 처리한다")
    void foreignAndMissingChildrenHaveIdenticalNotFoundResponses(CapturedOutput output)
            throws Exception {
        // given: 현재 학부모의 한 세션과 본인·타인·존재하지 않는 자녀 ID
        MockHttpSession session = new MockHttpSession();
        AppUser currentParent = saveActiveParent("secure.parent", "보호 학부모");
        AppUser otherParent = saveActiveParent("foreign.parent", "외부 학부모");
        childRepository.saveAndFlush(Child.create(currentParent, "현재 학생"));
        Child foreignChild = childRepository.saveAndFlush(
                Child.create(otherParent, "외부 비공개 학생")
        );
        long missingChildId = Long.MAX_VALUE;

        // when: 동일한 학부모 세션으로 타인 자녀와 존재하지 않는 자녀 홈을 각각 요청
        MvcResult foreignResult = performNotFoundRequest(currentParent, foreignChild.getId(), session);
        MvcResult missingResult = performNotFoundRequest(currentParent, missingChildId, session);

        // then: CSRF 마스크와 쿠키 만료 시각 외 상태·본문·헤더가 같아 존재 여부를 구분할 수 없음
        assertThat(foreignResult.getResponse().getStatus())
                .isEqualTo(missingResult.getResponse().getStatus())
                .isEqualTo(404);
        String foreignBody = normalizeCsrfValues(
                foreignResult.getResponse().getContentAsString()
        );
        String missingBody = normalizeCsrfValues(
                missingResult.getResponse().getContentAsString()
        );
        assertThat(foreignBody)
                .isEqualTo(missingBody)
                .contains("페이지를 찾을 수 없습니다.", "href=\"/parent\"")
                .doesNotContain(
                        foreignChild.getName(),
                        otherParent.getName(),
                        otherParent.getLoginId(),
                        CHILDREN_PATH + "/" + foreignChild.getId(),
                        CHILDREN_PATH + "/" + missingChildId,
                        "childId",
                        "parentId",
                        "소유권"
                );
        assertThat(foreignResult.getResponse().getContentType())
                .isEqualTo(missingResult.getResponse().getContentType());
        assertHeadersEqual(foreignResult, missingResult);

        // then: 두 요청 모두 식별자·URI·실패 이유 없는 동일한 WARN 보안 이벤트만 기록함
        List<String> securityEventLines = output.getAll().lines()
                .filter(line -> line.contains("security_event=parent_child_not_found"))
                .toList();
        assertThat(securityEventLines).hasSize(2).allSatisfy(
                line -> assertThat(line).contains(" WARN ")
        );
        assertThat(String.join("\n", securityEventLines))
                .doesNotContain(
                        currentParent.getLoginId(),
                        otherParent.getLoginId(),
                        foreignChild.getName(),
                        CHILDREN_PATH,
                        "foreign",
                        "missing",
                        "childId=",
                        "parentId="
                );
        List<String> securityEvents = securityEventLines.stream()
                .map(line -> line.substring(line.indexOf("security_event=")).strip())
                .toList();
        assertThat(securityEvents).containsExactly(
                "security_event=parent_child_not_found",
                "security_event=parent_child_not_found"
        );
    }

    @ParameterizedTest(name = "{0} 전환 후 기존 세션으로 자녀 홈에 접근할 수 없다")
    @EnumSource(value = UserStatus.class, names = {"SUSPENDED", "WITHDRAWN"})
    @DisplayName("정지 또는 탈퇴한 학부모의 기존 세션은 자녀 홈에 접근할 수 없다")
    void unavailableParentCannotUseExistingSession(UserStatus status) throws Exception {
        // given: 로그인 principal 발급 후 접근 불가 상태로 바뀐 학부모와 자녀
        AppUser parent = saveActiveParent("stale." + status.name().toLowerCase(), "상태 전환 학부모");
        Child child = childRepository.saveAndFlush(Child.create(parent, "보호할 학생"));
        SsamsPrincipal existingPrincipal = SsamsPrincipal.from(parent);
        if (status == UserStatus.SUSPENDED) {
            parent.suspend();
        } else {
            parent.withdraw();
        }
        appUserRepository.saveAndFlush(parent);

        // when: 로그인 당시의 기존 principal로 특정 자녀 홈을 요청
        MvcResult result = mockMvc.perform(get(CHILDREN_PATH + "/{childId}", child.getId())
                        .with(user(existingPrincipal)))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"))
                .andReturn();

        // then: 현재 DB 계정 상태로 접근이 거부되고 자녀 개인정보는 노출되지 않음
        assertThat(result.getResponse().getContentAsString()).doesNotContain("보호할 학생");
    }

    @Test
    @DisplayName("자녀 이름은 대시보드와 선택기에서 HTML로 실행되지 않도록 이스케이프한다")
    void childNameIsHtmlEscaped() throws Exception {
        // given: HTML 태그 형태의 문자열이 이름에 포함된 본인 자녀
        AppUser parent = saveActiveParent("escaped.parent", "이스케이프 학부모");
        Child child = childRepository.saveAndFlush(
                Child.create(parent, "<script>alert('xss')</script>")
        );

        // when: 학부모가 해당 자녀 홈을 요청
        MvcResult result = mockMvc.perform(get(CHILDREN_PATH + "/{childId}", child.getId())
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk())
                .andReturn();

        // then: 이름은 텍스트로만 표시되고 실행 가능한 script 태그는 없음
        assertThat(result.getResponse().getContentAsString())
                .contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;")
                .doesNotContain("<script>alert('xss')</script>");
    }

    private static Stream<Arguments> invalidRecordFilters() {
        return Stream.of(
                Arguments.of("", "50"),
                Arguments.of("freestyle", "50"),
                Arguments.of("FREESTYLE_KICK", "50"),
                Arguments.of("FREESTYLE", ""),
                Arguments.of("FREESTYLE", "050"),
                Arguments.of("FREESTYLE", "75"),
                Arguments.of("FREESTYLE", "2147483648")
        );
    }

    private MvcResult performNotFoundRequest(AppUser currentParent, Long childId, MockHttpSession session)
            throws Exception {
        return mockMvc.perform(get(CHILDREN_PATH + "/{childId}", childId)
                .session(session)
                .with(user(SsamsPrincipal.from(currentParent))))
                .andExpect(status().isNotFound())
                .andExpect(view().name("child/parent/not-found"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("X-Robots-Tag", "noindex, nofollow, noarchive"))
                .andReturn();
    }

    private String normalizeCsrfValues(String body) {
        return CSRF_VALUE.matcher(body).replaceAll("[CSRF]");
    }

    private String extractAppNavigation(String html) {
        var matcher = APP_NAVIGATION.matcher(html);
        assertThat(matcher.find()).isTrue();
        return matcher.group();
    }

    private String extractNextScheduleCard(String html) {
        var matcher = Pattern.compile(
                "<section class=\"dashboard-next-schedule\"[^>]*>.*?</section>", Pattern.DOTALL
        ).matcher(html);
        assertThat(matcher.find()).isTrue();
        return matcher.group();
    }

    private String extractRecordCard(String html) {
        var matcher = Pattern.compile(
                "<section class=\"dashboard-record-card(?: [^\"]+)?\"[^>]*>.*?</section>", Pattern.DOTALL
        ).matcher(html);
        assertThat(matcher.find()).isTrue();
        return matcher.group();
    }

    private String extractLatestNoticeCard(String html) {
        var matcher = Pattern.compile(
                "<section class=\"dashboard-latest-notice\"[^>]*>.*?</section>", Pattern.DOTALL
        ).matcher(html);
        assertThat(matcher.find()).isTrue();
        return matcher.group();
    }

    private String extractRecordDetailLink(String html) {
        var matcher = Pattern.compile(
                "<a class=\"dashboard-record-detail\"[^>]*>.*?</a>", Pattern.DOTALL
        ).matcher(html);
        assertThat(matcher.find()).isTrue();
        return matcher.group();
    }

    private void assertSelectedOption(String html, String value, String label) {
        Pattern selectedOption = Pattern.compile(
                "<option\\b(?=[^>]*\\bvalue=\"" + Pattern.quote(value)
                        + "\")(?=[^>]*\\bselected(?:=\"selected\")?)[^>]*>\\s*"
                        + Pattern.quote(label) + "\\s*</option>",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL
        );
        assertThat(selectedOption.matcher(html).find())
                .as("selected option %s", value)
                .isTrue();
    }

    private void assertHeadersEqual(MvcResult first, MvcResult second) {
        assertThat(first.getResponse().getHeaderNames())
                .containsExactlyInAnyOrderElementsOf(second.getResponse().getHeaderNames());
        first.getResponse().getHeaderNames().forEach(headerName ->
                assertThat(headersWithoutCookieExpiry(first, headerName))
                        .isEqualTo(headersWithoutCookieExpiry(second, headerName))
        );
        assertThat(first.getResponse().getHeader(HttpHeaders.CACHE_CONTROL))
                .isEqualTo(second.getResponse().getHeader(HttpHeaders.CACHE_CONTROL));
        assertThat(first.getResponse().getHeader(HttpHeaders.PRAGMA))
                .isEqualTo(second.getResponse().getHeader(HttpHeaders.PRAGMA));
        assertThat(first.getResponse().getHeader(HttpHeaders.EXPIRES))
                .isEqualTo(second.getResponse().getHeader(HttpHeaders.EXPIRES));
        assertThat(first.getResponse().getHeader("Referrer-Policy"))
                .isEqualTo(second.getResponse().getHeader("Referrer-Policy"));
        assertThat(first.getResponse().getHeader("X-Robots-Tag"))
                .isEqualTo(second.getResponse().getHeader("X-Robots-Tag"));
    }

    private List<String> headersWithoutCookieExpiry(MvcResult result, String name) {
        return result.getResponse().getHeaders(name).stream()
                .map(value -> HttpHeaders.SET_COOKIE.equalsIgnoreCase(name)
                        ? value.replaceAll("(?i)(;\\s*Expires=)[^;]*", "$1[EXPIRY]") : value)
                .toList();
    }

    private AppUser saveActiveParent(String loginId, String name) {
        AppUser parent = AppUser.createInvitedParent(name, null, null);
        parent.completeInvitation(loginId, "{noop}parent-password");
        return appUserRepository.saveAndFlush(parent);
    }

    private SwimRecord saveMain(AppUser creator, Child child, LocalDate measuredOn,
                                SwimStroke stroke, int distanceM, int elapsedMs) {
        return swimRecordRepository.saveAndFlush(SwimRecord.create(
                child.getId(), measuredOn, stroke, distanceM, elapsedMs, creator.getId()
        ));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock parentDashboardRecordClock() {
            return Clock.fixed(Instant.parse("2026-09-03T01:00:00Z"), ZoneOffset.UTC);
        }
    }
}
