package com.ssams.account.web;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.web.InvitationCompletionController;
import com.ssams.account.domain.AccountInvitation;
import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.repository.ChildRepository;
import com.ssams.account.application.InvitationCompletionGrant;
import com.ssams.account.application.InvitationTokenService;
import com.ssams.account.application.IssuedInvitation;
import com.ssams.account.application.ParentInvitationService;
import com.ssams.child.domain.Child;
import com.ssams.global.i18n.LanguageSession;
import com.ssams.global.i18n.SupportedLanguage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;

import java.lang.reflect.Modifier;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@ExtendWith(OutputCaptureExtension.class)
@Import({
        TestcontainersConfiguration.class,
        InvitationWebIntegrationTest.PasswordEncoderTestConfiguration.class
})
@AutoConfigureMockMvc
@SpringBootTest
class InvitationWebIntegrationTest {

    private static final String COMPLETION_PATH = "/invitations/complete";
    private static final String VERIFY_PATH = COMPLETION_PATH + "/verify";
    private static final String ACCOUNT_PATH = COMPLETION_PATH + "/account";
    private static final String RAW_PASSWORD = "Parent-password-123!";
    private static final Pattern ISSUED_CODE = Pattern.compile(
            "<code class=\"secret-code\">([A-HJ-NP-Z2-9]{6})</code>"
    );
    private static final Pattern FLOW_ID_INPUT = Pattern.compile(
            "<input\\b[^>]*\\bname=\"flowId\"[^>]*>",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern VALUE_ATTRIBUTE = Pattern.compile(
            "\\bvalue=\"([^\"]+)\"",
            Pattern.CASE_INSENSITIVE
    );

    @Autowired
    MockMvc mockMvc;

    @Autowired
    ParentInvitationService parentInvitationService;

    @Autowired
    InvitationTokenService tokenService;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    AccountInvitationRepository invitationRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    BlockingPasswordEncoder passwordEncoder;

    @Autowired
    Clock clock;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Autowired
    LanguageSession languageSession;

    @BeforeEach
    void cleanDatabase() {
        passwordEncoder.reset();
        invitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @AfterEach
    void releaseBlockedEncoding() {
        passwordEncoder.reset();
    }

    @Test
    void anonymousUserCanOpenCodeFormAndBothStepsKeepCsrfProtection() throws Exception {
        IssuedInvitation issued = issueParent("CSRF 학부모");

        mockMvc.perform(get(COMPLETION_PATH))
                .andExpect(status().isOk())
                .andExpect(view().name("account/invitation/complete"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("action=\"/invitations/complete/verify\"")))
                .andExpect(content().string(containsString("name=\"_csrf\"")));

        mockMvc.perform(post(VERIFY_PATH)
                        .param("invitationCode", issued.getInvitationCode()))
                .andExpect(status().isForbidden());

        assertParentIsStillInvited(issued.getParentId());

        VerifiedFlow flow = verifyInvitation(issued);

        mockMvc.perform(validAccountPost(flow)
                        .param("password", RAW_PASSWORD)
                        .param("passwordConfirmation", RAW_PASSWORD))
                .andExpect(status().isForbidden());

        assertParentIsStillInvited(issued.getParentId());
        assertThat(currentGrant(flow.session())).isNotNull();
    }

    @Test
    void codeValidationErrorIsProgrammaticallyConnectedToItsInput() throws Exception {
        // given: 초대 코드 최대 길이를 넘겨 필드 검증 오류가 발생하는 요청
        String oversizedCode = "S".repeat(129);

        // when: 익명 학부모가 잘못된 초대 코드를 제출
        MvcResult result = mockMvc.perform(post(VERIFY_PATH)
                        .with(csrf())
                        .param("invitationCode", oversizedCode))
                .andExpect(status().isOk())
                .andExpect(view().name("account/invitation/complete"))
                .andReturn();

        // then: 언어 선택은 제목과 입력 폼 사이에 있고 입력 오류는 보조 기술에 알림
        String html = result.getResponse().getContentAsString();
        assertThat(html.substring(html.indexOf("id=\"auth-page-title\""), html.indexOf("action=\"" + VERIFY_PATH + "\"")))
                .contains("class=\"language-switcher\"", "name=\"returnTo\" value=\"" + COMPLETION_PATH + "\"");
        assertThat(html)
                .contains(
                        "href=\"/css/auth-app.css\"",
                        "auth-app-page auth-invitation-verify-page",
                        "<label for=\"invitationCode\"",
                        "id=\"invitationCodeHelp\""
                )
                .contains("id=\"invitationCodeError\"");
        assertThat(extractInputTag(html, "invitationCode"))
                .contains("aria-describedby=\"invitationCodeHelp invitationCodeError\"")
                .contains("aria-invalid=\"true\"");
    }

    @Test
    void authenticatedUserCannotStartOrCompleteAnotherParentsInvitation() throws Exception {
        IssuedInvitation issued = issueParent("인증 경계 학부모");

        mockMvc.perform(get(COMPLETION_PATH)
                        .with(user("active.parent").roles("PARENT")))
                .andExpect(status().isForbidden());

        mockMvc.perform(post(VERIFY_PATH)
                        .with(user("active.admin").roles("ADMIN"))
                        .with(csrf())
                        .param("invitationCode", issued.getInvitationCode()))
                .andExpect(status().isForbidden());

        assertParentIsStillInvited(issued.getParentId());
    }

    @Test
    void invalidCodeUsesGenericErrorAndDoesNotEnterResponseModelOrSession() throws Exception {
        String unknownCode = "A".repeat(43);
        String tokenHash = tokenService.hash(unknownCode);
        MockHttpSession session = new MockHttpSession();

        MvcResult result = mockMvc.perform(post(VERIFY_PATH)
                        .session(session)
                        .with(csrf())
                        .param("invitationCode", unknownCode))
                .andExpect(status().isOk())
                .andExpect(view().name("account/invitation/complete"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("초대를 완료할 수 없습니다.")))
                .andExpect(content().string(not(containsString(unknownCode))))
                .andExpect(content().string(not(containsString(tokenHash))))
                .andReturn();

        assertThat(currentGrant(session)).isNull();
        assertModelDoesNotContainSecrets(result, unknownCode, tokenHash);
        assertSessionDoesNotContainSecrets(session, unknownCode, tokenHash);
    }

    @Test
    void invalidVerificationInAnotherTabDoesNotClearCurrentGrant() throws Exception {
        IssuedInvitation issued = issueParent("다중 탭 학부모");
        MockHttpSession session = new MockHttpSession();
        VerifiedFlow currentFlow = verifyInvitation(session, issued);
        String unknownCode = "Z".repeat(43);

        mockMvc.perform(post(VERIFY_PATH)
                        .session(session)
                        .with(csrf())
                        .param("invitationCode", unknownCode))
                .andExpect(status().isOk())
                .andExpect(view().name("account/invitation/complete"))
                .andExpect(content().string(containsString("초대를 완료할 수 없습니다.")));

        assertThat(currentGrant(session)).isNotNull();
        assertThat(currentGrant(session).getFlowId()).isEqualTo(currentFlow.flowId());
        assertParentIsStillInvited(issued.getParentId());
    }

    @Test
    void invalidCodeBindingErrorRemovesRejectedValue() throws Exception {
        String oversizedCode = "S".repeat(129);

        MvcResult result = mockMvc.perform(post(VERIFY_PATH)
                        .with(csrf())
                        .param("invitationCode", oversizedCode))
                .andExpect(status().isOk())
                .andExpect(view().name("account/invitation/complete"))
                .andExpect(content().string(not(containsString(oversizedCode))))
                .andReturn();

        BindingResult bindingResult = (BindingResult) result.getModelAndView()
                .getModel()
                .get(BindingResult.MODEL_KEY_PREFIX + "invitationCodeForm");
        assertThat(bindingResult).isNotNull();
        assertThat(bindingResult.getFieldErrors())
                .allSatisfy(error -> assertThat(error.getRejectedValue()).isNull());
    }

    @Test
    void validCodeUsesPrgAndStoresOnlyShortLivedServerSideGrant() throws Exception {
        IssuedInvitation issued = issueParent("단계 검증 학부모");
        String tokenHash = tokenService.hash(issued.getInvitationCode());
        MockHttpSession session = new MockHttpSession();
        String sessionIdBeforeVerification = session.getId();
        LocalDateTime beforeVerification = utcNow();

        MvcResult verification = mockMvc.perform(post(VERIFY_PATH)
                        .session(session)
                        .with(csrf())
                        .param("invitationCode", issued.getInvitationCode()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(ACCOUNT_PATH))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();

        assertThat(session.getId()).isNotEqualTo(sessionIdBeforeVerification);
        assertThat(verification.getResponse().getRedirectedUrl())
                .doesNotContain(issued.getInvitationCode(), tokenHash);

        InvitationCompletionGrant grant = currentGrant(session);
        assertThat(grant).isNotNull();
        assertThat(grant.getValidUntil())
                .isAfter(beforeVerification)
                .isBeforeOrEqualTo(utcNow().plusMinutes(10));
        assertGrantHasNoCredentialMaterial(grant, issued.getInvitationCode(), tokenHash);
        assertSessionDoesNotContainSecrets(session, issued.getInvitationCode(), tokenHash);

        MvcResult accountPage = mockMvc.perform(get(ACCOUNT_PATH).session(session))
                .andExpect(status().isOk())
                .andExpect(view().name("account/invitation/account"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("name=\"flowId\"")))
                .andExpect(content().string(not(containsString("name=\"preferredLanguage\""))))
                .andExpect(content().string(not(containsString("선호 언어"))))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(not(containsString(issued.getInvitationCode()))))
                .andExpect(content().string(not(containsString(tokenHash))))
                .andReturn();

        assertThat(extractFlowId(accountPage)).isEqualTo(grant.getFlowId());
        assertParentIsStillInvited(issued.getParentId());
        assertThat(invitationRepository.findAll())
                .singleElement()
                .extracting(AccountInvitation::getAcceptedAt)
                .isNull();
    }

    @Test
    void threeCharacterLoginIdIsRejectedBeforeAccountActivation() throws Exception {
        // given: 초대 검증을 마친 학부모와 3자 아이디
        IssuedInvitation issued = issueParent("아이디 길이 검증 학부모");
        VerifiedFlow flow = verifyInvitation(issued);

        // when: 정상 비밀번호와 3자 아이디로 가입 요청
        var result = mockMvc.perform(post(ACCOUNT_PATH).session(flow.session()).with(csrf())
                        .param("flowId", flow.flowId()).param("loginId", "abc")
                        .param("password", RAW_PASSWORD).param("passwordConfirmation", RAW_PASSWORD))
                .andExpect(status().isOk()).andExpect(view().name("account/invitation/account")).andReturn();

        // then: 아이디 바로 아래에 길이 오류를 표시하고 계정은 초대 대기로 유지한다
        assertThat(result.getResponse().getContentAsString()).contains("로그인 ID는 4자 이상 50자 이하로 입력해 주세요.");
        assertParentIsStillInvited(issued.getParentId());
    }

    @Test
    void fourCharacterLoginIdCanCompleteRegistration() throws Exception {
        // given: 초대 검증을 마친 학부모와 최소 길이인 4자 아이디
        IssuedInvitation issued = issueParent("최소 길이 아이디 학부모");
        VerifiedFlow flow = verifyInvitation(issued);

        // when: 정상 비밀번호와 4자 아이디로 가입 요청
        mockMvc.perform(post(ACCOUNT_PATH).session(flow.session()).with(csrf())
                        .param("flowId", flow.flowId()).param("loginId", "abcd")
                        .param("password", RAW_PASSWORD).param("passwordConfirmation", RAW_PASSWORD))
                .andExpect(redirectedUrl("/login?invitationCompleted"));

        // then: 4자 아이디로 계정이 활성화된다
        AppUser parent = appUserRepository.findById(issued.getParentId()).orElseThrow();
        assertThat(parent.getLoginId()).isEqualTo("abcd");
        assertThat(parent.getStatus()).isEqualTo(UserStatus.ACTIVE);
    }

    @Test
    void accountValidationErrorsAreProgrammaticallyConnectedToTheirInputs() throws Exception {
        // given: 초대 검증을 마친 학부모와 로그인 ID·비밀번호·확인값 오류를 포함한 입력
        IssuedInvitation issued = issueParent("접근성 검증 학부모");
        VerifiedFlow flow = verifyInvitation(issued);

        // when: 계정 설정 폼에 유효하지 않은 값을 제출
        MvcResult result = mockMvc.perform(post(ACCOUNT_PATH)
                        .session(flow.session())
                        .with(csrf())
                        .param("flowId", flow.flowId())
                        .param("loginId", "x")
                        .param("password", "short")
                        .param("passwordConfirmation", "different"))
                .andExpect(status().isOk())
                .andExpect(view().name("account/invitation/account"))
                .andReturn();

        // then: 각 입력은 해당 오류 영역을 참조하고 중복 길이 문구 없이 오류 상태를 보조 기술에 알림
        String html = result.getResponse().getContentAsString();
        assertThat(html.substring(html.indexOf("id=\"auth-page-title\""), html.indexOf("action=\"" + ACCOUNT_PATH + "\"")))
                .contains("class=\"language-switcher\"", "name=\"returnTo\" value=\"" + ACCOUNT_PATH + "\"");
        assertThat(html).contains(
                "href=\"/css/auth-app.css\"",
                "auth-app-page auth-invitation-account-page",
                "<label for=\"loginId\"",
                "id=\"loginIdHelp\"",
                "id=\"loginIdError\"",
                "<label for=\"password\"",
                "id=\"passwordHelp\"",
                "id=\"passwordError\"",
                "<label for=\"passwordConfirmation\"",
                "id=\"passwordConfirmationError\"",
                "src=\"/js/password-confirmation.js\"",
                "id=\"passwordMatchStatus\" class=\"password-match-status\" role=\"status\"",
                "aria-live=\"polite\" aria-atomic=\"true\"",
                "data-match-message=\"비밀번호 확인이 일치합니다.\"",
                "data-mismatch-message=\"비밀번호 확인이 일치하지 않습니다.\""
        ).doesNotContain(
                "초대 코드를 확인했습니다. 앞으로 사용할 로그인 정보를 입력해 주세요.",
                "비밀번호는 10자 이상 72자 이하로 입력해 주세요.",
                "id=\"passwordCodePointLengthValidError\"",
                "id=\"passwordConfirmationMatchingError\""
        );
        assertThat(extractInputTag(html, "loginId"))
                .contains("aria-describedby=\"loginIdError\"")
                .contains("aria-invalid=\"true\"");
        assertThat(extractInputTag(html, "password"))
                .contains("aria-describedby=\"passwordError\"")
                .contains("aria-invalid=\"true\"");
        assertThat(extractInputTag(html, "passwordConfirmation"))
                .contains("aria-describedby=\"passwordConfirmationError\"")
                .contains("aria-invalid=\"true\"");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("passwordDisplayCases")
    void invalidPasswordShowsErrorsBelowInputWithoutDuplicatedLengthMessage(
            String scenario, String password, String expectedMessage
    ) throws Exception {
        // given: 초대 검증을 마친 학부모와 필수·최소 문자 수·최대 바이트 제한을 위반한 비밀번호
        IssuedInvitation issued = issueParent("비밀번호 오류 표시 학부모");
        VerifiedFlow flow = verifyInvitation(issued);

        // when: 동일한 비밀번호와 확인값을 제출해 서버 검증에 실패
        MvcResult result = mockMvc.perform(validAccountPost(flow)
                        .with(csrf())
                        .param("password", password)
                        .param("passwordConfirmation", password))
                .andExpect(status().isOk())
                .andExpect(view().name("account/invitation/account"))
                .andReturn();

        // then: 입력 바로 아래에 해당 오류를 표시하고 비밀번호 원문과 중복 길이 문구는 남기지 않음
        BindingResult errors = (BindingResult) result.getModelAndView().getModel()
                .get(BindingResult.MODEL_KEY_PREFIX + "invitationAccountForm");
        assertThat(errors.getFieldErrors()).allSatisfy(error ->
                assertThat(error.getRejectedValue()).isNull());
        String html = result.getResponse().getContentAsString();
        assertThat(html)
                .contains(expectedMessage)
                .containsPattern("(?s)<input\\b[^>]*id=\"password\"[^>]*>\\s*<p\\b[^>]*id=\"passwordError\"")
                .doesNotContain("비밀번호는 10자 이상 72자 이하로 입력해 주세요.");
        assertThat(extractInputTag(html, "password")).doesNotContain("value=");
        assertThat(extractInputTag(html, "passwordConfirmation")).doesNotContain("value=");
        assertParentIsStillInvited(issued.getParentId());
    }

    private static Stream<Arguments> passwordDisplayCases() {
        return Stream.of(
                Arguments.of("빈 비밀번호는 필수 오류 표시", "", "비밀번호를 입력해 주세요."),
                Arguments.of("짧은 비밀번호는 최소 문자 수 오류만 표시", "short",
                        "비밀번호는 문자 기준 10자 이상 입력해 주세요."),
                Arguments.of("이모지 다섯 개는 최소 문자 수 오류만 표시", "😀".repeat(5),
                        "비밀번호는 문자 기준 10자 이상 입력해 주세요."),
                Arguments.of("ASCII 73자는 최대 바이트 오류만 표시", "A".repeat(73),
                        "비밀번호가 너무 깁니다. 조금 더 짧게 입력해 주세요."),
                Arguments.of("한글 25자는 최대 바이트 오류만 표시", "가".repeat(25),
                        "비밀번호가 너무 깁니다. 조금 더 짧게 입력해 주세요.")
        );
    }

    @Test
    void unavailableLoginIdErrorIsProgrammaticallyConnectedToTheLoginIdInput()
            throws Exception {
        // given: 이미 사용 중인 로그인 ID와 계정 설정 단계까지 검증한 별도 학부모 초대
        appUserRepository.saveAndFlush(AppUser.createAdmin(
                "parent.web",
                "encoded-existing-password",
                "기존 관리자"
        ));
        IssuedInvitation issued = issueParent("중복 ID 접근성 검증 학부모");
        VerifiedFlow flow = verifyInvitation(issued);

        // when: 초대 학부모가 이미 사용 중인 로그인 ID로 계정 설정을 제출
        MvcResult result = mockMvc.perform(validAccountPost(flow)
                        .with(csrf())
                        .param("password", RAW_PASSWORD)
                        .param("passwordConfirmation", RAW_PASSWORD))
                .andExpect(status().isOk())
                .andExpect(view().name("account/invitation/account"))
                .andReturn();

        // then: 중복 오류는 로그인 ID 필드에 연결되고 초대 계정은 활성화되지 않음
        String html = result.getResponse().getContentAsString();
        assertThat(html)
                .contains(
                        "id=\"loginIdError\"",
                        "사용할 수 없는 로그인 ID입니다. 다른 로그인 ID를 입력해 주세요."
                )
                .doesNotContain("id=\"invitationAccountError\"");
        assertThat(extractInputTag(html, "loginId"))
                .contains("aria-describedby=\"loginIdError\"")
                .contains("aria-invalid=\"true\"");
        assertParentIsStillInvited(issued.getParentId());
    }

    @Test
    void accountStepRequiresGrantAndMatchingFlowIdWithoutBreakingNewerTab() throws Exception {
        IssuedInvitation first = issueParent("첫 번째 탭 학부모");
        IssuedInvitation second = issueParent("두 번째 탭 학부모");

        mockMvc.perform(get(ACCOUNT_PATH))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, containsString(COMPLETION_PATH)));

        mockMvc.perform(post(ACCOUNT_PATH)
                        .with(csrf())
                        .param("flowId", "missing-grant-flow")
                        .param("loginId", "missing.grant")
                        .param("password", RAW_PASSWORD)
                        .param("passwordConfirmation", RAW_PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, containsString(COMPLETION_PATH)));

        MockHttpSession sharedSession = new MockHttpSession();
        VerifiedFlow staleFlow = verifyInvitation(sharedSession, first);
        VerifiedFlow currentFlow = verifyInvitation(sharedSession, second);

        mockMvc.perform(validAccountPost(staleFlow)
                        .with(csrf())
                        .param("password", RAW_PASSWORD)
                        .param("passwordConfirmation", RAW_PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, containsString(ACCOUNT_PATH)));

        assertParentIsStillInvited(first.getParentId());
        assertParentIsStillInvited(second.getParentId());
        assertThat(currentGrant(sharedSession)).isNotNull();
        assertThat(currentGrant(sharedSession).getFlowId()).isEqualTo(currentFlow.flowId());
    }

    @Test
    void restartRequiresCsrfAndClearsOnlyAfterExplicitPost() throws Exception {
        IssuedInvitation issued = issueParent("다시 시작 학부모");
        VerifiedFlow flow = verifyInvitation(issued);

        mockMvc.perform(get(COMPLETION_PATH).session(flow.session()))
                .andExpect(status().isOk());
        assertThat(currentGrant(flow.session())).isNotNull();

        mockMvc.perform(post(COMPLETION_PATH + "/restart").session(flow.session()))
                .andExpect(status().isForbidden());
        assertThat(currentGrant(flow.session())).isNotNull();

        mockMvc.perform(post(COMPLETION_PATH + "/restart")
                        .session(flow.session())
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(COMPLETION_PATH));
        assertThat(currentGrant(flow.session())).isNull();
        assertParentIsStillInvited(issued.getParentId());
    }

    @Test
    void olderCompletionCannotRemoveGrantVerifiedConcurrentlyInAnotherTab() throws Exception {
        IssuedInvitation first = issueParent("동시 완료 학부모");
        IssuedInvitation second = issueParent("동시 검증 학부모");
        MockHttpSession sharedSession = new MockHttpSession();
        VerifiedFlow firstFlow = verifyInvitation(sharedSession, first);
        CountDownLatch encodingStarted = new CountDownLatch(1);
        CountDownLatch releaseEncoding = new CountDownLatch(1);
        passwordEncoder.blockNextEncoding(encodingStarted, releaseEncoding);
        ExecutorService executor = Executors.newSingleThreadExecutor();

        try {
            Future<MvcResult> firstCompletion = executor.submit(() -> mockMvc.perform(
                            validAccountPost(firstFlow)
                                    .with(csrf())
                                    .param("password", RAW_PASSWORD)
                                    .param("passwordConfirmation", RAW_PASSWORD))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("/login?invitationCompleted"))
                    .andReturn());

            assertThat(encodingStarted.await(5, TimeUnit.SECONDS)).isTrue();
            VerifiedFlow secondFlow = verifyInvitation(sharedSession, second);
            releaseEncoding.countDown();
            firstCompletion.get(10, TimeUnit.SECONDS);

            assertThat(appUserRepository.findById(first.getParentId()).orElseThrow().getStatus())
                    .isEqualTo(UserStatus.ACTIVE);
            assertParentIsStillInvited(second.getParentId());
            assertThat(currentGrant(sharedSession)).isNotNull();
            assertThat(currentGrant(sharedSession).getFlowId()).isEqualTo(secondFlow.flowId());
        } finally {
            releaseEncoding.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void accountInputErrorsKeepGrantButRemovePasswordsFromResponseAndModel() throws Exception {
        IssuedInvitation issued = issueParent("입력 오류 학부모");
        VerifiedFlow flow = verifyInvitation(issued);
        String password = "RAW-MISMATCH-PASSWORD-A";
        String confirmation = "RAW-MISMATCH-PASSWORD-B";
        String tokenHash = tokenService.hash(issued.getInvitationCode());

        MvcResult result = mockMvc.perform(validAccountPost(flow)
                        .with(csrf())
                        .param("password", password)
                        .param("passwordConfirmation", confirmation))
                .andExpect(status().isOk())
                .andExpect(view().name("account/invitation/account"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("name=\"flowId\"")))
                .andExpect(content().string(not(containsString(issued.getInvitationCode()))))
                .andExpect(content().string(not(containsString(tokenHash))))
                .andExpect(content().string(not(containsString(password))))
                .andExpect(content().string(not(containsString(confirmation))))
                .andReturn();

        assertThat(currentGrant(flow.session())).isNotNull();
        assertThat(currentGrant(flow.session()).getFlowId()).isEqualTo(flow.flowId());
        assertModelDoesNotContainSecrets(
                result,
                issued.getInvitationCode(),
                tokenHash,
                password,
                confirmation
        );
        assertParentIsStillInvited(issued.getParentId());
    }

    @Test
    void matchingGrantCompletesAccountAndIsRemovedAfterSuccess(CapturedOutput output) throws Exception {
        // given: 검증을 통과해 계정 완료 권한을 얻은 학부모 초대
        IssuedInvitation issued = issueParent("완료 학부모");
        VerifiedFlow flow = verifyInvitation(issued);
        String tokenHash = tokenService.hash(issued.getInvitationCode());

        // when: 일치하는 완료 권한과 유효한 비밀번호로 학부모 계정을 활성화
        MvcResult result = mockMvc.perform(validAccountPost(flow)
                        .with(csrf())
                        .param("password", RAW_PASSWORD)
                        .param("passwordConfirmation", RAW_PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?invitationCompleted"))
                .andReturn();

        // then: 계정은 활성화되고 초대가 수락되며 완료 권한과 민감정보가 남지 않음
        assertThat(result.getResponse().getRedirectedUrl())
                .doesNotContain(issued.getInvitationCode(), tokenHash, RAW_PASSWORD, flow.flowId());
        assertThat(currentGrant(flow.session())).isNull();

        AppUser parent = appUserRepository.findById(issued.getParentId()).orElseThrow();
        assertThat(parent.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(parent.getLoginId()).isEqualTo("parent.web");
        assertThat(parent.getPreferredLang()).isEqualTo("ko");
        assertThat(passwordEncoder.matches(RAW_PASSWORD, parent.getPasswordHash())).isTrue();
        assertThat(invitationRepository.findAll())
                .singleElement()
                .extracting(AccountInvitation::getAcceptedAt)
                .isNotNull();

        assertThat(output.getAll())
                .doesNotContain(issued.getInvitationCode(), tokenHash, RAW_PASSWORD);
        Child child = childRepository.saveAndFlush(Child.create(parent, "초대 완료 테스트 학생"));

        // when: 활성화된 학부모로 로그인해 학부모 진입 경로를 요청
        MvcResult login = mockMvc.perform(post("/login")
                        .with(csrf())
                        .param("loginId", "parent.web")
                        .param("password", RAW_PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/parent"))
                .andExpect(authenticated().withUsername("parent.web").withRoles("PARENT"))
                .andReturn();

        MockHttpSession authenticatedSession =
                (MockHttpSession) login.getRequest().getSession(false);
        assertThat(authenticatedSession).isNotNull();

        // then: 첫 자녀의 홈으로 이동하고 해당 대시보드에 접근할 수 있음
        mockMvc.perform(get("/parent").session(authenticatedSession))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/parent/children/" + child.getId()));
        mockMvc.perform(get("/parent/children/{childId}", child.getId())
                        .session(authenticatedSession))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("초대 완료 테스트 학생")));
    }

    @Test
    void explicitEnglishSelectionSurvivesVerificationAndIsSavedOnCompletion() throws Exception {
        // given: 영어를 명시적으로 선택한 익명 사용자와 유효한 학부모 초대
        IssuedInvitation issued = issueParent("영어 승계 학부모");
        String tokenHash = tokenService.hash(issued.getInvitationCode());
        MockHttpSession session = new MockHttpSession();

        MvcResult selection = mockMvc.perform(post("/language")
                        .session(session)
                        .with(csrf())
                        .param("language", "en")
                        .param("returnTo", COMPLETION_PATH))
                .andExpect(status().isSeeOther())
                .andExpect(redirectedUrl(COMPLETION_PATH))
                .andReturn();

        assertThat(languageSession.explicitSelection(selection.getRequest()))
                .contains(SupportedLanguage.ENGLISH);

        // when: 같은 세션에서 초대 검증으로 세션 ID가 교체된 후 계정 설정을 완료
        String sessionIdBeforeVerification = session.getId();
        VerifiedFlow flow = verifyInvitation(session, issued);
        assertThat(flow.session().getId()).isNotEqualTo(sessionIdBeforeVerification);

        mockMvc.perform(get(ACCOUNT_PATH).session(flow.session()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<html lang=\"en\"")))
                .andExpect(content().string(containsString("Set up login details")))
                .andExpect(content().string(not(containsString(issued.getInvitationCode()))))
                .andExpect(content().string(not(containsString(tokenHash))));

        MvcResult completion = mockMvc.perform(validAccountPost(flow)
                        .with(csrf())
                        .param("password", RAW_PASSWORD)
                        .param("passwordConfirmation", RAW_PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?invitationCompleted"))
                .andReturn();

        // then: 영어 선호가 DB에 저장되고 일회성 권한·명시 표식은 제거되며 로케일은 영어로 유지
        AppUser parent = appUserRepository.findById(issued.getParentId()).orElseThrow();
        assertThat(parent.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(parent.getPreferredLang()).isEqualTo("en");
        assertThat(invitationRepository.findAll())
                .singleElement()
                .extracting(AccountInvitation::getAcceptedAt)
                .isNotNull();
        assertThat(currentGrant(flow.session())).isNull();
        assertThat(languageSession.explicitSelection(completion.getRequest())).isEmpty();
        assertThat(languageSession.current(completion.getRequest()))
                .isEqualTo(SupportedLanguage.ENGLISH);
        assertThat(completion.getResponse().getRedirectedUrl())
                .doesNotContain(issued.getInvitationCode(), tokenHash, RAW_PASSWORD, flow.flowId());
        assertSessionDoesNotContainSecrets(
                flow.session(),
                issued.getInvitationCode(),
                tokenHash,
                RAW_PASSWORD,
                flow.flowId()
        );

        mockMvc.perform(get("/login?invitationCompleted").session(flow.session()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<html lang=\"en\"")))
                .andExpect(content().string(containsString(
                        "Your account is ready. Log in with your new login ID and password."
                )));
    }

    @Test
    void englishSelectionRemainsExplicitWhenAccountValidationFails() throws Exception {
        // given: 영어를 명시적으로 선택하고 초대 검증을 마친 익명 학부모
        IssuedInvitation issued = issueParent("영어 입력 오류 학부모");
        String tokenHash = tokenService.hash(issued.getInvitationCode());
        MockHttpSession session = new MockHttpSession();
        mockMvc.perform(post("/language")
                        .session(session)
                        .with(csrf())
                        .param("language", "en")
                        .param("returnTo", COMPLETION_PATH))
                .andExpect(status().isSeeOther());
        VerifiedFlow flow = verifyInvitation(session, issued);
        String password = "RAW-MISMATCH-PASSWORD-A";
        String confirmation = "RAW-MISMATCH-PASSWORD-B";

        // when: 서로 다른 비밀번호와 확인값을 제출해 검증에 실패
        MvcResult failure = mockMvc.perform(validAccountPost(flow)
                        .with(csrf())
                        .param("password", password)
                        .param("passwordConfirmation", confirmation))
                .andExpect(status().isOk())
                .andExpect(view().name("account/invitation/account"))
                .andExpect(content().string(containsString("<html lang=\"en\"")))
                .andExpect(content().string(containsString("Confirm password")))
                .andExpect(content().string(containsString(
                        "The password confirmation does not match."
                )))
                .andExpect(content().string(containsString(
                        "The password confirmation does not match."
                )))
                .andExpect(content().string(not(containsString(issued.getInvitationCode()))))
                .andExpect(content().string(not(containsString(tokenHash))))
                .andExpect(content().string(not(containsString(password))))
                .andExpect(content().string(not(containsString(confirmation))))
                .andReturn();

        // then: 명시적 영어 선택과 완료 권한은 유지되고 계정과 DB 선호 언어는 아직 변경되지 않음
        assertThat(languageSession.explicitSelection(failure.getRequest()))
                .contains(SupportedLanguage.ENGLISH);
        assertThat(languageSession.current(failure.getRequest()))
                .isEqualTo(SupportedLanguage.ENGLISH);
        assertThat(currentGrant(flow.session())).isNotNull();
        assertThat(currentGrant(flow.session()).getFlowId()).isEqualTo(flow.flowId());

        AppUser parent = appUserRepository.findById(issued.getParentId()).orElseThrow();
        assertThat(parent.getStatus()).isEqualTo(UserStatus.INVITED);
        assertThat(parent.getPreferredLang()).isEqualTo("ko");
        assertThat(invitationRepository.findAll())
                .singleElement()
                .extracting(AccountInvitation::getAcceptedAt)
                .isNull();
        assertModelDoesNotContainSecrets(
                failure,
                issued.getInvitationCode(),
                tokenHash,
                password,
                confirmation
        );
        assertSessionDoesNotContainSecrets(
                flow.session(),
                issued.getInvitationCode(),
                tokenHash,
                password,
                confirmation
        );
    }

    @Test
    void sixtyCharacterAsciiPasswordMatchesTheAdvertisedByteLimit() throws Exception {
        IssuedInvitation issued = issueParent("긴 비밀번호 학부모");
        VerifiedFlow flow = verifyInvitation(issued);
        String longPassword = "A".repeat(60);

        mockMvc.perform(validAccountPost(flow)
                        .with(csrf())
                        .param("password", longPassword)
                        .param("passwordConfirmation", longPassword))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?invitationCompleted"));

        AppUser parent = appUserRepository.findById(issued.getParentId()).orElseThrow();
        assertThat(parent.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(passwordEncoder.matches(longPassword, parent.getPasswordHash())).isTrue();
    }

    @Test
    void revokedInvitationCannotBeCompletedWithPreviouslyIssuedGrant() throws Exception {
        IssuedInvitation issued = issueParent("검증 후 취소 학부모");
        VerifiedFlow flow = verifyInvitation(issued);
        parentInvitationService.revokeInvitations(issued.getParentId());

        mockMvc.perform(validAccountPost(flow)
                        .with(csrf())
                        .param("password", RAW_PASSWORD)
                        .param("passwordConfirmation", RAW_PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, containsString(COMPLETION_PATH)));

        assertThat(currentGrant(flow.session())).isNull();
        assertParentIsStillInvited(issued.getParentId());
    }

    @Test
    void reissuedInvitationInvalidatesPreviouslyIssuedGrant() throws Exception {
        IssuedInvitation initial = issueParent("검증 후 재발급 학부모");
        VerifiedFlow staleFlow = verifyInvitation(initial);
        IssuedInvitation reissued = parentInvitationService.reissueInvitation(initial.getParentId());

        MvcResult result = mockMvc.perform(validAccountPost(staleFlow)
                        .with(csrf())
                        .param("password", RAW_PASSWORD)
                        .param("passwordConfirmation", RAW_PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, containsString(COMPLETION_PATH)))
                .andReturn();

        assertThat(currentGrant(staleFlow.session())).isNull();
        assertParentIsStillInvited(initial.getParentId());
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain(initial.getInvitationCode(), reissued.getInvitationCode());
    }

    @Test
    void onlyAdminCanReissueAndRawCodeIsShownInNoStorePostResponse(CapturedOutput output)
            throws Exception {
        IssuedInvitation initial = issueParent("관리자 재발급 학부모");

        mockMvc.perform(post("/admin/parents/{parentId}/invitations/reissue", initial.getParentId())
                        .with(user("coach").roles("COACH"))
                        .with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));

        MvcResult result = mockMvc.perform(
                        post("/admin/parents/{parentId}/invitations/reissue", initial.getParentId())
                                .with(user("admin").roles("ADMIN"))
                                .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(view().name("account/invitation/issued"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(not(containsString(initial.getInvitationCode()))))
                .andReturn();

        String responseBody = result.getResponse().getContentAsString();
        Matcher matcher = ISSUED_CODE.matcher(responseBody);
        assertThat(matcher.find()).isTrue();
        String reissuedCode = matcher.group(1);

        List<AccountInvitation> invitations = invitationRepository.findAll();
        assertThat(invitations).hasSize(2);
        assertThat(invitations)
                .filteredOn(invitation -> invitation.getRevokedAt() == null)
                .singleElement()
                .extracting(AccountInvitation::getTokenHash)
                .isEqualTo(tokenService.hash(reissuedCode));
        assertThat(invitations)
                .extracting(AccountInvitation::getTokenHash)
                .doesNotContain(reissuedCode);
        assertThat(output.getAll()).doesNotContain(initial.getInvitationCode(), reissuedCode);
    }

    @Test
    void childDetailReissueReturnsToTheChildAndShowsOneRawCodeOnlyOnce() throws Exception {
        // given: 초대 대기 학부모와 연결된 학생 상세에서 발급된 기존 초대
        IssuedInvitation initial = issueParent("학생 상세 재발급 학부모");
        AppUser parent = appUserRepository.findById(initial.getParentId()).orElseThrow();
        Child child = childRepository.saveAndFlush(Child.create(parent, "초대 복귀 학생"));

        // when: 관리자가 학생 ID를 안전한 복귀 문맥으로 보내 초대를 재발급
        MvcResult result = mockMvc.perform(
                        post("/admin/parents/{parentId}/invitations/reissue", parent.getId())
                                .with(user("admin").roles("ADMIN"))
                                .with(csrf())
                                .param("returnChildId", child.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(view().name("account/invitation/issued"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();

        // then: 새 원문 코드는 1회만 보이고 복귀 링크는 같은 학생 상세를 가리킴
        String responseBody = result.getResponse().getContentAsString();
        Matcher matcher = ISSUED_CODE.matcher(responseBody);
        assertThat(matcher.find()).isTrue();
        String reissuedCode = matcher.group(1);
        assertThat(matcher.find()).isFalse();
        assertThat(responseBody)
                .contains(
                        "href=\"/css/admin-app.css\"",
                        "href=\"/css/admin-child.css\"",
                        "child-result-surface",
                        "src=\"/js/account-secret-copy.js\"",
                        "data-copy-target=\".secret-code\"",
                        "data-success-ko=\"초대 코드를 복사했습니다.\"",
                        "data-success-en=\"Invitation code copied.\"",
                        "href=\"/admin/children/" + child.getId() + "\""
                )
                .doesNotContain(
                        initial.getInvitationCode(),
                        tokenService.hash(reissuedCode),
                        "다시 재발급하면 이 코드를 포함한 기존 미사용 초대는 취소됩니다."
                );
        assertThat(Pattern.compile(Pattern.quote(reissuedCode))
                .matcher(responseBody)
                .results())
                .hasSize(1);
    }

    @Test
    void invalidChildDetailReissueReturnsSafelyWithoutExposingCredentials() throws Exception {
        // given: 학생과 연결되었지만 이미 ACTIVE로 전환되어 재발급할 수 없는 학부모
        IssuedInvitation initial = issueParent("재발급 오류 학부모");
        AppUser parent = appUserRepository.findById(initial.getParentId()).orElseThrow();
        Child child = childRepository.saveAndFlush(Child.create(parent, "재발급 오류 학생"));
        parent.completeInvitation("activated.parent", "{noop}activated-password");
        appUserRepository.saveAndFlush(parent);

        // when: 관리자가 이 학부모의 초대를 학생 상세 문맥에서 재발급 요청
        MvcResult result = mockMvc.perform(
                        post("/admin/parents/{parentId}/invitations/reissue", parent.getId())
                                .with(user("admin").roles("ADMIN"))
                                .with(csrf())
                                .param("returnChildId", child.getId().toString()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/children/" + child.getId()))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();

        // then: 고정된 학생 상세 경로와 일반 오류만 남고 코드·해시·자격증명은 응답에 없음
        assertThat(result.getFlashMap().get("invitationError")).isNotNull();
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain(
                        initial.getInvitationCode(),
                        tokenService.hash(initial.getInvitationCode()),
                        "activated.parent",
                        "activated-password"
                );
        assertThat(invitationRepository.findAll()).hasSize(1);
    }

    @Test
    void nonPositiveChildReturnContextFallsBackToAdmin() throws Exception {
        // given: 초대를 재발급할 수 있는 학부모와 양수가 아닌 학생 복귀 값
        IssuedInvitation initial = issueParent("안전한 복귀 학부모");

        // when: 관리자가 0을 학생 복귀 ID로 전송해 초대를 재발급
        MvcResult result = mockMvc.perform(
                        post("/admin/parents/{parentId}/invitations/reissue", initial.getParentId())
                                .with(user("admin").roles("ADMIN"))
                                .with(csrf())
                                .param("returnChildId", "0"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();

        // then: 임의 학생 URL을 만들지 않고 관리자 홈만 복귀 링크로 제공됨
        assertThat(result.getResponse().getContentAsString())
                .contains("href=\"/admin\"")
                .doesNotContain("/admin/children/0");
    }

    @Test
    void adminManagementRequiresAuthenticationAndCsrf() throws Exception {
        IssuedInvitation issued = issueParent("관리 보안 학부모");

        mockMvc.perform(post("/admin/parents/{parentId}/invitations/revoke", issued.getParentId())
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));

        mockMvc.perform(post("/admin/parents/{parentId}/invitations/revoke", issued.getParentId())
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/admin/parents/{parentId}/invitations/reissue", issued.getParentId())
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/admin/parents/{parentId}/invitations/revoke", issued.getParentId())
                        .with(user("coach").roles("COACH"))
                        .with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));

        mockMvc.perform(post("/admin/parents/{parentId}/invitations/revoke", issued.getParentId())
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin"));

        assertThat(invitationRepository.findAll())
                .singleElement()
                .extracting(AccountInvitation::getRevokedAt)
                .isNotNull();
    }

    @Test
    void standaloneParentCreationEndpointDoesNotExist() throws Exception {
        mockMvc.perform(post("/admin/parents")
                        .with(user("admin").roles("ADMIN"))
                        .with(csrf()))
                .andExpect(status().isNotFound());
    }

    private IssuedInvitation issueParent(String name) {
        return transactionTemplate.execute(status ->
                parentInvitationService.createInvitedParentAndIssue(name, null, null)
        );
    }

    private VerifiedFlow verifyInvitation(IssuedInvitation issued) throws Exception {
        return verifyInvitation(new MockHttpSession(), issued);
    }

    private VerifiedFlow verifyInvitation(MockHttpSession session, IssuedInvitation issued)
            throws Exception {
        String tokenHash = tokenService.hash(issued.getInvitationCode());
        String sessionIdBeforeVerification = session.getId();

        MvcResult verification = mockMvc.perform(post(VERIFY_PATH)
                        .session(session)
                        .with(csrf())
                        .param("invitationCode", issued.getInvitationCode()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(ACCOUNT_PATH))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();

        assertThat(session.getId()).isNotEqualTo(sessionIdBeforeVerification);
        assertThat(verification.getResponse().getRedirectedUrl())
                .doesNotContain(issued.getInvitationCode(), tokenHash);

        InvitationCompletionGrant grant = currentGrant(session);
        assertThat(grant).isNotNull();
        assertGrantHasNoCredentialMaterial(grant, issued.getInvitationCode(), tokenHash);
        assertSessionDoesNotContainSecrets(session, issued.getInvitationCode(), tokenHash);

        MvcResult accountPage = mockMvc.perform(get(ACCOUNT_PATH).session(session))
                .andExpect(status().isOk())
                .andExpect(view().name("account/invitation/account"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(not(containsString(issued.getInvitationCode()))))
                .andExpect(content().string(not(containsString(tokenHash))))
                .andReturn();

        String flowId = extractFlowId(accountPage);
        assertThat(flowId).isEqualTo(grant.getFlowId());
        return new VerifiedFlow(session, flowId);
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
    validAccountPost(VerifiedFlow flow) {
        return post(ACCOUNT_PATH)
                .session(flow.session())
                .param("flowId", flow.flowId())
                .param("loginId", "parent.web");
    }

    private InvitationCompletionGrant currentGrant(MockHttpSession session) {
        return (InvitationCompletionGrant) session.getAttribute(
                InvitationCompletionController.INVITATION_COMPLETION_GRANT_SESSION_ATTRIBUTE
        );
    }

    private String extractFlowId(MvcResult result) throws Exception {
        String html = result.getResponse().getContentAsString();
        Matcher inputMatcher = FLOW_ID_INPUT.matcher(html);
        assertThat(inputMatcher.find()).isTrue();

        Matcher valueMatcher = VALUE_ATTRIBUTE.matcher(inputMatcher.group());
        assertThat(valueMatcher.find()).isTrue();
        return valueMatcher.group(1);
    }

    private String extractInputTag(String html, String id) {
        Pattern inputPattern = Pattern.compile(
                "<input\\b[^>]*\\bid=\\\"" + Pattern.quote(id) + "\\\"[^>]*>",
                Pattern.CASE_INSENSITIVE
        );
        Matcher matcher = inputPattern.matcher(html);
        assertThat(matcher.find()).isTrue();
        return matcher.group();
    }

    private void assertGrantHasNoCredentialMaterial(
            InvitationCompletionGrant grant,
            String rawCode,
            String tokenHash
    ) {
        assertThat(grant.toString()).doesNotContain(rawCode, tokenHash);
        assertThat(Arrays.stream(grant.getClass().getDeclaredFields())
                .filter(field -> !Modifier.isStatic(field.getModifiers()))
                .map(field -> field.getName().toLowerCase())
                .toList())
                .noneMatch(name -> name.contains("code")
                        || name.contains("token")
                        || name.contains("hash")
                        || name.contains("password"));
    }

    private void assertSessionDoesNotContainSecrets(MockHttpSession session, String... secrets) {
        Collections.list(session.getAttributeNames()).forEach(name ->
                assertThat(String.valueOf(session.getAttribute(name))).doesNotContain(secrets)
        );
    }

    private void assertModelDoesNotContainSecrets(MvcResult result, String... secrets) {
        assertThat(result.getModelAndView()).isNotNull();
        result.getModelAndView().getModel().values().forEach(value -> {
            assertThat(String.valueOf(value)).doesNotContain(secrets);
            if (value instanceof BindingResult bindingResult) {
                for (FieldError error : bindingResult.getFieldErrors()) {
                    assertThat(String.valueOf(error.getRejectedValue())).doesNotContain(secrets);
                }
            }
        });
    }

    private void assertParentIsStillInvited(Long parentId) {
        AppUser parent = appUserRepository.findById(parentId).orElseThrow();
        assertThat(parent.getStatus()).isEqualTo(UserStatus.INVITED);
        assertThat(parent.getLoginId()).isNull();
        assertThat(parent.getPasswordHash()).isNull();
    }

    private LocalDateTime utcNow() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private record VerifiedFlow(MockHttpSession session, String flowId) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class PasswordEncoderTestConfiguration {

        @Bean
        @Primary
        BlockingPasswordEncoder blockingPasswordEncoder() {
            return new BlockingPasswordEncoder();
        }
    }

    static final class BlockingPasswordEncoder implements PasswordEncoder {

        private final PasswordEncoder delegate =
                PasswordEncoderFactories.createDelegatingPasswordEncoder();
        private final AtomicBoolean blockNext = new AtomicBoolean();
        private volatile CountDownLatch encodingStarted;
        private volatile CountDownLatch releaseEncoding;

        void blockNextEncoding(
                CountDownLatch encodingStarted,
                CountDownLatch releaseEncoding
        ) {
            this.encodingStarted = encodingStarted;
            this.releaseEncoding = releaseEncoding;
            blockNext.set(true);
        }

        void reset() {
            CountDownLatch release = releaseEncoding;
            if (release != null) {
                release.countDown();
            }
            blockNext.set(false);
            encodingStarted = null;
            releaseEncoding = null;
        }

        @Override
        public String encode(CharSequence rawPassword) {
            if (blockNext.compareAndSet(true, false)) {
                CountDownLatch started = encodingStarted;
                CountDownLatch release = releaseEncoding;
                if (started == null || release == null) {
                    throw new IllegalStateException("blocking password encoder is not configured");
                }
                started.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("password encoding was not released");
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("password encoding was interrupted", exception);
                }
            }
            return delegate.encode(rawPassword);
        }

        @Override
        public boolean matches(CharSequence rawPassword, String encodedPassword) {
            return delegate.matches(rawPassword, encodedPassword);
        }

        @Override
        public boolean upgradeEncoding(String encodedPassword) {
            return delegate.upgradeEncoding(encodedPassword);
        }
    }
}
