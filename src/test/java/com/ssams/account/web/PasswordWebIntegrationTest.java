package com.ssams.account.web;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.application.AccountPasswordService.ResetPassword;
import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.i18n.SessionLocaleResolver;
import org.springframework.validation.BindingResult;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest
@Transactional
@DisplayName("비밀번호 변경 및 관리자 초기화")
class PasswordWebIntegrationTest {
    private static final String OLD_PASSWORD = "Original-password-123";
    private static final String NEW_PASSWORD = "Changed-password-456";

    @Autowired MockMvc mvc;
    @Autowired AppUserRepository users;
    @Autowired ChildRepository children;
    @Autowired PasswordEncoder encoder;

    @ParameterizedTest
    @EnumSource(UserRole.class)
    @DisplayName("모든 역할에 내 정보의 비밀번호 변경 버튼과 본인 변경 페이지를 제공한다")
    void allRolesHavePasswordPage(UserRole role) throws Exception {
        // given: 역할별 활성 계정
        AppUser account = account(role);

        // when: 본인 내 정보와 비밀번호 변경 페이지 조회
        var settings = mvc.perform(get("/settings").with(user(SsamsPrincipal.from(account))))
                .andExpect(status().isOk()).andReturn();
        var page = mvc.perform(get("/settings/password").with(user(SsamsPrincipal.from(account))))
                .andExpect(status().isOk()).andExpect(view().name("account/password"))
                .andExpect(header().string("Cache-Control", containsString("no-store"))).andReturn();

        // then: 변경 버튼과 CSRF 입력 및 비밀번호 관리자 자동완성을 제공하고 해시는 노출하지 않는다
        assertThat(settings.getResponse().getContentAsString()).contains("/settings/password", "비밀번호 변경");
        assertThat(page.getResponse().getContentAsString()).contains("name=\"_csrf\"", "name=\"currentPassword\"",
                "autocomplete=\"current-password\"", "autocomplete=\"new-password\"",
                "src=\"/js/password-confirmation.js\"", "id=\"passwordMatchStatus\"", "10자 이상 입력해 주세요.")
                .doesNotContain(account.getPasswordHash(), "#{", "data-password-visibility");
    }

    @ParameterizedTest
    @EnumSource(UserRole.class)
    @DisplayName("본인 비밀번호 변경은 현재 세션만 종료하고 이전 비밀번호 로그인을 거부한다")
    void changePasswordEndsOnlyCurrentSession(UserRole role) throws Exception {
        // given: 같은 계정으로 로그인한 두 기기와 변경 대상이 아닌 다른 계정
        AppUser account = account(role);
        AppUser other = users.saveAndFlush(AppUser.createCoach("other-user", encoder.encode(OLD_PASSWORD), "다른 사용자"));
        String otherHash = other.getPasswordHash();
        MockHttpSession current = login(account, OLD_PASSWORD);
        MockHttpSession second = login(account, OLD_PASSWORD);

        // when: 다른 계정 번호를 요청에 넣어도 본인 비밀번호만 변경
        mvc.perform(post("/settings/password").session(current).with(csrf())
                        .param("userId", other.getId().toString()).param("currentPassword", OLD_PASSWORD)
                        .param("newPassword", NEW_PASSWORD).param("passwordConfirmation", NEW_PASSWORD))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login?passwordChanged"));

        // then: 현재 세션 종료·다른 기기 유지·이전 비밀번호 거부·새 비밀번호 로그인 성공
        assertThat(current.isInvalid()).isTrue();
        assertThat(other.getPasswordHash()).isEqualTo(otherHash);
        mvc.perform(get("/settings").session(second)).andExpect(status().isOk());
        mvc.perform(post("/login").with(csrf()).param("loginId", account.getLoginId()).param("password", OLD_PASSWORD))
                .andExpect(unauthenticated()).andExpect(redirectedUrl("/login?error"));
        assertThat(login(account, NEW_PASSWORD)).isNotNull();
    }

    @ParameterizedTest
    @CsvSource({"wrong-current, Changed-password-456, Changed-password-456, currentPassword",
            "Original-password-123, Changed-password-456, mismatching-value, passwordConfirmationMatching",
            "Original-password-123, Original-password-123, Original-password-123, newPassword",
            "Original-password-123, short, short, newPasswordValid"})
    @DisplayName("현재 비밀번호 오류·확인 불일치·재사용·짧은 비밀번호는 저장하지 않고 입력을 지운다")
    void rejectedChangesDoNotSaveOrReflectPasswords(String current, String next, String confirmation, String field) throws Exception {
        // given: 기존 비밀번호로 로그인한 활성 계정
        AppUser account = account(UserRole.ADMIN);
        String hash = account.getPasswordHash();

        // when: 잘못된 비밀번호 변경 요청
        var result = mvc.perform(post("/settings/password").with(user(SsamsPrincipal.from(account))).with(csrf())
                        .param("currentPassword", current).param("newPassword", next).param("passwordConfirmation", confirmation))
                .andExpect(status().isOk()).andExpect(view().name("account/password"))
                .andExpect(model().attributeHasFieldErrors("passwordChangeForm", field)).andReturn();

        // then: 기존 해시를 유지하고 입력 원문과 문자열 표현을 화면에 노출하지 않는다
        assertThat(account.getPasswordHash()).isEqualTo(hash);
        assertThat(result.getResponse().getContentAsString()).doesNotContain(current, next, confirmation);
        var form = (PasswordChangeForm) result.getModelAndView().getModel().get("passwordChangeForm");
        assertThat(form.getCurrentPassword()).isNull();
        assertThat(form.getNewPassword()).isNull();
        assertThat(form.getPasswordConfirmation()).isNull();
        BindingResult errors = (BindingResult) result.getModelAndView().getModel()
                .get(BindingResult.MODEL_KEY_PREFIX + "passwordChangeForm");
        assertThat(errors.getFieldErrors()).allSatisfy(error -> assertThat(error.getRejectedValue()).isNull());
        String errorId = field.equals("currentPassword") ? "currentPasswordError"
                : field.equals("passwordConfirmationMatching") ? "passwordConfirmationError" : "passwordError";
        assertThat(result.getResponse().getContentAsString()).contains("id=\"" + errorId + "\"", "aria-invalid=\"true\"")
                .doesNotContain("id=\"password-errors\"");
    }

    @ParameterizedTest
    @ValueSource(ints = {9, 25})
    @DisplayName("한글 비밀번호의 최소 문자 수와 BCrypt의 UTF-8 바이트 제한을 검증한다")
    void invalidUnicodePasswordsAreRejected(int count) throws Exception {
        // given: 10문자 미만 또는 72바이트 초과인 한글 비밀번호
        AppUser account = account(UserRole.ADMIN);
        String next = "가".repeat(count);
        String hash = account.getPasswordHash();

        // when: 한글 비밀번호로 변경 요청
        mvc.perform(post("/settings/password").with(user(SsamsPrincipal.from(account))).with(csrf())
                        .param("currentPassword", OLD_PASSWORD).param("newPassword", next).param("passwordConfirmation", next))
                .andExpect(model().attributeHasFieldErrors("passwordChangeForm", "newPasswordValid"));

        // then: BCrypt에서 잘릴 수 있는 비밀번호를 저장하지 않는다
        assertThat(account.getPasswordHash()).isEqualTo(hash);
    }

    @Test
    @DisplayName("72바이트 경계의 이모지 비밀번호를 정상 저장하고 공백을 자동 제거하지 않는다")
    void unicodePasswordAtByteBoundaryIsAccepted() throws Exception {
        // given: UTF-8 기준 정확히 72바이트인 비밀번호
        AppUser account = account(UserRole.ADMIN);
        String next = " " + "😀".repeat(17) + "abc";

        // when: 경계값 비밀번호로 변경
        mvc.perform(post("/settings/password").with(user(SsamsPrincipal.from(account))).with(csrf())
                        .param("currentPassword", OLD_PASSWORD).param("newPassword", next).param("passwordConfirmation", next))
                .andExpect(redirectedUrl("/login?passwordChanged"));

        // then: 원래 공백을 포함한 새 비밀번호로 로그인할 수 있다
        assertThat(login(account, next)).isNotNull();
    }

    @Test
    @DisplayName("비로그인 방문자는 변경 페이지와 변경 요청을 사용할 수 없다")
    void anonymousCannotChangePassword() throws Exception {
        // given: 인증 없는 방문자

        // when: 비밀번호 변경 페이지 및 CSRF가 있는 변경 요청
        var page = mvc.perform(get("/settings/password")).andReturn();
        var change = mvc.perform(post("/settings/password").with(csrf())).andReturn();

        // then: 로그인 화면으로 이동한다
        redirectedUrl("/login").match(page);
        redirectedUrl("/login").match(change);
    }

    @Test
    @DisplayName("비밀번호 변경은 CSRF 없는 요청으로 실행되지 않는다")
    void changeRequiresCsrf() throws Exception {
        // given: 활성 계정과 기존 비밀번호 해시
        AppUser account = account(UserRole.ADMIN);
        String hash = account.getPasswordHash();

        // when: CSRF 없이 변경 요청
        mvc.perform(post("/settings/password").with(user(SsamsPrincipal.from(account)))
                        .param("currentPassword", OLD_PASSWORD).param("newPassword", NEW_PASSWORD)
                        .param("passwordConfirmation", NEW_PASSWORD))
                .andExpect(status().isForbidden());

        // then: 비밀번호는 변경되지 않는다
        assertThat(account.getPasswordHash()).isEqualTo(hash);
    }

    @Test
    @DisplayName("관리자 초기화는 공유 학부모 계정에 적용되고 결과를 한 번만 보여주며 기존 세션을 유지한다")
    void adminResetsSharedParentPasswordAndResultIsConsumedOnce() throws Exception {
        // given: 두 자녀를 가진 학부모와 로그인한 관리자 및 학부모의 기존 세션
        AppUser admin = account(UserRole.ADMIN);
        AppUser parent = account(UserRole.PARENT);
        Child first = children.saveAndFlush(Child.create(parent, "첫째"));
        children.saveAndFlush(Child.create(parent, "둘째"));
        MockHttpSession adminSession = login(admin, OLD_PASSWORD);
        MockHttpSession parentSession = login(parent, OLD_PASSWORD);

        // when: 관리자가 학생 상세에서 해당 학부모 비밀번호 초기화 후 결과 조회
        var issued = mvc.perform(post(resetPath(parent)).session(adminSession).with(csrf())
                        .param("returnChildId", first.getId().toString()))
                .andExpect(status().is3xxRedirection()).andExpect(header().string("Cache-Control", containsString("no-store")))
                .andReturn();
        ResetPassword reset = (ResetPassword) issued.getFlashMap().get("resetPassword");
        var page = mvc.perform(get(issued.getResponse().getRedirectedUrl()).session(adminSession))
                .andExpect(status().isOk()).andExpect(view().name("account/password-reset"))
                .andExpect(header().string("Cache-Control", containsString("no-store"))).andReturn();

        // then: 생성값 전달·해시 저장·기존 세션 유지·이전 비밀번호 거부·새로고침 시 결과 미노출
        assertThat(reset.password()).matches("Reset-[A-Za-z2-9]{12}");
        assertThat(reset.toString()).doesNotContain(reset.password(), reset.loginId(), reset.parentName());
        assertThat(page.getResponse().getContentAsString()).contains(reset.password(), "data-secret-copy",
                "/admin/children/" + first.getId()).doesNotContain(parent.getPasswordHash(), "#{");
        assertThat(encoder.matches(reset.password(), parent.getPasswordHash())).isTrue();
        String hash = parent.getPasswordHash();
        mvc.perform(get(issued.getResponse().getRedirectedUrl()).session(adminSession))
                .andExpect(redirectedUrl("/admin/children"));
        assertThat(parent.getPasswordHash()).isEqualTo(hash);
        mvc.perform(get("/settings").session(parentSession)).andExpect(status().isOk());
        mvc.perform(post("/login").with(csrf()).param("loginId", parent.getLoginId()).param("password", OLD_PASSWORD))
                .andExpect(unauthenticated()).andExpect(redirectedUrl("/login?error"));
        assertThat(login(parent, reset.password())).isNotNull();
    }

    @ParameterizedTest
    @EnumSource(value = UserRole.class, names = {"COACH", "PARENT"})
    @DisplayName("관리자가 아닌 사용자는 학부모 비밀번호 초기화를 실행할 수 없다")
    void resetRequiresAdmin(UserRole role) throws Exception {
        // given: 관리자가 아닌 로그인 사용자와 초기화 대상 학부모
        AppUser actor = account(role);
        AppUser parent = users.saveAndFlush(activeParent("target-parent"));
        Child child = children.saveAndFlush(Child.create(parent, "학생"));
        String hash = parent.getPasswordHash();

        // when: 관리자가 아닌 사용자가 유효한 CSRF로 초기화 요청
        mvc.perform(post(resetPath(parent)).with(user(SsamsPrincipal.from(actor))).with(csrf())
                        .param("returnChildId", child.getId().toString()))
                .andExpect(status().isForbidden());

        // then: 기존 비밀번호가 유지된다
        assertThat(parent.getPasswordHash()).isEqualTo(hash);
    }

    @Test
    @DisplayName("관리자 초기화는 CSRF 없는 요청으로 실행되지 않는다")
    void resetRequiresCsrf() throws Exception {
        // given: 활성 관리자와 초기화 대상 학부모
        AppUser admin = account(UserRole.ADMIN);
        AppUser parent = account(UserRole.PARENT);
        Child child = children.saveAndFlush(Child.create(parent, "학생"));
        String hash = parent.getPasswordHash();

        // when: CSRF 없이 초기화 요청
        mvc.perform(post(resetPath(parent)).with(user(SsamsPrincipal.from(admin)))
                        .param("returnChildId", child.getId().toString()))
                .andExpect(status().isForbidden());

        // then: 기존 비밀번호가 유지된다
        assertThat(parent.getPasswordHash()).isEqualTo(hash);
    }

    @ParameterizedTest
    @EnumSource(value = UserStatus.class, names = {"INVITED", "SUSPENDED", "WITHDRAWN"})
    @DisplayName("초대 대기·정지·탈퇴 학부모는 비밀번호 초기화 대상이 아니다")
    void inactiveParentsCannotBeReset(UserStatus state) throws Exception {
        // given: 초대 대기 또는 비활성 상태로 전환된 학부모
        AppUser admin = account(UserRole.ADMIN);
        AppUser parent = state == UserStatus.INVITED ? AppUser.createInvitedParent("학부모", null, null) : activeParent("target-parent");
        parent = users.saveAndFlush(parent);
        Child child = children.saveAndFlush(Child.create(parent, "학생"));
        if (state == UserStatus.SUSPENDED) parent.suspend();
        if (state == UserStatus.WITHDRAWN) parent.withdraw();
        users.flush();
        String hash = parent.getPasswordHash();

        // when: 비활성 학부모의 비밀번호 초기화 요청
        mvc.perform(post(resetPath(parent)).with(user(SsamsPrincipal.from(admin))).with(csrf())
                        .param("returnChildId", child.getId().toString()))
                .andExpect(status().isForbidden());

        // then: 비밀번호와 계정 상태를 변경하지 않는다
        assertThat(parent.getPasswordHash()).isEqualTo(hash);
        assertThat(parent.getStatus()).isEqualTo(state);
    }

    @Test
    @DisplayName("존재하지 않는 학생을 지정하면 학부모 비밀번호를 초기화하지 않는다")
    void resetRejectsMissingChildWithoutIssuingPassword() throws Exception {
        // given: 활성 학부모와 존재하지 않는 학생 번호를 가진 관리자 요청
        AppUser admin = account(UserRole.ADMIN);
        AppUser parent = account(UserRole.PARENT);
        String hash = parent.getPasswordHash();

        // when: 유효한 관리자 인증과 CSRF 토큰으로 초기화 요청
        var result = mvc.perform(post(resetPath(parent)).with(user(SsamsPrincipal.from(admin))).with(csrf())
                .param("returnChildId", Long.toString(Long.MAX_VALUE)));

        // then: 요청을 거부하고 임시 비밀번호를 발급하거나 기존 비밀번호를 변경하지 않는다
        result.andExpect(status().isForbidden());
        assertThat(result.andReturn().getFlashMap().containsKey("resetPassword")).isFalse();
        assertThat(parent.getPasswordHash()).isEqualTo(hash);
    }

    @Test
    @DisplayName("학생의 실제 대표 학부모와 다른 계정으로 초기화를 요청하면 거부한다")
    void resetRejectsMismatchedParent() throws Exception {
        // given: 학생의 학부모와 요청에서 바꿔 넣을 다른 학부모
        AppUser admin = account(UserRole.ADMIN);
        AppUser parent = account(UserRole.PARENT);
        AppUser other = users.saveAndFlush(activeParent("other-parent"));
        Child child = children.saveAndFlush(Child.create(parent, "학생"));
        String hash = other.getPasswordHash();

        // when: 다른 학부모를 대상 경로에 넣어 초기화 요청
        mvc.perform(post(resetPath(other)).with(user(SsamsPrincipal.from(admin))).with(csrf())
                        .param("returnChildId", child.getId().toString()))
                .andExpect(status().isForbidden());

        // then: 다른 학부모 비밀번호를 변경하지 않는다
        assertThat(other.getPasswordHash()).isEqualTo(hash);
    }

    @ParameterizedTest
    @EnumSource(UserStatus.class)
    @DisplayName("학생 상세는 초대 대기 시 재발급, 활성 학부모일 때만 초기화 버튼을 보여준다")
    void childDetailOffersActionForParentState(UserStatus state) throws Exception {
        // given: 계정 상태별 학부모와 학생 상세를 조회하는 관리자
        AppUser admin = account(UserRole.ADMIN);
        AppUser parent = state == UserStatus.INVITED ? AppUser.createInvitedParent("학부모", null, null) : activeParent("target-parent");
        parent = users.saveAndFlush(parent);
        Child child = children.saveAndFlush(Child.create(parent, "학생"));
        if (state == UserStatus.SUSPENDED) parent.suspend();
        if (state == UserStatus.WITHDRAWN) parent.withdraw();
        users.flush();

        // when: 관리자가 학생 상세 조회
        var result = mvc.perform(get("/admin/children/" + child.getId()).with(user(SsamsPrincipal.from(admin))))
                .andExpect(status().isOk()).andReturn();

        // then: 상태별로 가능한 버튼만 보여주고 초기화 확인 메시지를 제공한다
        String html = result.getResponse().getContentAsString();
        assertThat(html.contains("/password/reset")).isEqualTo(state == UserStatus.ACTIVE);
        assertThat(html.contains("/invitations/reissue")).isEqualTo(state == UserStatus.INVITED);
        if (state == UserStatus.ACTIVE) assertThat(html).contains("data-confirm-message");
    }

    @Test
    @DisplayName("영어 비밀번호 변경 화면에 번역 문구와 자녀 선택을 유지하는 경로를 제공한다")
    void englishPagePreservesSelectedChild() throws Exception {
        // given: 자녀가 있는 학부모 계정
        AppUser parent = account(UserRole.PARENT);
        Child child = children.saveAndFlush(Child.create(parent, "학생"));

        // when: 영어로 선택한 자녀의 비밀번호 변경 페이지 조회
        var result = mvc.perform(get("/settings/password").param("childId", child.getId().toString())
                        .sessionAttr(SessionLocaleResolver.LOCALE_SESSION_ATTRIBUTE_NAME, Locale.ENGLISH)
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk()).andReturn();

        // then: 영어 문구와 동일 자녀의 내 정보로 돌아가는 경로를 제공한다
        assertThat(result.getResponse().getContentAsString()).contains("Change password", "Current password",
                "/settings?childId=" + child.getId()).doesNotContain("#{");
    }

    private AppUser account(UserRole role) {
        AppUser user = switch (role) {
            case ADMIN -> AppUser.createAdmin("password-admin", encoder.encode(OLD_PASSWORD), "관리자");
            case COACH -> AppUser.createCoach("password-coach", encoder.encode(OLD_PASSWORD), "강사");
            case PARENT -> activeParent("password-parent");
        };
        return users.saveAndFlush(user);
    }

    private AppUser activeParent(String loginId) {
        AppUser parent = AppUser.createInvitedParent("학부모", null, null);
        parent.completeInvitation(loginId, encoder.encode(OLD_PASSWORD));
        return parent;
    }

    private MockHttpSession login(AppUser user, String password) throws Exception {
        MvcResult result = mvc.perform(post("/login").with(csrf()).param("loginId", user.getLoginId()).param("password", password))
                .andExpect(status().is3xxRedirection()).andExpect(authenticated().withUsername(user.getLoginId())).andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private String resetPath(AppUser parent) {
        return "/admin/parents/" + parent.getId() + "/password/reset";
    }
}
