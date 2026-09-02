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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@ExtendWith(OutputCaptureExtension.class)
@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest
@DisplayName("학부모 자녀별 대시보드 통합 테스트")
class ParentChildDashboardWebIntegrationTest {

    private static final String PARENT_HOME_PATH = "/parent";
    private static final String CHILDREN_PATH = "/parent/children";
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

    @BeforeEach
    void cleanDatabase() {
        accountInvitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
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
                .andExpect(content().string(containsString("RED")))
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
                        "href=\"/parent/children/" + activeChild.getId() + "\"",
                        "href=\"/parent/children/" + inactiveChild.getId() + "\"",
                        "aria-current=\"page\""
                )
                .doesNotContain(
                        foreignChild.getName(),
                        otherParent.getName(),
                        "ACTIVE",
                        "INACTIVE",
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
                .andExpect(content().string(containsString("BLUE")))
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
    @DisplayName("학부모 대시보드는 자녀별 일정 링크와 안전한 예정 메뉴를 제공한다")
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
        String navigation = extractAppNavigation(result.getResponse().getContentAsString());

        // then: 홈·일정에는 자녀별 링크를 제공하고 아직 예정인 기록·공지만 비활성 메뉴로 표시함
        assertThat(navigation)
                .contains(
                        "aria-label=\"주요 메뉴\"",
                        "href=\"/parent/children/" + child.getId() + "\"",
                        "href=\"/parent/children/" + child.getId() + "/schedule\"",
                        "aria-current=\"page\"",
                        "app-navigation-icon--home",
                        "app-navigation-icon--schedule",
                        "app-navigation-icon--record",
                        "app-navigation-icon--notice",
                        "data-i18n-ko=\"홈\" data-i18n-en=\"Home\"",
                        "data-i18n-ko=\"일정\" data-i18n-en=\"Schedule\"",
                        "data-i18n-ko=\"기록\" data-i18n-en=\"Records\"",
                        "data-i18n-ko=\"공지\" data-i18n-en=\"Notices\"",
                        "aria-disabled=\"true\""
                )
                .doesNotContain("/records", "/notices");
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
    @DisplayName("타인 자녀와 없는 자녀 요청은 동일한 안전한 404로 처리한다")
    void foreignAndMissingChildrenHaveIdenticalNotFoundResponses(CapturedOutput output)
            throws Exception {
        // given: 현재 학부모의 자녀, 다른 학부모의 자녀, 존재하지 않는 자녀 ID
        AppUser currentParent = saveActiveParent("secure.parent", "보호 학부모");
        AppUser otherParent = saveActiveParent("foreign.parent", "외부 학부모");
        childRepository.saveAndFlush(Child.create(currentParent, "현재 학생"));
        Child foreignChild = childRepository.saveAndFlush(
                Child.create(otherParent, "외부 비공개 학생")
        );
        long missingChildId = Long.MAX_VALUE;

        // when: 동일한 학부모 권한으로 타인 자녀와 존재하지 않는 자녀 홈을 각각 요청
        MvcResult foreignResult = performNotFoundRequest(currentParent, foreignChild.getId());
        MvcResult missingResult = performNotFoundRequest(currentParent, missingChildId);

        // then: 무작위 CSRF 마스크를 제외한 상태·본문·헤더가 같아 존재 여부를 구분할 수 없음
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

    private MvcResult performNotFoundRequest(AppUser currentParent, Long childId)
            throws Exception {
        return mockMvc.perform(get(CHILDREN_PATH + "/{childId}", childId)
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

    private void assertHeadersEqual(MvcResult first, MvcResult second) {
        assertThat(first.getResponse().getHeaderNames())
                .containsExactlyInAnyOrderElementsOf(second.getResponse().getHeaderNames());
        first.getResponse().getHeaderNames().forEach(headerName ->
                assertThat(first.getResponse().getHeaders(headerName))
                        .isEqualTo(second.getResponse().getHeaders(headerName))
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

    private AppUser saveActiveParent(String loginId, String name) {
        AppUser parent = AppUser.createInvitedParent(name, null, null);
        parent.completeInvitation(loginId, "{noop}parent-password");
        return appUserRepository.saveAndFlush(parent);
    }
}
