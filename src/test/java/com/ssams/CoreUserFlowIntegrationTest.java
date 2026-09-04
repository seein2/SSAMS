package com.ssams;

import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.account.web.InvitationAccountForm;
import com.ssams.child.application.ChildRegistrationResult;
import com.ssams.child.application.MyChildSummary;
import com.ssams.child.application.ParentChildDashboard;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.child.web.admin.ChildRegistrationForm;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest
@DisplayName("핵심 사용자 흐름 통합 테스트")
class CoreUserFlowIntegrationTest {

    private static final String REGISTRATION_FORM_PATH = "/admin/children/new";
    private static final String REGISTRATION_PATH = "/admin/children";
    private static final String INVITATION_PATH = "/invitations/complete";
    private static final String ADMIN_LOGIN_ID = "core.admin";
    private static final String PARENT_LOGIN_ID = "core.parent";
    private static final String ADMIN_PASSWORD = "Admin-password-123!";
    private static final String RAW_PASSWORD = "Parent-password-123!";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AccountInvitationRepository invitationRepository;

    @Autowired
    PasswordEncoder passwordEncoder;

    @BeforeEach
    void cleanDatabase() {
        invitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @Test
    @DisplayName("ADMIN의 신규 학부모 동시 등록부터 PARENT의 다자녀 홈 조회까지 이어진다")
    void adminRegistrationToParentDashboardHappyPath() throws Exception {
        // given: 실제 자격증명으로 로그인한 ADMIN과 아직 학생이 없는 시스템
        appUserRepository.saveAndFlush(AppUser.createAdmin(
                ADMIN_LOGIN_ID,
                passwordEncoder.encode(ADMIN_PASSWORD),
                "통합 흐름 관리자"
        ));
        MvcResult adminLogin = mockMvc.perform(post("/login")
                        .with(csrf())
                        .param("loginId", ADMIN_LOGIN_ID)
                        .param("password", ADMIN_PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin"))
                .andExpect(authenticated().withUsername(ADMIN_LOGIN_ID).withRoles("ADMIN"))
                .andReturn();
        MockHttpSession adminSession = (MockHttpSession) adminLogin
                .getRequest()
                .getSession(false);
        assertThat(adminSession).isNotNull();
        RegistrationFlow firstRegistration = openRegistrationForm(adminSession);

        // when: ADMIN이 첫 자녀와 신규 대표 학부모를 같은 요청으로 등록
        MvcResult firstRegistrationResponse = mockMvc.perform(post(REGISTRATION_PATH)
                        .session(firstRegistration.session())
                        .with(csrf())
                        .param("submissionToken", firstRegistration.submissionToken())
                        .param("childName", "나은")
                        .param("childStatus", "ACTIVE")
                        .param("swimLevel", "BLUE")
                        .param("parentMode", "NEW")
                        .param("newParentName", "통합 흐름 학부모")
                        .param("newParentPhone", "010-1234-5678"))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/registered"))
                .andReturn();

        // then: INVITED 학부모·초대·첫 자녀가 연결되고 원문 초대가 한 번 표시됨
        ChildRegistrationResult firstResult = registrationResult(firstRegistrationResponse);
        String invitationCode = firstResult.getIssuedInvitation().getInvitationCode();
        assertThat(firstResult.isInvitationIssued()).isTrue();
        assertThat(firstRegistrationResponse.getResponse().getContentAsString())
                .contains(invitationCode);
        assertThat(appUserRepository.findById(firstResult.getParentId()).orElseThrow().getStatus())
                .isEqualTo(UserStatus.INVITED);
        assertThat(childRepository.findAllByParent_Id(firstResult.getParentId()))
                .singleElement()
                .satisfies(child -> {
                    assertThat(child.getId()).isEqualTo(firstResult.getChildId());
                    assertThat(child.getName()).isEqualTo("나은");
                    assertThat(child.getSwimLevel()).isEqualTo(SwimLevel.BLUE);
                });

        // when: 학부모가 전달받은 초대를 검증하고 로그인 자격증명을 직접 설정
        MockHttpSession invitationSession = new MockHttpSession();
        MvcResult verification = mockMvc.perform(post(INVITATION_PATH + "/verify")
                        .session(invitationSession)
                        .with(csrf())
                        .param("invitationCode", invitationCode))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(INVITATION_PATH + "/account"))
                .andReturn();
        MockHttpSession verifiedSession = (MockHttpSession) verification
                .getRequest()
                .getSession(false);
        assertThat(verifiedSession).isNotNull();

        MvcResult accountFormResponse = mockMvc.perform(get(INVITATION_PATH + "/account")
                        .session(verifiedSession))
                .andExpect(status().isOk())
                .andExpect(view().name("account/invitation/account"))
                .andReturn();
        InvitationAccountForm accountForm = (InvitationAccountForm) accountFormResponse
                .getModelAndView()
                .getModel()
                .get("invitationAccountForm");
        assertThat(accountForm).isNotNull();

        mockMvc.perform(post(INVITATION_PATH + "/account")
                        .session(verifiedSession)
                        .with(csrf())
                        .param("flowId", accountForm.getFlowId())
                        .param("loginId", PARENT_LOGIN_ID)
                        .param("password", RAW_PASSWORD)
                        .param("passwordConfirmation", RAW_PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?invitationCompleted"));

        // then: 학부모 계정이 ACTIVE로 전환되어 실제 로그인이 가능함
        AppUser activeParent = appUserRepository.findByLoginId(PARENT_LOGIN_ID).orElseThrow();
        assertThat(activeParent.getId()).isEqualTo(firstResult.getParentId());
        assertThat(activeParent.getStatus()).isEqualTo(UserStatus.ACTIVE);

        // when: ADMIN이 같은 ACTIVE 학부모를 대표 학부모로 둘째 자녀를 추가 등록
        RegistrationFlow secondRegistration = openRegistrationForm(adminSession);
        MvcResult secondRegistrationResponse = mockMvc.perform(post(REGISTRATION_PATH)
                        .session(secondRegistration.session())
                        .with(csrf())
                        .param("submissionToken", secondRegistration.submissionToken())
                        .param("childName", "가은")
                        .param("childStatus", "ACTIVE")
                        .param("swimLevel", "YELLOW")
                        .param("parentMode", "EXISTING")
                        .param("existingParentId", activeParent.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/registered"))
                .andReturn();

        // then: 새 학부모나 초대 없이 둘째 자녀가 같은 학부모에게 연결됨
        ChildRegistrationResult secondResult = registrationResult(secondRegistrationResponse);
        assertThat(secondResult.isInvitationIssued()).isFalse();
        assertThat(secondResult.getParentId()).isEqualTo(activeParent.getId());
        assertThat(invitationRepository.count()).isEqualTo(1);
        assertThat(childRepository.findAllByParent_Id(activeParent.getId()))
                .extracting(child -> child.getName())
                .containsExactlyInAnyOrder("가은", "나은");

        // when: PARENT가 실제 자격증명으로 로그인해 학부모 진입 경로와 두 자녀 홈을 조회
        MvcResult login = mockMvc.perform(post("/login")
                        .with(csrf())
                        .param("loginId", PARENT_LOGIN_ID)
                        .param("password", RAW_PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/parent"))
                .andExpect(authenticated().withUsername(PARENT_LOGIN_ID).withRoles("PARENT"))
                .andReturn();
        MockHttpSession parentSession = (MockHttpSession) login.getRequest().getSession(false);
        assertThat(parentSession).isNotNull();

        mockMvc.perform(get("/parent").session(parentSession))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(
                        "/parent/children/" + secondResult.getChildId()
                ));
        MvcResult firstChildDashboard = openDashboard(
                parentSession,
                firstResult.getChildId(),
                "나은"
        );
        MvcResult secondChildDashboard = openDashboard(
                parentSession,
                secondResult.getChildId(),
                "가은"
        );

        // then: selector에는 이름·ID 순 모든 자녀가 있고 각 URL의 상세가 올바르게 바뀜
        ParentChildDashboard firstDashboard = dashboard(firstChildDashboard);
        ParentChildDashboard secondDashboard = dashboard(secondChildDashboard);
        assertThat(firstDashboard.selectableChildren()).containsExactly(
                new MyChildSummary(secondResult.getChildId(), "가은", SwimLevel.YELLOW),
                new MyChildSummary(firstResult.getChildId(), "나은", SwimLevel.BLUE)
        );
        assertThat(secondDashboard.selectableChildren())
                .containsExactlyElementsOf(firstDashboard.selectableChildren());
        assertThat(firstDashboard.selectedChildName()).isEqualTo("나은");
        assertThat(secondDashboard.selectedChildName()).isEqualTo("가은");
        assertThat(firstDashboard.selectedChildSwimLevel()).isEqualTo(SwimLevel.BLUE);
        assertThat(secondDashboard.selectedChildSwimLevel()).isEqualTo(SwimLevel.YELLOW);
    }

    private RegistrationFlow openRegistrationForm(MockHttpSession adminSession) throws Exception {
        MvcResult result = mockMvc.perform(get(REGISTRATION_FORM_PATH)
                        .session(adminSession))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/register"))
                .andReturn();
        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        ChildRegistrationForm form = (ChildRegistrationForm) result
                .getModelAndView()
                .getModel()
                .get("childRegistrationForm");
        assertThat(session).isNotNull();
        assertThat(form).isNotNull();
        return new RegistrationFlow(session, form.getSubmissionToken());
    }

    private MvcResult openDashboard(
            MockHttpSession session,
            Long childId,
            String expectedName
    ) throws Exception {
        return mockMvc.perform(get("/parent/children/{childId}", childId).session(session))
                .andExpect(status().isOk())
                .andExpect(view().name("child/parent/dashboard"))
                .andExpect(content().string(containsString(expectedName)))
                .andReturn();
    }

    private static ChildRegistrationResult registrationResult(MvcResult result) {
        return (ChildRegistrationResult) result
                .getModelAndView()
                .getModel()
                .get("registrationResult");
    }

    private static ParentChildDashboard dashboard(MvcResult result) {
        return (ParentChildDashboard) result
                .getModelAndView()
                .getModel()
                .get("dashboard");
    }

    private record RegistrationFlow(MockHttpSession session, String submissionToken) {
    }
}
