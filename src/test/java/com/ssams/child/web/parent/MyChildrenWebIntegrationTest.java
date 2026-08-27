package com.ssams.child.web.parent;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.application.MyChildSummary;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;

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

@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest
@DisplayName("학부모 본인 자녀 목록 통합 테스트")
class MyChildrenWebIntegrationTest {

    private static final String MY_CHILDREN_PATH = "/parent/children";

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
    @DisplayName("익명 사용자는 내 자녀 목록 대신 로그인 화면으로 이동한다")
    void anonymousUserIsRedirectedToLogin() throws Exception {
        // given: 로그인하지 않은 익명 사용자

        // when: 학부모의 내 자녀 목록을 요청
        // then: 자녀 정보를 반환하지 않고 로그인 화면으로 이동함
        mockMvc.perform(get(MY_CHILDREN_PATH))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
    }

    @Test
    @DisplayName("학부모 홈에서 내 자녀 목록으로 이동할 수 있다")
    void parentHomeLinksToMyChildren() throws Exception {
        // given: 로그인 가능한 ACTIVE 학부모
        AppUser parent = saveActiveParent("navigation.parent", "내비게이션 학부모");

        // when: 학부모 홈을 요청
        // then: 내 자녀 목록으로 이동하는 명시적인 링크가 표시됨
        mockMvc.perform(get("/parent").with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("내 자녀 보기")))
                .andExpect(content().string(containsString("href=\"/parent/children\"")));
    }

    @ParameterizedTest(name = "{0} 역할은 학부모 자녀 목록에 접근할 수 없다")
    @ValueSource(strings = {"ADMIN", "COACH"})
    @DisplayName("학부모가 아닌 인증 사용자는 내 자녀 목록에 접근할 수 없다")
    void nonParentUserCannotAccessMyChildren(String role) throws Exception {
        // given: 학부모가 아닌 인증 사용자 역할

        // when: 해당 역할로 학부모의 내 자녀 목록을 요청
        // then: 역할 경계를 넘어가지 못하고 403 접근 거부 화면이 반환됨
        mockMvc.perform(get(MY_CHILDREN_PATH).with(user(role.toLowerCase()).roles(role)))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
    }

    @Test
    @DisplayName("학부모는 요청한 parentId와 무관하게 본인 자녀만 조회한다")
    void parentSeesOnlyOwnChildrenEvenWhenAnotherParentIdIsRequested() throws Exception {
        // given: 두 학부모와 각 대표 학부모에게 직접 연결된 자녀들
        AppUser currentParent = saveActiveParent("current.parent", "현재 학부모");
        AppUser otherParent = saveActiveParent("other.parent", "다른 학부모");
        childRepository.saveAndFlush(
                Child.create(currentParent, "가은", null, SwimLevel.BLUE)
        );
        childRepository.saveAndFlush(
                Child.create(
                        currentParent,
                        "나은",
                        ChildStatus.INACTIVE,
                        SwimLevel.UNASSESSED
                )
        );
        childRepository.saveAndFlush(
                Child.create(otherParent, "노출되면 안 되는 학생", null, SwimLevel.RED)
        );

        // when: 현재 학부모가 다른 학부모 ID를 쿼리 파라미터로 붙여 목록을 요청
        MvcResult result = mockMvc.perform(get(MY_CHILDREN_PATH)
                        .queryParam("parentId", otherParent.getId().toString())
                        .with(user(SsamsPrincipal.from(currentParent))))
                .andExpect(status().isOk())
                .andExpect(view().name("child/parent/list"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("가은")))
                .andExpect(content().string(containsString("나은")))
                .andExpect(content().string(containsString("파란색")))
                .andExpect(content().string(containsString("미정")))
                .andReturn();

        // then: 모델과 HTML에는 현재 학부모의 자녀 이름·수영 단계만 포함됨
        @SuppressWarnings("unchecked")
        List<MyChildSummary> children = (List<MyChildSummary>) result.getModelAndView()
                .getModel()
                .get("children");
        assertThat(children).containsExactly(
                new MyChildSummary("가은", SwimLevel.BLUE),
                new MyChildSummary("나은", SwimLevel.UNASSESSED)
        );
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain(
                        "노출되면 안 되는 학생",
                        otherParent.getName()
                );
        assertThat(children.getFirst().toString())
                .contains("name=[REDACTED]")
                .doesNotContain("가은");
    }

    @Test
    @DisplayName("자녀가 없는 학부모에게 이해 가능한 빈 상태를 표시한다")
    void parentWithoutChildrenSeesEmptyState() throws Exception {
        // given: 대표 학부모로 연결된 자녀가 없는 ACTIVE 학부모
        AppUser parentWithoutChildren = saveActiveParent("empty.parent", "빈 목록 학부모");

        // when: 해당 학부모가 내 자녀 목록을 요청
        MvcResult result = mockMvc.perform(get(MY_CHILDREN_PATH)
                        .with(user(SsamsPrincipal.from(parentWithoutChildren))))
                .andExpect(status().isOk())
                .andExpect(view().name("child/parent/list"))
                .andExpect(content().string(containsString("등록된 자녀가 없습니다")))
                .andExpect(content().string(containsString("센터 관리자에게 문의")))
                .andReturn();

        // then: 빈 목록이 모델에 전달되고 실제 자녀 목록 요소는 렌더링되지 않음
        assertThat(result.getModelAndView().getModel().get("children"))
                .isEqualTo(List.of());
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain("<ul class=\"child-list\"");
    }

    @Test
    @DisplayName("로그인 후 정지된 학부모의 기존 세션으로는 자녀를 조회할 수 없다")
    void suspendedParentCannotUseExistingSessionToReadChildren() throws Exception {
        // given: 로그인 principal 발급 후 DB에서 SUSPENDED로 변경된 학부모와 자녀
        AppUser suspendedParent = saveActiveParent("suspended.parent", "정지 학부모");
        childRepository.saveAndFlush(
                Child.create(suspendedParent, "보호할 학생", null, SwimLevel.YELLOW)
        );
        SsamsPrincipal existingPrincipal = SsamsPrincipal.from(suspendedParent);
        suspendedParent.suspend();
        appUserRepository.saveAndFlush(suspendedParent);

        // when: 로그인 당시의 기존 principal로 내 자녀 목록을 요청
        MvcResult result = mockMvc.perform(get(MY_CHILDREN_PATH)
                        .with(user(existingPrincipal)))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"))
                .andReturn();

        // then: 현재 DB 계정 상태로 접근이 거부되고 자녀 개인정보는 노출되지 않음
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain("보호할 학생");
    }

    @Test
    @DisplayName("자녀 이름은 HTML로 실행되지 않도록 이스케이프한다")
    void childNameIsHtmlEscaped() throws Exception {
        // given: HTML 태그 형태의 문자열이 이름에 포함된 본인 자녀
        AppUser parent = saveActiveParent("escaped.parent", "이스케이프 학부모");
        childRepository.saveAndFlush(
                Child.create(parent, "<script>alert('xss')</script>", null, SwimLevel.WHITE)
        );

        // when: 학부모가 내 자녀 목록을 요청
        MvcResult result = mockMvc.perform(get(MY_CHILDREN_PATH)
                        .with(user(SsamsPrincipal.from(parent))))
                .andExpect(status().isOk())
                .andReturn();

        // then: 자녀 이름은 텍스트로만 표시되고 실행 가능한 script 태그는 없음
        assertThat(result.getResponse().getContentAsString())
                .contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;")
                .doesNotContain("<script>alert('xss')</script>");
    }

    private AppUser saveActiveParent(String loginId, String name) {
        AppUser parent = AppUser.createInvitedParent(name, null, null);
        parent.completeInvitation(loginId, "{noop}parent-password");
        return appUserRepository.saveAndFlush(parent);
    }
}
