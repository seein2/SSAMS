package com.ssams.member;

import com.ssams.TestcontainersConfiguration;
import com.ssams.member.domain.AccountInvitation;
import com.ssams.member.domain.AppUser;
import com.ssams.member.domain.UserStatus;
import com.ssams.member.repository.AccountInvitationRepository;
import com.ssams.member.repository.AppUserRepository;
import com.ssams.member.repository.ChildRepository;
import com.ssams.member.service.InvitationTokenService;
import com.ssams.member.service.IssuedInvitation;
import com.ssams.member.service.ParentInvitationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.validation.BindingResult;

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

@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest
class InvitationWebIntegrationTest {

    private static final Pattern ISSUED_CODE = Pattern.compile(
            "<code class=\"secret-code\">([A-Za-z0-9_-]{43})</code>"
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
    PasswordEncoder passwordEncoder;

    @BeforeEach
    void cleanDatabase() {
        invitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @Test
    void anonymousUserCanOpenCompletionFormAndFormKeepsCsrfProtection() throws Exception {
        mockMvc.perform(get("/invitations/complete"))
                .andExpect(status().isOk())
                .andExpect(view().name("member/invitation/complete"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("name=\"_csrf\"")));

        mockMvc.perform(post("/invitations/complete")
                        .param("invitationCode", "A".repeat(43))
                        .param("loginId", "parent-web")
                        .param("password", "Parent-password-123!")
                        .param("passwordConfirmation", "Parent-password-123!")
                        .param("preferredLanguage", "ko"))
                .andExpect(status().isForbidden());
    }

    @Test
    void invalidInvitationUsesGenericErrorAndDoesNotEchoSecrets() throws Exception {
        String unknownCode = "A".repeat(43);
        String rawPassword = "Parent-password-123!";

        mockMvc.perform(post("/invitations/complete")
                        .with(csrf())
                        .param("invitationCode", unknownCode)
                        .param("loginId", "parent-web")
                        .param("password", rawPassword)
                        .param("passwordConfirmation", rawPassword)
                        .param("preferredLanguage", "ko"))
                .andExpect(status().isOk())
                .andExpect(view().name("member/invitation/complete"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("초대를 완료할 수 없습니다.")))
                .andExpect(content().string(not(containsString(unknownCode))))
                .andExpect(content().string(not(containsString(rawPassword))));
    }

    @Test
    void validationErrorsRemoveSensitiveRejectedValuesFromResponseModel() throws Exception {
        String invalidCode = "S".repeat(129);
        String invalidPassword = "short";

        MvcResult result = mockMvc.perform(post("/invitations/complete")
                        .with(csrf())
                        .param("invitationCode", invalidCode)
                        .param("loginId", "parent-web")
                        .param("password", invalidPassword)
                        .param("passwordConfirmation", invalidPassword)
                        .param("preferredLanguage", "ko"))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString(invalidCode))))
                .andExpect(content().string(not(containsString(invalidPassword))))
                .andReturn();

        BindingResult bindingResult = (BindingResult) result.getModelAndView()
                .getModel()
                .get(BindingResult.MODEL_KEY_PREFIX + "invitationCompletionForm");
        assertThat(bindingResult).isNotNull();
        assertThat(bindingResult.getFieldErrors())
                .allSatisfy(error -> assertThat(error.getRejectedValue()).isNull());
    }

    @Test
    void validInvitationActivatesParentAndRedirectsWithoutSecret() throws Exception {
        IssuedInvitation issued = parentInvitationService.createInvitedParentAndIssue(
                "웹 학부모", null, "parent@example.com"
        );
        String rawPassword = "Parent-password-123!";

        MvcResult result = mockMvc.perform(post("/invitations/complete")
                        .with(csrf())
                        .param("invitationCode", issued.getInvitationCode())
                        .param("loginId", "parent.web")
                        .param("password", rawPassword)
                        .param("passwordConfirmation", rawPassword)
                        .param("preferredLanguage", "en"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?invitationCompleted"))
                .andReturn();

        AppUser parent = appUserRepository.findById(issued.getParentId()).orElseThrow();
        assertThat(parent.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(parent.getLoginId()).isEqualTo("parent.web");
        assertThat(parent.getPreferredLang()).isEqualTo("en");
        assertThat(passwordEncoder.matches(rawPassword, parent.getPasswordHash())).isTrue();
        assertThat(result.getResponse().getRedirectedUrl())
                .doesNotContain(issued.getInvitationCode());
    }

    @Test
    void onlyAdminCanReissueAndRawCodeIsShownInNoStorePostResponse() throws Exception {
        IssuedInvitation initial = parentInvitationService.createInvitedParentAndIssue(
                "재발급 학부모", null, null
        );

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
                .andExpect(view().name("member/invitation/issued"))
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
    }

    @Test
    void adminManagementRequiresAuthenticationAndCsrf() throws Exception {
        IssuedInvitation issued = parentInvitationService.createInvitedParentAndIssue(
                "보안 학부모", null, null
        );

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
}
