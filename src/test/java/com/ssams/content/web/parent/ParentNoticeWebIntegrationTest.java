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
import com.ssams.content.application.AdminNoticeService;
import com.ssams.content.application.NoticeCommand;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static com.ssams.content.domain.Notice.Audience.ALL;
import static com.ssams.content.domain.Notice.Audience.SELECTED_CHILDREN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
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
    AdminNoticeService noticeManagement;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    AccountInvitationRepository invitationRepository;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void cleanDatabaseBeforeTest() {
        cleanDatabase();
    }

    @AfterEach
    void cleanDatabaseAfterTest() {
        cleanDatabase();
    }

    @Test
    @DisplayName("홈·일정·기록·공지는 학부모 역할만 접근하며 공지 성공·거부 응답을 저장하지 않는다")
    void childScreensRequireParentRoleAndNoticesUseNoStore() throws Exception {
        // given: ACTIVE 학부모와 본인 자녀, 그 자녀에게 보이는 전체 공지
        AppUser parent = saveActiveParent("notice-role-parent", "권한 학부모");
        Child child = saveChild(parent, "권한 학생", ChildStatus.ACTIVE);
        Notice notice = publish("권한 공지", null, ALL);
        String listPath = noticeListPath(child);

        // when: 익명·ADMIN·COACH가 네 화면을 요청하고 현재 학부모가 공지 목록·상세를 요청
        // then: 비학부모는 모든 화면에서 로그인 또는 403으로 종료되고 학부모 공지만 no-store로 허용
        List<String> protectedPaths = new ArrayList<>(childScreenPaths(child.getId()));
        protectedPaths.add(listPath + "/" + notice.getId());
        for (String path : protectedPaths) {
            mockMvc.perform(get(path))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("/login"));
            for (String role : List.of("ADMIN", "COACH")) {
                mockMvc.perform(get(path).with(user("staff").roles(role)))
                        .andExpect(status().isForbidden())
                        .andExpect(forwardedUrl("/access-denied"))
                        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
            }
        }
        mockMvc.perform(get(listPath).with(parent(parent)))
                .andExpect(status().isOk())
                .andExpect(view().name("content/list"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(content().string(containsString("권한 공지")));
        mockMvc.perform(get(listPath + "/{noticeId}", notice.getId()).with(parent(parent)))
                .andExpect(status().isOk())
                .andExpect(view().name("content/detail"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"));
    }

    @Test
    void readingANewNoticeFollowsTheAccountAcrossChildren() throws Exception {
        // given: 두 자녀를 둔 학부모와 별도의 학부모에게 모두 보이는 새 공지
        AppUser reader = saveActiveParent("reader-parent", "읽는 학부모");
        Child first = saveChild(reader, "첫 자녀", ChildStatus.ACTIVE);
        Child second = saveChild(reader, "다른 자녀", ChildStatus.ACTIVE);
        AppUser otherParent = saveActiveParent("other-reader", "다른 학부모");
        Child otherChild = saveChild(otherParent, "다른 집 자녀", ChildStatus.ACTIVE);
        Notice notice = publish("새로 게시한 공지", null, ALL);
        mockMvc.perform(get(noticeListPath(second)).with(parent(reader)))
                .andExpect(content().string(containsString("notice-new-badge")));

        // when: 첫 자녀 화면에서 새 공지 상세를 엶
        mockMvc.perform(get(noticeListPath(first) + "/{noticeId}", notice.getId()).with(parent(reader)))
                .andExpect(status().isOk());

        // then: 같은 계정의 다른 자녀 목록에서 표시가 사라지고 다른 학부모에게는 남아 있음
        mockMvc.perform(get(noticeListPath(second)).with(parent(reader)))
                .andExpect(content().string(not(containsString("notice-new-badge"))));
        mockMvc.perform(get(noticeListPath(otherChild)).with(parent(otherParent)))
                .andExpect(content().string(containsString("notice-new-badge")));
    }

    @Test
    void listHeadAndDeniedDetailDoNotSaveAReadReceipt() throws Exception {
        // given: 본인 자녀 중 한 명에게만 공개한 새 공지
        AppUser reader = saveActiveParent("notice-read-scope", "학부모");
        Child target = saveChild(reader, "대상 자녀", ChildStatus.ACTIVE);
        Child other = saveChild(reader, "대상이 아닌 자녀", ChildStatus.ACTIVE);
        Notice notice = publish("대상 공지", null, SELECTED_CHILDREN, target.getId());

        // when: 목록을 열고 상세 HEAD 및 공개 대상이 아닌 자녀의 상세 GET을 요청
        mockMvc.perform(get(noticeListPath(target)).with(parent(reader))).andExpect(status().isOk());
        mockMvc.perform(head(noticeListPath(target) + "/{noticeId}", notice.getId()).with(parent(reader)))
                .andExpect(status().isOk());
        mockMvc.perform(get(noticeListPath(other) + "/{noticeId}", notice.getId()).with(parent(reader)))
                .andExpect(status().isNotFound());

        // then: 읽음 기록이 없고 대상 자녀의 목록에 새 공지 표시가 남아 있음
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM parent_notice_read", Long.class)).isZero();
        mockMvc.perform(get(noticeListPath(target)).with(parent(reader)))
                .andExpect(content().string(containsString("notice-new-badge")));
    }

    @Test
    void concurrentDetailRequestsStoreOnlyOneReceipt() throws Exception {
        // given: 한 학부모에게 보이는 새 공지와 동시에 출발하는 두 요청
        AppUser reader = saveActiveParent("notice-parallel-reader", "학부모");
        Child child = saveChild(reader, "학생", ChildStatus.ACTIVE);
        Notice notice = publish("동시 조회 공지", null, ALL);
        CyclicBarrier start = new CyclicBarrier(2);
        Callable<Integer> open = () -> {
            start.await(10, TimeUnit.SECONDS);
            return mockMvc.perform(get(noticeListPath(child) + "/{noticeId}", notice.getId()).with(parent(reader)))
                    .andReturn().getResponse().getStatus();
        };

        // when: 같은 계정으로 공지 상세를 동시에 엶
        int firstStatus;
        int secondStatus;
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(open);
            var second = executor.submit(open);
            firstStatus = first.get(15, TimeUnit.SECONDS);
            secondStatus = second.get(15, TimeUnit.SECONDS);
        }

        // then: 두 응답이 성공하고 읽음 기록은 한 건만 저장됨
        assertThat(firstStatus).isEqualTo(200);
        assertThat(secondStatus).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM parent_notice_read", Long.class)).isEqualTo(1L);
    }

    @Test
    void noticesPublishedBeforeTheUpgradeShowABadgeUntilOpened() throws Exception {
        // given: 읽음 기록이 없는 기존 공지와 열람 대상 학부모
        AppUser reader = saveActiveParent("legacy-notice-reader", "학부모");
        Child child = saveChild(reader, "학생", ChildStatus.ACTIVE);
        Notice notice = publish("기존 공지", null, ALL);
        jdbc.update("UPDATE notice SET created_at = '2025-01-01 00:00:00' WHERE id = ?", notice.getId());

        // when: 기존 공지의 목록과 상세 화면을 순서대로 열람
        String before = mockMvc.perform(get(noticeListPath(child)).with(parent(reader)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        mockMvc.perform(get(noticeListPath(child) + "/{noticeId}", notice.getId()).with(parent(reader)))
                .andExpect(status().isOk());

        // then: 목록에서는 새 공지로 표시하고 상세를 열면 읽음 기록이 생김
        assertThat(before).contains("기존 공지", "notice-new-badge");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM parent_notice_read WHERE notice_id = ?",
                Long.class, notice.getId())).isEqualTo(1);
        mockMvc.perform(get(noticeListPath(child)).with(parent(reader)))
                .andExpect(content().string(not(containsString("notice-new-badge"))));
    }

    @Test
    void editingAnAlreadyReadNoticeDoesNotResetTheReceipt() throws Exception {
        // given: 열람 대상 학부모가 상세 화면을 이미 연 공지
        AppUser reader = saveActiveParent("edited-notice-reader", "학부모");
        Child child = saveChild(reader, "학생", ChildStatus.ACTIVE);
        Notice notice = publish("기존 공지", null, ALL);
        AppUser admin = appUserRepository.saveAndFlush(AppUser.createAdmin("legacy-notice-admin", "{noop}password", "관리자"));
        mockMvc.perform(get(noticeListPath(child) + "/{noticeId}", notice.getId()).with(parent(reader)))
                .andExpect(status().isOk());

        // when: 공지를 수정하고 학부모 목록을 엶
        noticeManagement.update(admin.getId(), notice.getId(), notice.getVersion(),
                new NoticeCommand("수정한 기존 공지", null, ALL, List.of(), false));
        String html = mockMvc.perform(get(noticeListPath(child)).with(parent(reader)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then: 수정된 제목을 표시하고 이전에 읽은 상태를 유지함
        assertThat(html).contains("수정한 기존 공지").doesNotContain("notice-new-badge");
    }

    @Test
    @DisplayName("학부모는 수정된 공지의 상세에서만 작성일 옆에 수정 표시를 본다")
    void editedNoticeShowsUpdateOnlyInDetail() throws Exception {
        // given: 작성일과 수정일이 다른 공지
        AppUser reader = saveActiveParent("notice-update-label", "학부모");
        Child child = saveChild(reader, "학생", ChildStatus.ACTIVE);
        Notice notice = publish("보강 안내", "변경된 시간", ALL);
        jdbc.update("UPDATE notice SET created_at = updated_at - INTERVAL 1 DAY WHERE id = ?", notice.getId());

        // when: 학부모가 공지 목록과 상세를 차례로 조회
        String list = mockMvc.perform(get(noticeListPath(child)).with(parent(reader)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String detail = mockMvc.perform(get(noticeListPath(child) + "/{noticeId}", notice.getId()).with(parent(reader)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then: 목록에서 수정 표시를 숨기고 상세 카드 안에 작성일, 수정 표시, 본문을 함께 표시
        assertThat(list).contains("보강 안내").doesNotContain("수정됨");
        assertThat(detail).containsSubsequence("notice-reader-detail app-panel", "보강 안내", "<time",
                "수정됨", "변경된 시간", "</article>");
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
                .containsSubsequence("notice-reader-detail app-panel", "제목만 있는 공지", "<time", "</article>")
                .doesNotContain("notice-reader-content")
                .doesNotContain(
                        "class=\"child-selector",
                        "aria-label=\"자녀 선택\"",
                        "class=\"notice-reader-eyebrow\"",
                        "class=\"notice-reader-body\"",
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
                        "parent-child-bar",
                        "dashboard-card-detail",
                        "is-unread",
                        "notice-reader-preview",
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
                .contains("notice-reader-back", "&lt;script&gt;alert(1)&lt;/script&gt;")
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
    @DisplayName("네 화면의 타인·없는 자녀와 미대상·없는 공지는 동일한 학부모 HTML 404를 반환한다")
    void ownershipAndVisibilityFailuresHaveIdenticalNotFoundResponses() throws Exception {
        // given: 현재 학부모의 한 세션과 본인·타인 자녀, 현재 자녀에게 미공개인 비밀 공지
        MockHttpSession session = new MockHttpSession();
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

        // when: 홈·일정·기록·공지의 타인·없는 자녀와 미대상·없는 공지를 같은 세션으로 직접 요청
        List<MvcResult> results = new ArrayList<>();
        for (long childId : List.of(foreign.getId(), Long.MAX_VALUE)) {
            for (String path : childScreenPaths(childId)) {
                results.add(performNotFound(currentParent, path, session));
            }
            results.add(performNotFound(currentParent,
                    "/parent/children/" + childId + "/notices/" + secret.getId(), session));
        }
        results.add(performNotFound(currentParent, noticeListPath(owned) + "/" + secret.getId(), session));
        results.add(performNotFound(currentParent, noticeListPath(owned) + "/" + Long.MAX_VALUE, session));

        // then: CSRF 마스크와 쿠키 만료 시각 외 본문·헤더가 같고 식별·내용·실패 이유도 노출되지 않음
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
        // given: ACTIVE 학부모의 자녀 둘에게 모두 보이는 전체 공지 11건
        AppUser parent = saveActiveParent("notice-page-parent", "페이지 학부모");
        Child child = saveChild(parent, "페이지 학생", ChildStatus.ACTIVE);
        Child sibling = saveChild(parent, "형제 페이지 학생", ChildStatus.ACTIVE);
        for (int index = 1; index <= 11; index++) {
            publish("학부모 페이지 공지 " + index, null, ALL);
        }
        String listPath = noticeListPath(child);

        // when: 첫 페이지·둘째 페이지·내용이 없는 셋째 페이지를 차례로 조회
        // then: 10개와 1개로 나뉘고 형제 전환·초과 페이지는 첫 페이지로 이동하며 현재 자녀 페이지는 유지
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
                "<a class=\"notice-reader-link\""
        )).isEqualTo(10);
        assertThat(occurrences(
                secondPage.getResponse().getContentAsString(),
                "<a class=\"notice-reader-link\""
        )).isEqualTo(1);
        assertThat(secondPage.getResponse().getContentAsString())
                .contains("href=\"" + noticeListPath(sibling) + "?page=0\"")
                .doesNotContain("href=\"" + noticeListPath(sibling) + "?page=1\"");
    }

    private MvcResult performNotFound(AppUser parent, String path, MockHttpSession session)
            throws Exception {
        return mockMvc.perform(get(path).session(session).with(parent(parent)))
                .andExpect(status().isNotFound())
                .andExpect(view().name("child/parent/not-found"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string(
                        "X-Robots-Tag",
                        "noindex, nofollow, noarchive"
                ))
                .andReturn();
    }

    private List<String> childScreenPaths(long childId) {
        String home = "/parent/children/" + childId;
        return List.of(home, home + "/schedule", home + "/records?tab=main",
                home + "/records?tab=interval", home + "/notices");
    }

    private void assertHeadersEqual(MvcResult expected, MvcResult actual) {
        assertThat(actual.getResponse().getHeaderNames())
                .containsExactlyInAnyOrderElementsOf(
                        expected.getResponse().getHeaderNames()
                );
        expected.getResponse().getHeaderNames().forEach(name ->
                assertThat(headersWithoutCookieExpiry(actual, name))
                        .isEqualTo(headersWithoutCookieExpiry(expected, name))
        );
    }

    private List<String> headersWithoutCookieExpiry(MvcResult result, String name) {
        return result.getResponse().getHeaders(name).stream()
                .map(value -> HttpHeaders.SET_COOKIE.equalsIgnoreCase(name)
                        ? value.replaceAll("(?i)(;\\s*Expires=)[^;]*", "$1[EXPIRY]") : value)
                .toList();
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
