package com.ssams.account.web;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserRole;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.i18n.SessionLocaleResolver;

import java.util.Locale;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest
@Transactional
@DisplayName("내 정보 화면 통합 테스트")
class SettingsWebIntegrationTest {

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AppUserRepository repository;

    @Autowired
    ChildRepository children;

    @ParameterizedTest
    @EnumSource(UserRole.class)
    @DisplayName("각 역할은 본인 정보와 CSRF 로그아웃을 보며 학부모만 기기 알림 스위치를 본다")
    void eachRoleSeesOwnAccountAndParentsAloneSeeDeviceNotifications(UserRole role) throws Exception {
        // given: 활성 계정과 요청으로 가장하려는 다른 계정 번호
        AppUser account = saveAccount(role);

        // when: 다른 계정 번호를 포함해도 현재 인증된 사용자의 설정을 조회
        var result = mockMvc.perform(get("/settings").param("userId", "999999")
                        .with(user(SsamsPrincipal.from(account))))
                .andExpect(status().isOk())
                .andExpect(view().name("account/settings"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();

        // then: 본인 정보와 설정 아이콘·로그아웃 CSRF를 제공하며 알림은 학부모에게만 표시
        String html = result.getResponse().getContentAsString();
        if (role == UserRole.PARENT) {
            assertThat(html).contains(">학부모</p>").doesNotContain(account.getName());
        } else {
            assertThat(html).contains(account.getName(), ">이름</dt>");
        }
        assertThat(html).doesNotContain("<h2 id=\"settings-account-heading\"", "내 설정");
        assertThat(html).contains(account.getLoginId(), "href=\"/settings\"", "aria-label=\"내 정보\"");
        assertThat(html).doesNotContain(account.getPasswordHash(), "#{");
        assertThat(html).contains("src=\"/js/theme.js\"", "href=\"/css/theme.css\"",
                "라이트모드", "다크모드", "data-theme-choice", "data-theme-status");
        assertThat(html.contains("id=\"notice-push-toggle\"")).isEqualTo(role == UserRole.PARENT);
        String logoutForm = html.substring(html.indexOf("<form action=\"/logout\""));
        logoutForm = logoutForm.substring(0, logoutForm.indexOf("</form>"));
        assertThat(logoutForm).contains("method=\"post\"", "name=\"_csrf\"", "type=\"hidden\"");
        assertThat(html.substring(html.indexOf("<header"), html.indexOf("</header>")))
                .doesNotContain("action=\"/logout\"");
    }

    @Test
    @DisplayName("익명 사용자는 설정 화면 대신 로그인 화면으로 이동한다")
    void anonymousAccountIsRedirectedToLogin() throws Exception {
        // given: 인증 정보가 없는 방문자

        // when: 개인정보를 표시하는 설정 화면을 조회
        var result = mockMvc.perform(get("/settings")).andReturn();

        // then: 설정을 노출하지 않고 로그인으로 이동
        status().is3xxRedirection().match(result);
        redirectedUrl("/login").match(result);
    }

    @Test
    @DisplayName("영어로 설정한 학부모에게 영어 알림 안내와 로그아웃 문구를 표시한다")
    void englishSettingsUseEnglishNotificationMessages() throws Exception {
        // given: 현재 세션에서 영어를 선택한 활성 학부모
        AppUser account = saveAccount(UserRole.PARENT);

        // when: 영어 언어 세션으로 설정을 조회
        var result = mockMvc.perform(get("/settings").with(user(SsamsPrincipal.from(account)))
                        .sessionAttr(SessionLocaleResolver.LOCALE_SESSION_ATTRIBUTE_NAME, Locale.ENGLISH))
                .andExpect(status().isOk()).andReturn();

        // then: 설정 제목·화면 모드·권한 안내·로그아웃을 영어로 렌더링
        assertThat(result.getResponse().getContentAsString()).contains(
                "<html lang=\"en\"", "My account", "Receive new notice alerts on this device",
                "Allow notifications", "Log out", "Appearance", "Light mode", "Dark mode",
                "Parent").doesNotContain("#{");
    }

    @ParameterizedTest
    @CsvSource({
            "ko, 1, 홍길동 학부모",
            "ko, 2, '홍길동, 홍동길 학부모'",
            "en, 1, Parent of 홍길동",
            "en, 2, 'Parent of 홍길동, 홍동길'"
    })
    @DisplayName("학부모에게 본인 자녀 이름만 이름순으로 나열하고 언어에 맞는 호칭을 표시한다")
    void parentSeesOwnChildNamesInNameOrder(String language, int childCount, String expected) throws Exception {
        // given: 이름 역순으로 등록한 본인 자녀와 다른 학부모의 자녀
        AppUser parent = saveAccount(UserRole.PARENT);
        if (childCount == 2) {
            children.saveAndFlush(Child.create(parent, "홍동길"));
        }
        Child ownChild = children.saveAndFlush(Child.create(parent, "홍길동"));
        AppUser otherParent = repository.saveAndFlush(AppUser.createInvitedParent("다른 학부모", null, null));
        Child foreignChild = children.saveAndFlush(Child.create(otherParent, "비공개 자녀"));

        // when: 다른 학부모의 자녀 번호를 전달해 해당 언어로 내 정보 화면을 조회
        var result = mockMvc.perform(get("/settings").param("childId", foreignChild.getId().toString())
                        .with(user(SsamsPrincipal.from(parent)))
                        .sessionAttr(SessionLocaleResolver.LOCALE_SESSION_ATTRIBUTE_NAME, Locale.forLanguageTag(language)))
                .andExpect(status().isOk()).andReturn();

        // then: 본인 자녀 이름과 호칭·아이디만 표시하고 본인 자녀의 메뉴로 대체
        String html = result.getResponse().getContentAsString();
        assertThat(html).contains(">" + expected + "</p>", parent.getLoginId())
                .doesNotContain(parent.getName(), "비공개 자녀", ">이름</dt>", ">Name</dt>", "#{");
        assertParentNavigation(html, "/parent/children/" + ownChild.getId());
    }

    @ParameterizedTest
    @CsvSource({
            "'', child/parent/dashboard",
            "/schedule, schedule/parent/calendar",
            "/records, swim/parent/records",
            "/notices, content/list"
    })
    @DisplayName("학부모 설정의 각 메뉴는 선택한 자녀의 해당 화면으로 이동한다")
    void settingsNavigationOpensTheSelectedChildPage(String suffix, String expectedView) throws Exception {
        // given: 이름순 첫 자녀가 아닌 두 번째 자녀를 선택한 학부모
        AppUser parent = saveAccount(UserRole.PARENT);
        children.saveAndFlush(Child.create(parent, "가 첫 자녀"));
        Child selected = children.saveAndFlush(Child.create(parent, "나 선택 자녀"));
        String homePath = "/parent/children/" + selected.getId();

        // when: 선택한 자녀 번호로 내 정보 화면을 조회
        var result = mockMvc.perform(get("/settings").param("childId", selected.getId().toString())
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk()).andReturn();

        // then: 각 메뉴와 언어 변경 복귀 경로가 선택 자녀를 유지하며 메뉴의 실제 화면이 열림
        String html = result.getResponse().getContentAsString();
        assertParentNavigation(html, homePath);
        assertThat(html.substring(0, html.indexOf("</header>")))
                .contains("class=\"header-settings\"").doesNotContain("language-switcher");
        assertThat(html.substring(html.indexOf("id=\"settings-language-heading\"")))
                .contains("class=\"choice-grid settings-language-options\"", ">한국어</button>", ">English</button>",
                        "name=\"returnTo\" value=\"/settings?childId=" + selected.getId() + "\"");
        mockMvc.perform(get(homePath + suffix).with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk())
                .andExpect(view().name(expectedView));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/schedule", "/records", "/notices"})
    @DisplayName("학부모 각 화면의 설정 링크는 현재 선택한 자녀 번호를 전달한다")
    void parentPagesPassTheirSelectedChildToSettings(String suffix) throws Exception {
        // given: 여러 자녀 중 이름순 첫 자녀가 아닌 자녀를 조회하는 학부모
        AppUser parent = saveAccount(UserRole.PARENT);
        children.saveAndFlush(Child.create(parent, "가 첫 자녀"));
        Child selected = children.saveAndFlush(Child.create(parent, "나 선택 자녀"));

        // when: 선택 자녀의 홈·일정·기록·공지 중 한 화면을 조회
        var result = mockMvc.perform(get("/parent/children/" + selected.getId() + suffix)
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk()).andReturn();

        // then: 공통 헤더의 설정 링크가 같은 자녀 번호를 유지함
        var link = Pattern.compile("<a\\b[^>]*class=\"header-settings\"[^>]*>")
                .matcher(result.getResponse().getContentAsString());
        assertThat(link.find()).isTrue();
        assertThat(link.group()).contains("href=\"/settings?childId=" + selected.getId() + "\"");
    }

    @Test
    @DisplayName("학부모가 설정에 직접 들어오면 이름순 첫 본인 자녀의 메뉴를 제공한다")
    void directSettingsVisitUsesTheFirstOwnChild() throws Exception {
        // given: 생성 순서와 이름 순서가 다른 본인 자녀들
        AppUser parent = saveAccount(UserRole.PARENT);
        children.saveAndFlush(Child.create(parent, "나 둘째"));
        Child first = children.saveAndFlush(Child.create(parent, "가 첫째"));

        // when: 자녀 번호 없이 설정에 직접 접근
        var result = mockMvc.perform(get("/settings").with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk()).andReturn();

        // then: 이름순 첫 자녀를 기준으로 각 메뉴 경로를 제공함
        assertParentNavigation(result.getResponse().getContentAsString(), "/parent/children/" + first.getId());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("다른 학부모의 자녀나 존재하지 않는 번호로 설정에 접근하면 본인 자녀로 대체한다")
    void inaccessibleChildInSettingsFallsBackToAnOwnChild(boolean foreignChild) throws Exception {
        // given: 본인 자녀와 접근할 수 없는 다른 학부모의 자녀 또는 존재하지 않는 번호
        AppUser parent = saveAccount(UserRole.PARENT);
        Child ownChild = children.saveAndFlush(Child.create(parent, "내 자녀"));
        AppUser otherParent = repository.saveAndFlush(AppUser.createInvitedParent("다른 학부모", null, null));
        Child otherChild = children.saveAndFlush(Child.create(otherParent, "다른 자녀"));
        Long requestedId = foreignChild ? otherChild.getId() : Long.MAX_VALUE;

        // when: 접근할 수 없는 자녀 번호를 설정 요청에 전달
        var result = mockMvc.perform(get("/settings").param("childId", requestedId.toString())
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk()).andReturn();

        // then: 본인 자녀로만 메뉴를 구성하고 접근할 수 없는 자녀 경로는 노출하지 않음
        String html = result.getResponse().getContentAsString();
        assertParentNavigation(html, "/parent/children/" + ownChild.getId());
        assertThat(html).doesNotContain("/parent/children/" + requestedId, "/settings?childId=" + requestedId);
    }

    private static void assertParentNavigation(String html, String homePath) {
        var navigation = Pattern.compile("<nav\\b[^>]*class=\"app-navigation\"[^>]*>.*?</nav>", Pattern.DOTALL)
                .matcher(html);
        assertThat(navigation.find()).isTrue();
        assertThat(navigation.group()).contains(
                "href=\"" + homePath + "\"", "href=\"" + homePath + "/schedule\"",
                "href=\"" + homePath + "/records\"", "href=\"" + homePath + "/notices\"")
                .doesNotContain("href=\"/parent\"");
    }

    private AppUser saveAccount(UserRole role) {
        AppUser account = switch (role) {
            case ADMIN -> AppUser.createAdmin("settings.admin", "settings-secret-hash", "설정 관리자");
            case COACH -> AppUser.createCoach("settings.coach", "settings-secret-hash", "설정 강사");
            case PARENT -> {
                AppUser parent = AppUser.createInvitedParent("설정 학부모", null, null);
                parent.completeInvitation("settings.parent", "settings-secret-hash");
                yield parent;
            }
        };
        return repository.saveAndFlush(account);
    }
}
