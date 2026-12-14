package com.ssams.child.web.admin;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AccountInvitation;
import com.ssams.account.domain.AppUser;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.repository.ChildRepository;
import com.ssams.child.application.ChildRegistrationResult;
import com.ssams.child.application.ParentSelectionOption;
import com.ssams.account.application.InvitationTokenService;
import com.ssams.account.application.IssuedInvitation;
import com.ssams.account.application.ParentInvitationService;
import com.ssams.child.application.ParentSelectionMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.validation.BindingResult;

import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
class ChildRegistrationWebIntegrationTest {

    private static final String FORM_PATH = "/admin/children/new";
    private static final String REGISTRATION_PATH = "/admin/children";
    private static final Pattern ISSUED_CODE = Pattern.compile(
            "<code class=\"secret-code\">([A-HJ-NP-Z2-9]{6})</code>"
    );
    private static final Pattern SUBMISSION_TOKEN_INPUT = Pattern.compile(
            "<input\\b[^>]*\\bname=\"submissionToken\"[^>]*>",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern VALUE_ATTRIBUTE = Pattern.compile(
            "\\bvalue=\"([^\"]+)\"",
            Pattern.CASE_INSENSITIVE
    );

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AccountInvitationRepository invitationRepository;

    @Autowired
    ParentInvitationService parentInvitationService;

    @Autowired
    InvitationTokenService tokenService;

    @Autowired
    TransactionTemplate transactionTemplate;

    @BeforeEach
    void cleanDatabase() {
        invitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @Test
    void registrationEndpointsAreAdminOnlyAndPostRequiresCsrf() throws Exception {
        mockMvc.perform(get(FORM_PATH))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));

        mockMvc.perform(get(FORM_PATH).with(user("coach").roles("COACH")))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));

        mockMvc.perform(get(FORM_PATH).with(user("parent").roles("PARENT")))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));

        mockMvc.perform(get(FORM_PATH).with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/register"));

        mockMvc.perform(minimallyValidPost().with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));

        mockMvc.perform(minimallyValidPost()
                        .with(user("coach").roles("COACH"))
                        .with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));

        mockMvc.perform(minimallyValidPost()
                        .with(user("parent").roles("PARENT"))
                        .with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));

        mockMvc.perform(minimallyValidPost().with(admin()))
                .andExpect(status().isForbidden());

        assertThat(childRepository.count()).isZero();
        assertThat(invitationRepository.count()).isZero();
        assertThat(appUserRepository.count()).isZero();
    }

    @Test
    void formFiltersEligibleParentsAndUsesSafeDefaultsWithoutCredentialFields()
            throws Exception {
        // given: 노출 가능한 학부모와 제외해야 할 계정이 함께 저장된 상태
        AppUser activeParent = saveActiveParent(
                "eligible.active",
                "가나다 활성 학부모",
                "010-1111-1111"
        );
        AppUser invitedParent = appUserRepository.saveAndFlush(
                AppUser.createInvitedParent("라마바 초대 학부모", null, "invited@example.test")
        );
        saveSuspendedParent("hidden.suspended", "숨김 정지 학부모");
        saveWithdrawnParent("hidden.withdrawn", "숨김 탈퇴 학부모");
        appUserRepository.saveAndFlush(
                AppUser.createAdmin("hidden.admin", "{noop}admin-password", "숨김 관리자")
        );
        appUserRepository.saveAndFlush(
                AppUser.createCoach("hidden.coach", "{noop}coach-password", "숨김 강사")
        );

        // when: 관리자가 학생 등록 화면을 조회
        MvcResult result = mockMvc.perform(get(FORM_PATH).with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/register"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("가나다 활성 학부모")))
                .andExpect(content().string(containsString("라마바 초대 학부모")))
                .andExpect(content().string(not(containsString("숨김 정지 학부모"))))
                .andExpect(content().string(not(containsString("숨김 탈퇴 학부모"))))
                .andExpect(content().string(not(containsString("숨김 관리자"))))
                .andExpect(content().string(not(containsString("숨김 강사"))))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andReturn();

        // then: 적격 학부모만 표시하고 내부 계정 순번과 자격증명 입력은 노출하지 않음
        ChildRegistrationForm form = (ChildRegistrationForm) result.getModelAndView()
                .getModel()
                .get("childRegistrationForm");
        assertThat(form.getChildStatus()).isEqualTo(ChildStatus.ACTIVE);
        assertThat(form.getSwimLevel()).isEqualTo(SwimLevel.UNASSESSED);
        assertThat(form.getParentMode()).isEqualTo(ParentSelectionMode.EXISTING);
        assertThat(form.getSubmissionToken()).isNotBlank();

        @SuppressWarnings("unchecked")
        List<ParentSelectionOption> options = (List<ParentSelectionOption>) result
                .getModelAndView()
                .getModel()
                .get("eligibleParents");
        assertThat(options)
                .extracting(ParentSelectionOption::id)
                .containsExactlyInAnyOrder(activeParent.getId(), invitedParent.getId());

        String html = result.getResponse().getContentAsString();
        assertSelectedOption(html, "ACTIVE");
        assertSelectedOption(html, "UNASSESSED");
        assertThat(html)
                .doesNotContain(
                        "name=\"loginId\"",
                        "name=\"password\"",
                        "name=\"passwordConfirmation\"",
                        "name=\"birthDate\"",
                        "name=\"gender\"",
                        "name=\"healthNote\"",
                        "계정 #",
                        "Account #"
                );
    }

    @Test
    void emptyEligibleParentStateDefaultsToNewParentWithoutGuidanceCopy()
            throws Exception {
        // given: 기존 INVITED 또는 ACTIVE 학부모 계정이 없는 상태

        // when: 관리자가 학생 등록 화면을 연다
        MvcResult result = mockMvc.perform(get(FORM_PATH).with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/register"))
                .andReturn();

        // then: 새 학부모 동시 생성이 기본값이고 제거한 안내문·ARIA 참조가 남지 않음
        ChildRegistrationForm form = (ChildRegistrationForm) result.getModelAndView()
                .getModel()
                .get("childRegistrationForm");
        assertThat(form.getParentMode()).isEqualTo(ParentSelectionMode.NEW);
        assertThat(result.getResponse().getContentAsString())
                .contains("id=\"existingParentId\"")
                .doesNotContain(
                        "existingParent-help",
                        "선택 가능한 기존 학부모가 없습니다.",
                        "Only invited or active accounts"
                );
    }

    @Test
    void parentModeRadiosReferencePanelsThatAreConditionallyDisplayed() throws Exception {
        // given: 대표 학부모 지정 방식을 선택할 수 있는 관리자

        // when: 관리자가 학생 등록 화면을 조회
        MvcResult result = mockMvc.perform(get(FORM_PATH).with(admin()))
                .andExpect(status().isOk())
                .andReturn();
        String html = result.getResponse().getContentAsString();

        // then: 각 라디오는 대응 패널을 제어하고 스크립트가 두 패널의 표시 여부를 동기화함
        assertElementHasAttributes(
                html,
                "input",
                "parentModeExisting",
                "aria-controls=\"existingParentFields\""
        );
        assertElementHasAttributes(
                html,
                "input",
                "parentModeNew",
                "aria-controls=\"newParentFields\""
        );
        assertElementHasAttributes(
                html,
                "fieldset",
                "existingParentFields",
                "data-parent-mode-panel=\"EXISTING\""
        );
        assertElementHasAttributes(
                html,
                "fieldset",
                "newParentFields",
                "data-parent-mode-panel=\"NEW\""
        );
        assertThat(html)
                .contains("src=\"/js/child/registration.js\"")
                .doesNotContain("is-disabled");
    }

    @Test
    void registrationFormUsesUnifiedLayoutWithoutDescription() throws Exception {
        // given: 학생 등록 화면을 열 수 있는 관리자

        // when: 관리자가 새 학생 등록 화면을 조회
        MvcResult result = mockMvc.perform(get(FORM_PATH).with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/register"))
                .andReturn();

        // then: 제목 옆에서 목록으로 돌아갈 수 있고 하단에는 등록 버튼만 표시
        String html = result.getResponse().getContentAsString();
        assertThat(html)
                .contains(
                        "href=\"/css/admin-app.css\"",
                        "child-registration-page-content",
                        "child-registration-grid",
                        "child-registration-actions",
                        "href=\"/admin/children\"",
                        "학생 등록"
                )
                .doesNotContain(
                        "학생 정보와 대표 학부모를 한 번에 저장합니다.",
                        "학생 관리로 돌아가기",
                        "평가 전 학생은",
                        "PARENT 역할의 초대 대기 또는 활성 계정만 표시됩니다.",
                        "로그인 ID와 비밀번호는 받지 않습니다."
                );
        assertThat(html).containsSubsequence(
                "class=\"admin-title\"",
                "class=\"page-back\" href=\"/admin/children\"",
                "<h1>학생 등록</h1>",
                "class=\"button primary\" type=\"submit\">학생 등록</button>"
        ).doesNotContain(">취소</a>");
    }

    @Test
    void validationErrorsAreProgrammaticallyAssociatedWithRegistrationFields()
            throws Exception {
        // given: 새 학부모 방식에서 필수 학생 정보와 학부모 이름이 없고 이메일 형식도 잘못된 입력
        RegistrationFlow flow = openAdminForm();

        // when: 관리자가 잘못된 학생 등록 폼을 제출한다
        MvcResult result = mockMvc.perform(basePost(flow)
                        .param("childName", "")
                        .param("childStatus", "")
                        .param("swimLevel", "")
                        .param("parentMode", "NEW")
                        .param("newParentEmail", "invalid-email"))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/register"))
                .andReturn();

        // then: 상단 오류 안내와 각 오류 필드·대표 학부모 선택 그룹이 연결된다
        String html = result.getResponse().getContentAsString();
        assertElementHasAttributes(
                html,
                "form",
                "childRegistrationForm",
                "aria-describedby=\"registration-error-summary\""
        );
        assertElementHasAttributes(
                html,
                "div",
                "registration-error-summary",
                "role=\"alert\"",
                "tabindex=\"-1\""
        );
        assertElementHasAttributes(
                html,
                "input",
                "childName",
                "aria-invalid=\"true\"",
                "aria-describedby=\"childName-error\""
        );
        assertElementHasAttributes(
                html,
                "select",
                "childStatus",
                "aria-invalid=\"true\"",
                "aria-describedby=\"childStatus-error\""
        );
        assertElementHasAttributes(
                html,
                "select",
                "swimLevel",
                "aria-invalid=\"true\"",
                "aria-describedby=\"swimLevel-error\""
        );
        assertElementHasAttributes(
                html,
                "input",
                "parentModeNew",
                "aria-invalid=\"true\"",
                "aria-describedby=\"parentMode-error\""
        );
        assertElementHasAttributes(
                html,
                "input",
                "newParentEmail",
                "aria-invalid=\"true\"",
                "aria-describedby=\"newParentEmail-error\""
        );
        assertThat(html).contains(
                "id=\"registration-error-summary\" class=\"alert error\" role=\"alert\"",
                "입력 내용을 확인해 주세요. 오류가 표시된 항목을 수정한 뒤 다시 제출해 주세요.",
                "id=\"childName-error\"",
                "id=\"childStatus-error\"",
                "id=\"swimLevel-error\"",
                "id=\"parentMode-error\"",
                "id=\"newParentEmail-error\""
        ).doesNotContain("id=\"swimLevel-help\"");
    }

    @Test
    void existingParentRegistrationCreatesChildWithoutIssuingAnotherInvitation()
            throws Exception {
        // given: 초대 코드가 이미 발급된 기존 학부모와 관리자 학생 등록 흐름
        IssuedInvitation existingInvitation = transactionTemplate.execute(status ->
                parentInvitationService.createInvitedParentAndIssue(
                        "기존 초대 학부모",
                        "010-2222-2222",
                        null
                )
        );
        assertThat(existingInvitation).isNotNull();
        AppUser existingParent = appUserRepository.findById(
                existingInvitation.getParentId()
        ).orElseThrow();
        long invitationCountBefore = invitationRepository.count();
        long userCountBefore = appUserRepository.count();
        String existingHash = tokenService.hash(existingInvitation.getInvitationCode());
        RegistrationFlow flow = openAdminForm();

        // when: 기존 학부모를 선택해 새 학생을 등록
        MvcResult result = mockMvc.perform(basePost(flow)
                        .param("childName", "기존 연결 학생")
                        .param("childStatus", "INACTIVE")
                        .param("swimLevel", "BLUE")
                        .param("parentMode", "EXISTING")
                        .param("existingParentId", existingParent.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/registered"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
                .andExpect(content().string(containsString("기존 학부모 계정을 연결했으며")))
                .andExpect(content().string(not(containsString("class=\"secret-code\""))))
                .andExpect(content().string(not(containsString(
                        existingInvitation.getInvitationCode()
                ))))
                .andExpect(content().string(not(containsString(existingHash))))
                .andReturn();

        // then: 추가 초대 발급 없이 학생이 저장되고 관리 목록·생성 상세 링크가 표시됨
        ChildRegistrationResult registrationResult = (ChildRegistrationResult) result
                .getModelAndView()
                .getModel()
                .get("registrationResult");
        assertThat(result.getModelAndView().getModel()).doesNotContainKeys(
                "childRegistrationForm",
                BindingResult.MODEL_KEY_PREFIX + "childRegistrationForm"
        );
        assertThat(registrationResult.isInvitationIssued()).isFalse();
        assertThat(registrationResult.getParentId()).isEqualTo(existingParent.getId());
        assertThat(result.getResponse().getContentAsString())
                .contains(
                        "href=\"/css/admin-app.css\"",
                        "href=\"/css/admin-child.css\"",
                        "child-result-surface",
                        "href=\"/admin/children\"",
                        "href=\"/admin/children/" + registrationResult.getChildId() + "\""
                );
        assertThat(appUserRepository.count()).isEqualTo(userCountBefore);
        assertThat(invitationRepository.count()).isEqualTo(invitationCountBefore);
        assertThat(childRepository.findAllByParent_Id(existingParent.getId()))
                .singleElement()
                .satisfies(child -> {
                    assertThat(child.getName()).isEqualTo("기존 연결 학생");
                    assertThat(child.getStatus()).isEqualTo(ChildStatus.INACTIVE);
                    assertThat(child.getSwimLevel()).isEqualTo(SwimLevel.BLUE);
                });
        assertSessionDoesNotContain(
                flow.session(),
                existingInvitation.getInvitationCode(),
                existingHash
        );
    }

    @Test
    void newParentRegistrationShowsRawCodeOnlyInNoStoreResponseAndRejectsRefresh(
            CapturedOutput output
    ) throws Exception {
        // given: 관리자가 신규 학부모와 학생을 등록할 폼과 제출 토큰
        RegistrationFlow flow = openAdminForm();

        // when: 신규 학부모 정보를 포함하여 학생 등록 요청
        MvcResult result = mockMvc.perform(basePost(flow)
                        .param("childName", "  신규 연결 학생  ")
                        .param("childStatus", "ACTIVE")
                        .param("swimLevel", "UNASSESSED")
                        .param("parentMode", "NEW")
                        .param("newParentName", "  신규 초대 학부모  ")
                        .param("newParentPhone", " 010-3333-3333 ")
                        .param("newParentEmail", "parent.new@example.test"))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/registered"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
                .andReturn();

        // then: 초대 코드와 복사 안내는 응답에만 표시되고 같은 요청의 재전송은 거부됨
        String responseBody = result.getResponse().getContentAsString();
        Matcher codeMatcher = ISSUED_CODE.matcher(responseBody);
        assertThat(codeMatcher.find()).isTrue();
        String rawCode = codeMatcher.group(1);
        assertThat(codeMatcher.find()).isFalse();
        String tokenHash = tokenService.hash(rawCode);

        ChildRegistrationResult registrationResult = (ChildRegistrationResult) result
                .getModelAndView()
                .getModel()
                .get("registrationResult");
        assertThat(result.getModelAndView().getModel()).doesNotContainKeys(
                "childRegistrationForm",
                BindingResult.MODEL_KEY_PREFIX + "childRegistrationForm"
        );
        assertThat(registrationResult.isInvitationIssued()).isTrue();
        assertThat(registrationResult.getIssuedInvitation().getInvitationCode())
                .isEqualTo(rawCode);
        assertThat(registrationResult.toString()).doesNotContain(rawCode, tokenHash);
        assertThat(registrationResult.getIssuedInvitation().toString())
                .doesNotContain(rawCode, tokenHash);

        assertThat(result.getResponse().getRedirectedUrl()).isNull();
        assertThat(responseBody)
                .contains(rawCode,
                        "src=\"/js/account-secret-copy.js\"",
                        "data-copy-target=\".secret-code\"",
                        "data-success-ko=\"초대 코드를 복사했습니다.\"",
                        "data-success-en=\"Invitation code copied.\"")
                .doesNotContain(tokenHash, flow.submissionToken());
        assertThat(Pattern.compile(Pattern.quote(rawCode)).matcher(responseBody).results().count())
                .isEqualTo(1);
        assertThat(rawCode).isNotEqualTo(flow.submissionToken());

        AccountInvitation invitation = invitationRepository.findAll().getFirst();
        assertThat(invitation.getTokenHash())
                .matches("[0-9a-f]{64}")
                .isEqualTo(tokenHash)
                .isNotEqualTo(rawCode)
                .isNotEqualTo(tokenService.hash(flow.submissionToken()));

        AppUser createdParent = appUserRepository.findAll().getFirst();
        assertThat(createdParent.getRole()).isEqualTo(UserRole.PARENT);
        assertThat(createdParent.getStatus()).isEqualTo(UserStatus.INVITED);
        assertThat(createdParent.getName()).isEqualTo("신규 초대 학부모");
        assertThat(createdParent.getPhone()).isEqualTo("010-3333-3333");
        assertThat(createdParent.getEmail()).isEqualTo("parent.new@example.test");
        assertThat(createdParent.getLoginId()).isNull();
        assertThat(createdParent.getPasswordHash()).isNull();

        assertThat(childRepository.findAllByParent_Id(createdParent.getId()))
                .singleElement()
                .satisfies(child -> {
                    assertThat(child.getName()).isEqualTo("신규 연결 학생");
                    assertThat(child.getStatus()).isEqualTo(ChildStatus.ACTIVE);
                    assertThat(child.getSwimLevel()).isEqualTo(SwimLevel.UNASSESSED);
                });
        assertThat(appUserRepository.findAll()).allSatisfy(user ->
                assertThat(user.toString()).doesNotContain(rawCode, tokenHash)
        );
        assertThat(childRepository.findAll()).allSatisfy(child ->
                assertThat(child.toString()).doesNotContain(rawCode, tokenHash)
        );
        assertSessionDoesNotContain(
                flow.session(),
                rawCode,
                tokenHash,
                flow.submissionToken()
        );
        assertThat(output.getAll()).doesNotContain(rawCode, tokenHash);

        MvcResult duplicate = mockMvc.perform(basePost(flow)
                        .param("childName", "  신규 연결 학생  ")
                        .param("childStatus", "ACTIVE")
                        .param("swimLevel", "UNASSESSED")
                        .param("parentMode", "NEW")
                        .param("newParentName", "  신규 초대 학부모  ")
                        .param("newParentPhone", " 010-3333-3333 ")
                        .param("newParentEmail", "parent.new@example.test"))
                .andExpect(status().isConflict())
                .andExpect(view().name("child/admin/stale"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("이미 처리했거나 만료된 등록 요청입니다.")))
                .andExpect(content().string(not(containsString(rawCode))))
                .andExpect(content().string(not(containsString(tokenHash))))
                .andExpect(content().string(not(containsString("name=\"submissionToken\""))))
                .andReturn();

        assertThat(childRepository.count()).isEqualTo(1);
        assertThat(appUserRepository.count()).isEqualTo(1);
        assertThat(invitationRepository.count()).isEqualTo(1);
        assertThat(duplicate.getModelAndView().getModel()).doesNotContainKeys(
                "childRegistrationForm",
                BindingResult.MODEL_KEY_PREFIX + "childRegistrationForm"
        );
        assertSessionDoesNotContain(
                flow.session(),
                rawCode,
                tokenHash,
                flow.submissionToken()
        );
        assertThat(output.getAll()).doesNotContain(rawCode, tokenHash);
    }

    @Test
    void exclusiveParentSelectionRejectsBothAndNeitherWithoutWrites() throws Exception {
        AppUser eligibleParent = appUserRepository.saveAndFlush(
                AppUser.createInvitedParent("배타성 기존 학부모", null, null)
        );
        long userCountBefore = appUserRepository.count();

        RegistrationFlow bothFlow = openAdminForm();
        mockMvc.perform(basePost(bothFlow)
                        .param("childName", "배타성 학생")
                        .param("childStatus", "ACTIVE")
                        .param("swimLevel", "WHITE")
                        .param("parentMode", "EXISTING")
                        .param("existingParentId", eligibleParent.getId().toString())
                        .param("newParentName", "동시 입력 학부모"))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/register"))
                .andExpect(content().string(containsString(
                        "기존 학부모 선택과 새 학부모 입력 중 한 가지만 완료해 주세요."
                )));

        RegistrationFlow neitherFlow = openAdminForm();
        mockMvc.perform(basePost(neitherFlow)
                        .param("childName", "배타성 학생")
                        .param("childStatus", "ACTIVE")
                        .param("swimLevel", "WHITE")
                        .param("parentMode", "NEW"))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/register"))
                .andExpect(content().string(containsString(
                        "기존 학부모 선택과 새 학부모 입력 중 한 가지만 완료해 주세요."
                )));

        assertThat(childRepository.count()).isZero();
        assertThat(invitationRepository.count()).isZero();
        assertThat(appUserRepository.count()).isEqualTo(userCountBefore);
    }

    @Test
    void tamperedSubmissionTokenIsRejectedBeforeAnyWrite() throws Exception {
        // given: 관리자 등록 폼에서 발급된 제출 토큰을 변조한 요청
        RegistrationFlow flow = openAdminForm();
        String tamperedToken = tamper(flow.submissionToken());

        // when: 유효한 학생·학부모 값과 변조 토큰을 함께 제출
        MvcResult result = mockMvc.perform(basePost(flow, tamperedToken)
                        .param("childName", "토큰 변조 학생")
                        .param("childStatus", "ACTIVE")
                        .param("swimLevel", "YELLOW")
                        .param("parentMode", "NEW")
                        .param("newParentName", "토큰 변조 학부모"))
                .andExpect(status().isConflict())
                .andExpect(view().name("child/admin/stale"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString(
                        "이미 처리했거나 만료된 등록 요청입니다."
                )))
                .andExpect(content().string(not(containsString("name=\"submissionToken\""))))
                .andReturn();

        // then: 저장 없이 통일된 stale 화면을 표시하고 불필요한 안내문은 렌더링하지 않음
        assertThat(result.getResponse().getContentAsString())
                .contains(
                        "href=\"/css/admin-app.css\"",
                        "href=\"/css/admin-child.css\"",
                        "child-result-surface",
                        "href=\"/admin/children\""
                )
                .doesNotContain(
                        "중복 등록을 방지하기 위해 이전 입력은 다시 제출할 수 없습니다.",
                        "class=\"button secondary\" href=\"/admin\""
                );
        assertThat(childRepository.count()).isZero();
        assertThat(invitationRepository.count()).isZero();
        assertThat(appUserRepository.count()).isZero();
    }

    @Test
    void ineligibleOrUnknownParentIdsAreRejectedAtSubmissionWithoutWrites()
            throws Exception {
        AppUser adminAccount = appUserRepository.saveAndFlush(
                AppUser.createAdmin("target.admin", "{noop}admin-password", "지정 불가 관리자")
        );
        AppUser coachAccount = appUserRepository.saveAndFlush(
                AppUser.createCoach("target.coach", "{noop}coach-password", "지정 불가 강사")
        );
        AppUser suspendedParent = saveSuspendedParent(
                "target.suspended",
                "지정 불가 정지 학부모"
        );
        AppUser withdrawnParent = saveWithdrawnParent(
                "target.withdrawn",
                "지정 불가 탈퇴 학부모"
        );
        long userCountBefore = appUserRepository.count();

        for (Long parentId : List.of(
                adminAccount.getId(),
                coachAccount.getId(),
                suspendedParent.getId(),
                withdrawnParent.getId(),
                Long.MAX_VALUE
        )) {
            RegistrationFlow flow = openAdminForm();
            mockMvc.perform(basePost(flow)
                            .param("childName", "ID 변조 학생")
                            .param("childStatus", "ACTIVE")
                            .param("swimLevel", "RED")
                            .param("parentMode", "EXISTING")
                            .param("existingParentId", parentId.toString()))
                    .andExpect(status().isOk())
                    .andExpect(view().name("child/admin/register"))
                    .andExpect(content().string(containsString(
                            "선택한 대표 학부모를 사용할 수 없습니다."
                    )));

            assertThat(childRepository.count()).as("parentId=%s", parentId).isZero();
            assertThat(invitationRepository.count()).as("parentId=%s", parentId).isZero();
            assertThat(appUserRepository.count())
                    .as("parentId=%s", parentId)
                    .isEqualTo(userCountBefore);
        }
    }

    @Test
    void parentBecomingIneligibleAfterFormOpenIsRejectedAtSaveTime() throws Exception {
        AppUser parent = saveActiveParent(
                "state.changed.parent",
                "상태 변경 학부모",
                "010-4444-4444"
        );
        RegistrationFlow flow = openAdminForm();

        parent.suspend();
        appUserRepository.saveAndFlush(parent);

        mockMvc.perform(basePost(flow)
                        .param("childName", "상태 재검증 학생")
                        .param("childStatus", "ACTIVE")
                        .param("swimLevel", "BLACK")
                        .param("parentMode", "EXISTING")
                        .param("existingParentId", parent.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/register"))
                .andExpect(content().string(containsString(
                        "선택한 대표 학부모를 사용할 수 없습니다."
                )));

        assertThat(childRepository.count()).isZero();
        assertThat(invitationRepository.count()).isZero();
        assertThat(appUserRepository.findById(parent.getId()).orElseThrow().getStatus())
                .isEqualTo(UserStatus.SUSPENDED);
    }

    private RegistrationFlow openAdminForm() throws Exception {
        MvcResult result = mockMvc.perform(get(FORM_PATH).with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/register"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();
        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        assertThat(session).isNotNull();
        return new RegistrationFlow(session, extractSubmissionToken(result));
    }

    private MockHttpServletRequestBuilder basePost(RegistrationFlow flow) {
        return basePost(flow, flow.submissionToken());
    }

    private MockHttpServletRequestBuilder basePost(
            RegistrationFlow flow,
            String submissionToken
    ) {
        return post(REGISTRATION_PATH)
                .session(flow.session())
                .with(admin())
                .with(csrf())
                .param("submissionToken", submissionToken);
    }

    private MockHttpServletRequestBuilder minimallyValidPost() {
        return post(REGISTRATION_PATH)
                .param("submissionToken", "security-check-submission-token")
                .param("childName", "보안 경계 학생")
                .param("childStatus", "ACTIVE")
                .param("swimLevel", "UNASSESSED")
                .param("parentMode", "NEW")
                .param("newParentName", "보안 경계 학부모");
    }

    private AppUser saveActiveParent(String loginId, String name, String phone) {
        AppUser parent = AppUser.createInvitedParent(name, phone, null);
        parent.completeInvitation(loginId, "{noop}parent-password");
        return appUserRepository.saveAndFlush(parent);
    }

    private AppUser saveSuspendedParent(String loginId, String name) {
        AppUser parent = AppUser.createInvitedParent(name, null, null);
        parent.completeInvitation(loginId, "{noop}parent-password");
        parent.suspend();
        return appUserRepository.saveAndFlush(parent);
    }

    private AppUser saveWithdrawnParent(String loginId, String name) {
        AppUser parent = AppUser.createInvitedParent(name, null, null);
        parent.completeInvitation(loginId, "{noop}parent-password");
        parent.withdraw();
        return appUserRepository.saveAndFlush(parent);
    }

    private String extractSubmissionToken(MvcResult result) throws Exception {
        String html = result.getResponse().getContentAsString();
        Matcher inputMatcher = SUBMISSION_TOKEN_INPUT.matcher(html);
        assertThat(inputMatcher.find()).isTrue();

        Matcher valueMatcher = VALUE_ATTRIBUTE.matcher(inputMatcher.group());
        assertThat(valueMatcher.find()).isTrue();
        return valueMatcher.group(1);
    }

    private void assertSessionDoesNotContain(MockHttpSession session, String... values) {
        Collections.list(session.getAttributeNames()).forEach(name ->
                assertThat(String.valueOf(session.getAttribute(name))).doesNotContain(values)
        );
    }

    private void assertSelectedOption(String html, String value) {
        Pattern selectedOption = Pattern.compile(
                "<option\\b(?=[^>]*\\bvalue=\"" + Pattern.quote(value)
                        + "\")(?=[^>]*\\bselected(?:=\"selected\")?)[^>]*>",
                Pattern.CASE_INSENSITIVE
        );
        assertThat(selectedOption.matcher(html).find())
                .as("selected option %s", value)
                .isTrue();
    }

    private void assertElementHasAttributes(
            String html,
            String tag,
            String id,
            String... attributes
    ) {
        StringBuilder expression = new StringBuilder("<")
                .append(Pattern.quote(tag))
                .append("\\b(?=[^>]*\\bid=\"")
                .append(Pattern.quote(id))
                .append("\")");
        for (String attribute : attributes) {
            expression.append("(?=[^>]*")
                    .append(Pattern.quote(attribute))
                    .append(")");
        }
        expression.append("[^>]*>");

        assertThat(Pattern.compile(expression.toString(), Pattern.CASE_INSENSITIVE)
                .matcher(html)
                .find())
                .as("%s#%s has attributes %s", tag, id, List.of(attributes))
                .isTrue();
    }

    private String tamper(String token) {
        char replacement = token.charAt(0) == 'A' ? 'B' : 'A';
        return replacement + token.substring(1);
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("ADMIN");
    }

    private record RegistrationFlow(MockHttpSession session, String submissionToken) {
    }
}
