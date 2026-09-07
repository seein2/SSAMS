package com.ssams.content.web.parent;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.content.domain.Notice;
import com.ssams.content.repository.NoticeRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;
import java.util.regex.Pattern;

import static com.ssams.content.domain.Notice.Audience.ALL;
import static com.ssams.content.domain.Notice.Audience.SELECTED_CHILDREN;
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
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@DisplayName("학부모 공지 웹 통합 테스트")
class ParentNoticeWebIntegrationTest {

    private static final Pattern CSRF_VALUE = Pattern.compile(
            "(?<=name=\"_csrf\" value=\")[^\"]+"
    );

    @Autowired
    MockMvc mockMvc;

    @Autowired
    NoticeRepository noticeRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    AccountInvitationRepository invitationRepository;

    @BeforeEach
    void cleanDatabaseBeforeTest() {
        cleanDatabase();
    }

    @AfterEach
    void cleanDatabaseAfterTest() {
        cleanDatabase();
    }

    @Test
    @DisplayName("자녀별 공지는 해당 학부모만 조회하며 성공·거부 응답을 저장하지 않는다")
    void childNoticesRequireParentRoleAndUseNoStore() throws Exception {
        // given: ACTIVE 학부모와 본인 자녀, 그 자녀에게 보이는 전체 공지
        AppUser parent = saveActiveParent("notice-role-parent", "권한 학부모");
        Child child = saveChild(parent, "권한 학생", ChildStatus.ACTIVE);
        Notice notice = publish("권한 공지", null, ALL);
        String listPath = noticeListPath(child);

        // when: 익명·ADMIN·COACH·현재 학부모가 목록을 요청하고 학부모가 상세도 요청
        // then: 학부모의 no-store 목록·상세만 허용되고 나머지는 로그인 또는 403으로 종료
        mockMvc.perform(get(listPath))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
        mockMvc.perform(get(listPath).with(user("admin").roles("ADMIN")))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        mockMvc.perform(get(listPath).with(user("coach").roles("COACH")))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
        mockMvc.perform(get(listPath).with(parent(parent)))
                .andExpect(status().isOk())
                .andExpect(view().name("content/parent/list"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(content().string(containsString("권한 공지")));
        mockMvc.perform(get(listPath + "/{noticeId}", notice.getId()).with(parent(parent)))
                .andExpect(status().isOk())
                .andExpect(view().name("content/parent/detail"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"));
    }

    @Test
    @DisplayName("제목만 있는 공지의 상세는 자녀 선택과 빈 본문 영역을 생략한다")
    void titleOnlyNoticeForSingleChildOmitsSelectorControlsAndBodySection() throws Exception {
        // given: ACTIVE 학부모의 유일한 자녀와 본문 없이 제목만 있는 전체 공지
        AppUser parent = saveActiveParent("notice-single-parent", "단일 자녀 학부모");
        Child child = saveChild(parent, "단일 자녀 학생", ChildStatus.ACTIVE);
        Notice notice = publish("제목만 있는 공지", null, ALL);

        // when: 학부모가 해당 자녀의 공지 목록과 제목만 있는 공지 상세를 조회
        MvcResult listResult = mockMvc.perform(get(noticeListPath(child)).with(parent(parent)))
                .andExpect(status().isOk())
                .andReturn();
        MvcResult detailResult = mockMvc.perform(
                        get(noticeListPath(child) + "/{noticeId}", notice.getId()).with(parent(parent)))
                .andExpect(status().isOk())
                .andReturn();

        // then: 목록은 자녀 이름만 정적으로 표시하고 상세는 자녀 선택과 빈 본문 영역을 만들지 않음
        assertThat(listResult.getResponse().getContentAsString())
                .contains("class=\"child-selector child-selector-current\"", ">단일 자녀 학생</p>")
                .doesNotContain("class=\"child-selector-list\"", "class=\"selector-label\"");
        assertThat(detailResult.getResponse().getContentAsString())
                .contains("제목만 있는 공지")
                .doesNotContain(
                        "class=\"child-selector",
                        "aria-label=\"자녀 선택\"",
                        "class=\"parent-notice-eyebrow\"",
                        "class=\"parent-notice-body\"",
                        "추가 내용이 없습니다."
                );
    }

    @Test
    @DisplayName("학부모는 현재 자녀의 전체·선택 공지만 보고 자녀를 바꿔 같은 공지 섹션으로 이동한다")
    void parentSeesOnlyCurrentChildAudienceAndCanSwitchChildren() throws Exception {
        // given: ACTIVE·INACTIVE인 본인 자녀와 타인 자녀 및 서로 다른 공개 대상 공지
        AppUser parent = saveActiveParent("notice-view-parent", "조회 학부모");
        Child current = saveChild(parent, "가 현재 학생", ChildStatus.ACTIVE);
        Child sibling = saveChild(parent, "나 비활성 학생", ChildStatus.INACTIVE);
        AppUser foreignParent = saveActiveParent("notice-foreign-parent", "외부 학부모");
        Child foreign = saveChild(foreignParent, "외부 비공개 학생", ChildStatus.ACTIVE);
        Notice all = publish("전체 공지", "모두에게 공개", ALL);
        Notice currentSelected = publish(
                "<script>alert(1)</script>",
                "첫 줄\n<img src=x onerror=alert(1)>",
                SELECTED_CHILDREN,
                current.getId(),
                foreign.getId()
        );
        Notice siblingOnly = publish(
                "비활성 자녀 선택 공지",
                null,
                SELECTED_CHILDREN,
                sibling.getId()
        );
        Notice foreignOnly = publish(
                "타인 전용 비밀 공지",
                "노출 금지 본문",
                SELECTED_CHILDREN,
                foreign.getId()
        );

        // when: 현재 자녀 목록·선택 공지 상세을 본 뒤 INACTIVE인 본인 자녀 목록으로 전환
        MvcResult currentList = mockMvc.perform(get(noticeListPath(current))
                        .with(parent(parent)))
                .andExpect(status().isOk())
                .andReturn();
        MvcResult currentDetail = mockMvc.perform(get(
                        noticeListPath(current) + "/{noticeId}", currentSelected.getId())
                        .with(parent(parent)))
                .andExpect(status().isOk())
                .andReturn();
        MvcResult siblingList = mockMvc.perform(get(noticeListPath(sibling))
                        .with(parent(parent)))
                .andExpect(status().isOk())
                .andReturn();

        // then: 각 자녀에게 허용된 공지만 보이고 HTML·audience·대상 내부정보는 숨겨지며 전환 링크가 유지
        String currentHtml = currentList.getResponse().getContentAsString();
        assertThat(currentHtml)
                .contains(
                        all.getTitle(),
                        "&lt;script&gt;alert(1)&lt;/script&gt;",
                        "첫 줄\n&lt;img src=x onerror=alert(1)&gt;",
                        "href=\"/parent/children/" + current.getId()
                                + "/notices?page=0\"",
                        "href=\"/parent/children/" + sibling.getId()
                                + "/notices?page=0\"",
                        "href=\"/parent/children/" + current.getId() + "/schedule\"",
                        "href=\"/parent/children/" + current.getId() + "/records\"",
                        "aria-label=\"자녀 선택\"",
                        "aria-current=\"page\""
                )
                .doesNotContain(
                        siblingOnly.getTitle(),
                        foreignOnly.getTitle(),
                        foreignOnly.getBody(),
                        foreign.getName(),
                        "href=\"/parent/children/" + foreign.getId(),
                        "<script>alert(1)</script>",
                        "<img src=x onerror=alert(1)>",
                        "SELECTED_CHILDREN",
                        "notice_target_child",
                        "targetChildIds",
                        "name=\"audience\"",
                        "class=\"selector-label\""
                );
        assertThat(currentDetail.getResponse().getContentAsString())
                .contains("&lt;script&gt;alert(1)&lt;/script&gt;")
                .doesNotContain(
                        "class=\"child-selector",
                        "aria-label=\"자녀 선택\"",
                        foreign.getName(),
                        "SELECTED_CHILDREN",
                        "targetChildIds",
                        "name=\"audience\""
                );
        assertThat(siblingList.getResponse().getContentAsString())
                .contains(all.getTitle(), siblingOnly.getTitle())
                .doesNotContain(
                        "&lt;script&gt;alert(1)&lt;/script&gt;",
                        foreignOnly.getTitle()
                );
    }

    @Test
    @DisplayName("타인·없는 자녀와 미대상·없는 공지는 구분할 수 없는 동일한 404를 반환한다")
    void ownershipAndVisibilityFailuresHaveIdenticalNotFoundResponses() throws Exception {
        // given: 현재 학부모의 자녀, 타인 자녀, 현재 자녀에게 미공개인 비밀 공지
        AppUser currentParent = saveActiveParent("notice-secure-parent", "보호 학부모");
        Child owned = saveChild(currentParent, "현재 학생", ChildStatus.ACTIVE);
        AppUser otherParent = saveActiveParent("notice-other-parent", "다른 학부모");
        Child foreign = saveChild(otherParent, "외부 비공개 학생", ChildStatus.ACTIVE);
        Notice secret = publish(
                "존재를 숨길 비밀 공지",
                "비밀 본문",
                SELECTED_CHILDREN,
                foreign.getId()
        );

        // when: 타인 자녀·없는 자녀·미대상 공지·없는 공지를 같은 principal로 각각 직접 요청
        List<MvcResult> results = List.of(
                performNotFound(currentParent, foreign.getId(), secret.getId()),
                performNotFound(currentParent, Long.MAX_VALUE, secret.getId()),
                performNotFound(currentParent, owned.getId(), secret.getId()),
                performNotFound(currentParent, owned.getId(), Long.MAX_VALUE)
        );

        // then: CSRF 마스크 외 본문과 전체 헤더가 같고 어떤 식별·내용·실패 이유도 노출되지 않음
        MvcResult baseline = results.getFirst();
        String baselineBody = normalizeCsrfValues(
                baseline.getResponse().getContentAsString()
        );
        for (MvcResult result : results) {
            assertThat(result.getResponse().getStatus()).isEqualTo(404);
            assertThat(normalizeCsrfValues(result.getResponse().getContentAsString()))
                    .isEqualTo(baselineBody);
            assertHeadersEqual(baseline, result);
        }
        assertThat(baselineBody)
                .contains("페이지를 찾을 수 없습니다.")
                .doesNotContain(
                        secret.getTitle(),
                        secret.getBody(),
                        foreign.getName(),
                        otherParent.getName(),
                        "childId",
                        "noticeId",
                        "미대상",
                        "소유권"
                );
    }

    @Test
    @DisplayName("학부모 공지 목록은 페이지당 10개이며 빈 초과 페이지는 첫 페이지로 이동한다")
    void listUsesTenItemsAndRedirectsPastLastPage() throws Exception {
        // given: ACTIVE 학부모의 자녀에게 모두 보이는 전체 공지 11건
        AppUser parent = saveActiveParent("notice-page-parent", "페이지 학부모");
        Child child = saveChild(parent, "페이지 학생", ChildStatus.ACTIVE);
        for (int index = 1; index <= 11; index++) {
            publish("학부모 페이지 공지 " + index, null, ALL);
        }
        String listPath = noticeListPath(child);

        // when: 첫 페이지·둘째 페이지·내용이 없는 셋째 페이지를 차례로 조회
        // then: 10개와 1개로 나뉘고 자녀별 이전·다음 링크가 있으며 초과 페이지는 no-store page 0으로 이동
        MvcResult firstPage = mockMvc.perform(
                        get(listPath).queryParam("page", "0").with(parent(parent)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "href=\"" + listPath + "?page=1\""
                )))
                .andReturn();
        MvcResult secondPage = mockMvc.perform(
                        get(listPath).queryParam("page", "1").with(parent(parent)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "href=\"" + listPath + "?page=0\""
                )))
                .andReturn();
        mockMvc.perform(get(listPath).queryParam("page", "2").with(parent(parent)))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(listPath + "?page=0"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"));
        assertThat(occurrences(
                firstPage.getResponse().getContentAsString(),
                "<a class=\"parent-notice-link\""
        )).isEqualTo(10);
        assertThat(occurrences(
                secondPage.getResponse().getContentAsString(),
                "<a class=\"parent-notice-link\""
        )).isEqualTo(1);
    }

    private MvcResult performNotFound(AppUser parent, long childId, long noticeId)
            throws Exception {
        return mockMvc.perform(get(
                        "/parent/children/{childId}/notices/{noticeId}",
                        childId,
                        noticeId
                ).with(parent(parent)))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string(
                        "X-Robots-Tag",
                        "noindex, nofollow, noarchive"
                ))
                .andReturn();
    }

    private void assertHeadersEqual(MvcResult expected, MvcResult actual) {
        assertThat(actual.getResponse().getHeaderNames())
                .containsExactlyInAnyOrderElementsOf(
                        expected.getResponse().getHeaderNames()
                );
        expected.getResponse().getHeaderNames().forEach(name ->
                assertThat(actual.getResponse().getHeaders(name))
                        .isEqualTo(expected.getResponse().getHeaders(name))
        );
    }

    private String normalizeCsrfValues(String body) {
        return CSRF_VALUE.matcher(body).replaceAll("[CSRF]");
    }

    private Notice publish(
            String title,
            String body,
            Notice.Audience audience,
            Long... childIds
    ) {
        return noticeRepository.saveAndFlush(Notice.publish(
                title,
                body,
                audience,
                List.of(childIds)
        ));
    }

    private AppUser saveActiveParent(String loginId, String name) {
        AppUser parent = AppUser.createInvitedParent(name, null, null);
        parent.completeInvitation(loginId, "{noop}parent-password");
        return appUserRepository.saveAndFlush(parent);
    }

    private Child saveChild(AppUser parent, String name, ChildStatus status) {
        return childRepository.saveAndFlush(Child.create(
                parent,
                name,
                status,
                SwimLevel.UNASSESSED
        ));
    }

    private RequestPostProcessor parent(AppUser parent) {
        return user(SsamsPrincipal.from(parent));
    }

    private String noticeListPath(Child child) {
        return "/parent/children/" + child.getId() + "/notices";
    }

    private int occurrences(String value, String needle) {
        return (value.length() - value.replace(needle, "").length()) / needle.length();
    }

    private void cleanDatabase() {
        noticeRepository.deleteAllInBatch();
        invitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }
}
