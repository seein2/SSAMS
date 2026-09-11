package com.ssams.auth.web;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserRole;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.content.domain.Notice;
import com.ssams.content.repository.NoticeRepository;
import com.ssams.global.i18n.LanguageSession;
import com.ssams.global.i18n.SupportedLanguage;
import com.ssams.notification.application.PushSubscriptionService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest
@Transactional
@DisplayName("공지 알림의 로그인 후 복귀 통합 테스트")
class NoticeLoginReturnIntegrationTest {

    private static final String PASSWORD = "Notice-return-password-123!";

    @Autowired MockMvc mockMvc;
    @Autowired AppUserRepository users;
    @Autowired ChildRepository children;
    @Autowired NoticeRepository notices;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired LanguageSession languageSession;
    @MockitoSpyBean PushSubscriptionService pushSubscriptions;

    @Test
    @DisplayName("학부모 로그인은 세션 ID와 저장 언어를 복원하면서 요청한 공지를 연다")
    void parentReturnsToRequestedNoticeAfterSessionIdAndLanguageRestoration() throws Exception {
        // given: 영어를 사용하는 학부모의 자녀와 열람 가능한 공지
        AppUser parent = parent("notice-return-parent");
        parent.changePreferredLanguage("en");
        Child child = children.saveAndFlush(Child.create(parent, "복귀 테스트 학생"));
        Notice notice = notices.saveAndFlush(Notice.publish("복귀할 공지", "내용", Notice.Audience.ALL, List.of()));
        String path = path(child, notice);
        MockHttpSession session = rememberNotice(path);
        String sessionIdBeforeLogin = session.getId();

        // when: 공지로 진입하면서 생성된 세션으로 학부모 로그인
        MvcResult result = login(parent, session, path);

        // then: 세션 ID를 교체하고 영어와 공지 경로를 유지하여 상세 화면을 표시함
        assertThat(result.getRequest().getSession().getId()).isNotEqualTo(sessionIdBeforeLogin);
        assertThat(languageSession.current(result.getRequest())).isEqualTo(SupportedLanguage.ENGLISH);
        mockMvc.perform(get(path).session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("복귀할 공지")));
    }

    @Test
    @DisplayName("공지 복귀 경로는 로그인 성공 후 한 번만 사용한다")
    void successfulLoginConsumesNoticeReturnPath() throws Exception {
        // given: 공지 진입 후 로그인하여 복귀 경로를 사용한 학부모 세션
        AppUser parent = parent("notice-return-once");
        MockHttpSession session = rememberNotice("/parent/children/1/notices/2");
        login(parent, session, "/parent/children/1/notices/2");

        // when: 같은 세션에서 다시 로그인
        MvcResult result = login(parent, session, "/parent");

        // then: 이전 공지 대신 학부모 기본 화면으로 이동함
        assertThat(result.getResponse().getRedirectedUrl()).isEqualTo("/parent");
    }

    @ParameterizedTest
    @EnumSource(value = UserRole.class, names = {"ADMIN", "COACH"})
    @DisplayName("관리자와 강사는 저장된 학부모 공지 대신 각 역할의 홈으로 이동한다")
    void otherRolesUseTheirHomeAndDiscardNoticeReturnPath(UserRole role) throws Exception {
        // given: 공지 진입 경로를 보관한 관리자 또는 강사 로그인 세션
        String hash = passwordEncoder.encode(PASSWORD);
        AppUser account = users.saveAndFlush(role == UserRole.ADMIN
                ? AppUser.createAdmin("notice-return-admin", hash, "관리자")
                : AppUser.createCoach("notice-return-coach", hash, "강사"));
        AppUser parent = parent("notice-return-after-role");
        MockHttpSession session = rememberNotice("/parent/children/1/notices/2");

        // when: 학부모 이외의 역할로 로그인
        login(account, session, role == UserRole.ADMIN ? "/admin" : "/coach");

        // then: 공지 복귀 경로가 제거되어 이후 다른 계정 로그인에 남지 않음
        login(parent, session, "/parent");
    }

    @Test
    @DisplayName("비밀번호를 잘못 입력해도 다음 로그인 성공 시 요청한 공지로 복귀한다")
    void failedLoginKeepsTheNoticePathForTheNextAttempt() throws Exception {
        // given: 공지 경로를 보관한 학부모의 로그인 세션
        AppUser parent = parent("notice-return-after-failure");
        String path = "/parent/children/1/notices/2";
        MockHttpSession session = rememberNotice(path);

        // when: 비밀번호를 잘못 입력한 뒤 같은 세션에서 올바른 비밀번호로 로그인
        mockMvc.perform(post("/login").session(session).with(csrf())
                        .param("loginId", parent.getLoginId()).param("password", "wrong-password"))
                .andExpect(status().is3xxRedirection());

        // then: 실패한 시도에서 복귀 경로를 지우지 않아 해당 공지로 이동함
        login(parent, session, path);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/parent", "/parent/children/1/notices", "/parent/children/0/notices/1",
            "/parent/children/1/notices/-1", "/parent/children/1/notices/9223372036854775808",
            "/parent/children/1/notices/2?next=https://example.com",
            "/parent/children/1/notices/2/extra"
    })
    @DisplayName("공지 상세 외 경로나 쿼리가 있는 요청은 로그인 후 복귀 대상으로 저장하지 않는다")
    void nonNoticeOrQueryPathsAreNotRemembered(String path) throws Exception {
        // given: 임의의 보호 경로로 진입한 미로그인 학부모
        AppUser parent = parent("notice-return-invalid");
        MockHttpSession session = new MockHttpSession();
        mockMvc.perform(get(path).session(session)).andExpect(status().is3xxRedirection());

        // when: 학부모로 로그인
        MvcResult result = login(parent, session, "/parent");

        // then: 요청 경로나 외부 쿼리 대신 학부모 홈으로 이동함
        assertThat(result.getResponse().getRedirectedUrl()).isEqualTo("/parent");
    }

    @Test
    @DisplayName("공지 경로의 POST 요청은 로그인 후 다시 실행하거나 복귀하지 않는다")
    void postNoticeRequestIsNotRemembered() throws Exception {
        // given: CSRF 토큰이 있는 미로그인 공지 POST 요청
        AppUser parent = parent("notice-return-post");
        MockHttpSession session = new MockHttpSession();
        mockMvc.perform(post("/parent/children/1/notices/2").session(session).with(csrf()))
                .andExpect(status().is3xxRedirection());

        // when: 학부모로 로그인
        MvcResult result = login(parent, session, "/parent");

        // then: 공지 POST 경로가 아닌 학부모 홈으로 이동함
        assertThat(result.getResponse().getRedirectedUrl()).isEqualTo("/parent");
    }

    @Test
    @DisplayName("공지 알림 경로로 로그인해도 다른 학부모의 자녀 공지는 열람할 수 없다")
    void returningToNoticeStillChecksChildOwnership() throws Exception {
        // given: 다른 학부모의 자녀와 그 자녀만 대상으로 지정한 공지
        AppUser owner = parent("notice-return-owner");
        AppUser other = parent("notice-return-other");
        Child child = children.saveAndFlush(Child.create(owner, "다른 학부모 학생"));
        Notice notice = notices.saveAndFlush(Notice.publish(
                "보호된 공지", "내용", Notice.Audience.SELECTED_CHILDREN, List.of(child.getId())));
        String path = path(child, notice);
        MockHttpSession session = rememberNotice(path);

        // when: 해당 자녀와 연결되지 않은 학부모로 로그인 후 공지에 접근
        login(other, session, path);

        // then: 기존 자녀 소유권 검증이 유지되어 공지를 찾을 수 없음으로 응답함
        mockMvc.perform(get(path).session(session)).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("기기 알림 해제 중 DB 오류가 발생해도 로그아웃하고 해제용 기기 쿠키는 보존한다")
    void logoutStillInvalidatesSessionWhenPushCleanupFails() throws Exception {
        // given: 로그인한 학부모의 기기 쿠키와 알림 연결 삭제 시 발생하는 DB 오류
        AppUser parent = parent("notice-logout-cleanup-failure");
        MockHttpSession session = new MockHttpSession();
        login(parent, session, "/parent");
        String deviceToken = "a".repeat(43);
        doThrow(new DataAccessResourceFailureException("test push cleanup unavailable"))
                .when(pushSubscriptions).disconnectDevice(deviceToken);

        // when: 유효한 CSRF 토큰과 기기 쿠키로 로그아웃 요청
        MvcResult result = mockMvc.perform(post("/logout").session(session).with(csrf())
                        .cookie(new Cookie("SSAMS_PUSH_DEVICE", deviceToken)))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?logout"))
                .andExpect(unauthenticated())
                .andReturn();

        // then: 세션은 무효화되고 기기 정리에 실패한 쿠키를 삭제하는 응답은 보내지 않음
        verify(pushSubscriptions).disconnectDevice(deviceToken);
        assertThat(session.isInvalid()).isTrue();
        assertThat(result.getResponse().getCookie("SSAMS_PUSH_DEVICE")).isNull();
        assertThat(result.getResponse().getCookie("JSESSIONID")).isNotNull()
                .extracting(Cookie::getMaxAge).isEqualTo(0);
    }

    private AppUser parent(String loginId) {
        AppUser parent = AppUser.createInvitedParent("복귀 학부모", null, null);
        parent.completeInvitation(loginId, passwordEncoder.encode(PASSWORD));
        return users.saveAndFlush(parent);
    }

    private MockHttpSession rememberNotice(String path) throws Exception {
        MvcResult result = mockMvc.perform(get(path))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"))
                .andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private MvcResult login(AppUser account, MockHttpSession session, String target) throws Exception {
        return mockMvc.perform(post("/login").session(session).with(csrf())
                        .param("loginId", account.getLoginId()).param("password", PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(target))
                .andReturn();
    }

    private static String path(Child child, Notice notice) {
        return "/parent/children/" + child.getId() + "/notices/" + notice.getId();
    }
}
