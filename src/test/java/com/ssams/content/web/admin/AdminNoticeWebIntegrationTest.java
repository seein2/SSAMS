package com.ssams.content.web.admin;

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
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;

import static com.ssams.content.domain.Notice.Audience.ALL;
import static com.ssams.content.domain.Notice.Audience.SELECTED_CHILDREN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@DisplayName("관리자 공지 웹 통합 테스트")
class AdminNoticeWebIntegrationTest {

    private static final String LIST_PATH = "/admin/notices";
    private static final Pattern SELECTED_TARGET_FIELDSET = Pattern.compile(
            "<fieldset[^>]*id=\"selectedNoticeTargetFields\"[^>]*>"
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

    @Autowired
    JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanDatabaseBeforeTest() {
        cleanDatabase();
    }

    @AfterEach
    void cleanDatabaseAfterTest() {
        cleanDatabase();
    }

    @Test
    @DisplayName("공지 관리는 관리자만 접근하며 모든 변경은 CSRF 토큰이 필요하다")
    void noticeManagementRequiresAdminAndCsrf() throws Exception {
        // given: ACTIVE 관리자와 변경 시도에 사용할 기존 전체 공지
        AppUser admin = saveAdmin("notice-security-admin");
        Notice notice = publish("보호할 공지", "원본", ALL);

        // when: 익명·비관리자가 목록을 조회하고 관리자가 CSRF 없이 작성·수정·삭제를 요청
        // then: 관리자 조회만 no-store로 허용되고 모든 무토큰 변경은 403이며 공지는 불변
        mockMvc.perform(get(LIST_PATH))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
        mockMvc.perform(get(LIST_PATH).with(user("coach").roles("COACH")))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        mockMvc.perform(get(LIST_PATH).with(user("parent").roles("PARENT")))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
        mockMvc.perform(get(LIST_PATH).with(admin(admin)))
                .andExpect(status().isOk())
                .andExpect(view().name("content/admin/list"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(content().string(containsString("href=\"/admin/notices\"")))
                .andExpect(content().string(containsString("aria-current=\"page\"")));
        mockMvc.perform(validCreateRequest("CSRF 없는 새 공지").with(admin(admin)))
                .andExpect(status().isForbidden());
        mockMvc.perform(validUpdateRequest(notice, "CSRF 없는 수정").with(admin(admin)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(LIST_PATH + "/{id}/delete", notice.getId())
                        .with(admin(admin))
                        .param("expectedVersion", Long.toString(notice.getVersion())))
                .andExpect(status().isForbidden());
        assertThat(noticeRepository.findAll())
                .singleElement()
                .extracting(Notice::getTitle)
                .isEqualTo("보호할 공지");
    }

    @Test
    @DisplayName("공지 작성은 내용을 정규화해 저장한 뒤 상세로 PRG하고 HTML을 텍스트로 표시한다")
    void createUsesPrgAndEscapesHtmlContent() throws Exception {
        // given: 태그 모양 제목과 줄바꿈·태그 모양 본문을 제출할 ACTIVE 관리자
        AppUser admin = saveAdmin("notice-create-admin");
        String submittedBody = "첫 줄\n<img src=x onerror=alert(1)>";

        // when: 관리자가 전체 공지를 CSRF와 함께 작성하고 생성된 상세를 조회
        MvcResult created = mockMvc.perform(post(LIST_PATH)
                        .with(admin(admin))
                        .with(csrf())
                        .param("title", "  <script>alert(1)</script>  ")
                        .param("body", submittedBody)
                        .param("audience", "ALL"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(flash().attribute("noticeSuccess", "공지를 게시했습니다."))
                .andReturn();
        Notice stored = noticeRepository.findAll().getFirst();
        MvcResult detail = mockMvc.perform(get(LIST_PATH + "/{id}", stored.getId())
                        .with(admin(admin)))
                .andExpect(status().isOk())
                .andExpect(view().name("content/admin/detail"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andReturn();

        // then: 공백만 정리한 원문을 보존하고 리다이렉트·상세 HTML 어디에도 실행 태그가 없음
        assertThat(created.getResponse().getRedirectedUrl())
                .isEqualTo(LIST_PATH + "/" + stored.getId());
        assertThat(stored.getTitle()).isEqualTo("<script>alert(1)</script>");
        assertThat(stored.getBody()).isEqualTo(submittedBody);
        assertThat(detail.getResponse().getContentAsString())
                .contains(
                        "&lt;script&gt;alert(1)&lt;/script&gt;",
                        "첫 줄\n&lt;img src=x onerror=alert(1)&gt;",
                        "name=\"_csrf\""
                )
                .doesNotContain(
                        "<script>alert(1)</script>",
                        "<img src=x onerror=alert(1)>"
                );
    }

    @Test
    @DisplayName("제목 필수·100자와 본문 10000자 경계를 넘으면 작성 화면에서 안전하게 거부한다")
    void invalidTitleAndBodyRerenderWithoutSaving() throws Exception {
        // given: ACTIVE 관리자와 공백 제목·101자 제목·10001자 본문 요청
        AppUser admin = saveAdmin("notice-validation-admin");

        // when: 각 콘텐츠 길이 규칙을 위반한 공지를 차례로 제출
        // then: 매 요청은 no-store 작성 화면의 현지화 오류로 돌아오고 어떤 공지도 저장하지 않음
        mockMvc.perform(validCreateRequest("   ").with(admin(admin)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(view().name("content/admin/new"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(content().string(containsString("제목을 입력해 주세요.")));
        mockMvc.perform(validCreateRequest("가".repeat(101)).with(admin(admin)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(view().name("content/admin/new"))
                .andExpect(content().string(containsString("제목은 100자 이하로 입력해 주세요.")));
        mockMvc.perform(validCreateRequest("유효한 제목")
                        .with(admin(admin))
                        .with(csrf())
                        .param("body", "가".repeat(10_001)))
                .andExpect(status().isOk())
                .andExpect(view().name("content/admin/new"))
                .andExpect(content().string(containsString("본문은 10,000자 이하로 입력해 주세요.")));
        assertThat(noticeRepository.count()).isZero();
    }

    @Test
    @DisplayName("전체 공개에서는 학생 목록을 숨기고 선택 공개에서만 표시한다")
    void selectedTargetPanelIsVisibleOnlyForSelectedAudience() throws Exception {
        // given: 공지 작성 화면에서 선택할 수 있는 ACTIVE 학생과 숨김 표시를 담당하는 CSS
        AppUser admin = saveAdmin("notice-audience-panel-admin");
        Child child = saveChild("목록 표시 대상", ChildStatus.ACTIVE);
        String noticeCss = new ClassPathResource("static/css/admin-notice.css")
                .getContentAsString(StandardCharsets.UTF_8);

        // when: 기본 전체 공개 작성 화면과 대상이 비어 재표시된 선택 공개 화면을 각각 조회
        MvcResult allAudienceForm = mockMvc.perform(
                        get(LIST_PATH + "/new").with(admin(admin)))
                .andExpect(status().isOk())
                .andReturn();
        MvcResult selectedAudienceForm = mockMvc.perform(
                        selectedCreateRequest("선택 대상 확인")
                                .with(admin(admin))
                                .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(view().name("content/admin/new"))
                .andReturn();

        // then: 선택 공개에서만 학생 목록을 표시하고 이후 등록 학생 안내는 전체 공개에서만 표시함
        assertThat(selectedTargetFieldset(allAudienceForm))
                .contains("disabled=\"disabled\"", "hidden=\"hidden\"");
        assertThat(selectedTargetFieldset(selectedAudienceForm))
                .doesNotContain("disabled=\"disabled\"", "hidden=\"hidden\"");
        assertThat(selectedAudienceForm.getResponse().getContentAsString())
                .contains(child.getName(), "value=\"" + child.getId() + "\"");
        assertThat(allAudienceForm.getResponse().getContentAsString())
                .containsPattern("<p[^>]*data-notice-audience-panel=\"ALL\"[^>]*>")
                .doesNotContainPattern("<p[^>]*data-notice-audience-panel=\"ALL\"[^>]*hidden=");
        assertThat(selectedAudienceForm.getResponse().getContentAsString())
                .containsPattern("<p[^>]*data-notice-audience-panel=\"ALL\"[^>]*hidden=\"hidden\"");
        assertThat(noticeCss).contains(
                ".admin-notice-page [data-notice-audience-panel][hidden] {",
                "display: none;"
        );
    }

    @Test
    @DisplayName("제목만 있는 공지는 빈 본문 영역 없이 표시하고 삭제 확인에 제목과 복구 불가를 알린다")
    void titleOnlyNoticeOmitsBodyAndKeepsTargetedDeleteConfirmation() throws Exception {
        // given: 본문을 입력하지 않은 전체 공지와 관리자
        AppUser admin = saveAdmin("notice-title-only-admin");
        Notice notice = publish("수업 휴강 안내", null, ALL);

        // when: 관리자가 공지 상세를 조회
        String html = mockMvc.perform(get(LIST_PATH + "/{id}", notice.getId()).with(admin(admin)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // then: 제목·수정·삭제와 삭제 대상 확인은 남기고 비어 있는 본문·중복 경고 영역은 표시하지 않음
        assertThat(html).contains("<h1>수업 휴강 안내</h1>",
                        "href=\"" + LIST_PATH + "/" + notice.getId() + "/edit\"",
                        "action=\"" + LIST_PATH + "/" + notice.getId() + "/delete\"",
                        "data-confirm-message=\"“수업 휴강 안내” 공지를 삭제할까요? 삭제 후 복구할 수 없습니다.\"")
                .doesNotContain("notice-body-heading", "notice-body-empty", "notice-delete-help");
        assertThat(noticeRepository.existsById(notice.getId())).isTrue();
    }

    @Test
    @DisplayName("선택 공지는 ACTIVE 학생만 대상으로 삼고 대상 확대를 명시적으로 확인한다")
    void selectedAudienceUsesActiveTargetsAndRequiresExpansionConfirmation()
            throws Exception {
        // given: 선택 가능한 ACTIVE 학생 둘과 선택할 수 없는 INACTIVE 학생 한 명
        AppUser admin = saveAdmin("notice-target-admin");
        Child first = saveChild("가 대상", ChildStatus.ACTIVE);
        Child second = saveChild("나 대상", ChildStatus.ACTIVE);
        Child inactive = saveChild("비활성 대상", ChildStatus.INACTIVE);

        // when: 선택지 조회 후 빈 대상·비활성 대상은 제출하고 첫 학생만 선택한 공지는 작성
        MvcResult form = mockMvc.perform(get(LIST_PATH + "/new").with(admin(admin)))
                .andExpect(status().isOk())
                .andExpect(view().name("content/admin/new"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andReturn();
        mockMvc.perform(selectedCreateRequest("대상 없음")
                        .with(admin(admin))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(view().name("content/admin/new"))
                .andExpect(content().string(containsString("입력 내용을 확인해 주세요.")));
        mockMvc.perform(selectedCreateRequest("비활성 대상 공지")
                        .with(admin(admin))
                        .with(csrf())
                        .param("selectedChildIds", inactive.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(view().name("content/admin/new"));
        mockMvc.perform(selectedCreateRequest("선택 공지")
                        .with(admin(admin))
                        .with(csrf())
                        .param("selectedChildIds", first.getId().toString()))
                .andExpect(status().is3xxRedirection());
        Notice stored = noticeRepository.findAll().getFirst();
        mockMvc.perform(post(LIST_PATH + "/{id}", stored.getId())
                        .with(admin(admin))
                        .with(csrf())
                        .param("title", "확대한 선택 공지")
                        .param("audience", "SELECTED_CHILDREN")
                        .param("selectedChildIds", first.getId().toString(), second.getId().toString())
                        .param("expectedVersion", "0"))
                .andExpect(status().isOk())
                .andExpect(view().name("content/admin/edit"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(content().string(containsString(
                        "공개 대상 확대를 확인한 뒤 다시 저장해 주세요."
                )));
        assertThat(reloadWithTargets(stored).getTargetChildIds())
                .containsExactly(first.getId());
        mockMvc.perform(post(LIST_PATH + "/{id}", stored.getId())
                        .with(admin(admin))
                        .with(csrf())
                        .param("title", "확대한 선택 공지")
                        .param("audience", "SELECTED_CHILDREN")
                        .param("selectedChildIds", first.getId().toString(), second.getId().toString())
                        .param("expectedVersion", "0")
                        .param("expansionConfirmed", "true"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(LIST_PATH + "/" + stored.getId()))
                .andExpect(flash().attribute("noticeSuccess", "공지를 수정했습니다."));

        // then: 화면에는 ACTIVE 학생만 있고 확인 전 요청은 무효이며 확인한 확대만 버전 1로 저장
        assertThat(form.getResponse().getContentAsString())
                .contains(
                        "value=\"" + first.getId() + "\"",
                        "value=\"" + second.getId() + "\"",
                        first.getName(),
                        second.getName()
                )
                .doesNotContain(inactive.getName(), "value=\"" + inactive.getId() + "\"");
        Notice expanded = reloadWithTargets(stored);
        assertThat(expanded.getVersion()).isEqualTo(1);
        assertThat(expanded.getTargetChildIds())
                .containsExactlyInAnyOrder(first.getId(), second.getId());
    }

    @Test
    @DisplayName("공지 수정은 원래 버전을 제출해 같은 공지를 변경하고 상세로 PRG한다")
    void updateUsesExpectedVersionAndPrg() throws Exception {
        // given: 본문이 있는 버전 0 전체 공지와 ACTIVE 관리자
        AppUser admin = saveAdmin("notice-update-admin");
        Notice notice = publish("수정 전 제목", "수정 전 본문", ALL);

        // when: 수정 화면의 원래 버전으로 제목과 공백뿐인 본문을 저장
        mockMvc.perform(get(LIST_PATH + "/{id}/edit", notice.getId()).with(admin(admin)))
                .andExpect(status().isOk())
                .andExpect(view().name("content/admin/edit"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(content().string(containsString(
                        "name=\"expectedVersion\" value=\"0\""
                )));
        mockMvc.perform(post(LIST_PATH + "/{id}", notice.getId())
                        .with(admin(admin))
                        .with(csrf())
                        .param("title", "  수정 후 제목  ")
                        .param("body", " \n\t ")
                        .param("audience", "ALL")
                        .param("expectedVersion", "0"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(LIST_PATH + "/" + notice.getId()))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(flash().attribute("noticeSuccess", "공지를 수정했습니다."));

        // then: 같은 행이 정규화된 제목·NULL 본문·버전 1로 갱신됨
        Notice updated = noticeRepository.findById(notice.getId()).orElseThrow();
        assertThat(updated.getTitle()).isEqualTo("수정 후 제목");
        assertThat(updated.getBody()).isNull();
        assertThat(updated.getVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("오래된 수정과 삭제는 409로 거부하고 최신 공지를 덮어쓰거나 지우지 않는다")
    void staleUpdateAndDeleteReturnConflict() throws Exception {
        // given: 두 버전 0 화면을 연 뒤 DB에서 각각 버전 1로 먼저 바뀐 공지
        AppUser admin = saveAdmin("notice-stale-admin");
        Notice updateTarget = publish("서버 최신 수정", null, ALL);
        Notice deleteTarget = publish("서버 최신 삭제 대상", null, ALL);
        advanceVersion(updateTarget.getId(), "다른 관리자가 수정함");
        advanceVersion(deleteTarget.getId(), "다른 관리자가 삭제 전 수정함");

        // when: 관리자가 두 공지에 과거 버전 0으로 수정과 삭제를 제출
        // then: 둘 다 no-store 409 안내로 끝나며 서버의 최신 행과 내용은 그대로 유지
        mockMvc.perform(post(LIST_PATH + "/{id}", updateTarget.getId())
                        .with(admin(admin))
                        .with(csrf())
                        .param("title", "오래된 화면의 수정")
                        .param("audience", "ALL")
                        .param("expectedVersion", "0"))
                .andExpect(status().isConflict())
                .andExpect(view().name("content/admin/stale"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(content().string(containsString("최신 공지를 다시 확인해 주세요")));
        mockMvc.perform(post(LIST_PATH + "/{id}/delete", deleteTarget.getId())
                        .with(admin(admin))
                        .with(csrf())
                        .param("expectedVersion", "0"))
                .andExpect(status().isConflict())
                .andExpect(view().name("content/admin/stale"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"));
        assertThat(noticeRepository.findById(updateTarget.getId()).orElseThrow().getTitle())
                .isEqualTo("다른 관리자가 수정함");
        assertThat(noticeRepository.findById(deleteTarget.getId())).isPresent();
    }

    @Test
    @DisplayName("상세 삭제 폼은 버전을 제출하며 삭제 성공 후 목록으로 PRG하고 대상 관계도 제거한다")
    void deleteFormCarriesVersionAndDeleteUsesPrg() throws Exception {
        // given: 한 학생을 대상으로 한 버전 0 공지와 ACTIVE 관리자
        AppUser admin = saveAdmin("notice-delete-admin");
        Child child = saveChild("삭제 대상 학생", ChildStatus.ACTIVE);
        Notice notice = publish("영구 삭제할 공지", null, SELECTED_CHILDREN, child.getId());

        // when: 상세 삭제 폼을 확인하고 표시된 버전으로 삭제 요청
        MvcResult detail = mockMvc.perform(get(LIST_PATH + "/{id}", notice.getId())
                        .with(admin(admin)))
                .andExpect(status().isOk())
                .andReturn();
        MvcResult deleted = mockMvc.perform(post(LIST_PATH + "/{id}/delete", notice.getId())
                        .with(admin(admin))
                        .with(csrf())
                        .param("expectedVersion", "0"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(LIST_PATH))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(flash().attribute("noticeSuccess", "공지를 삭제했습니다."))
                .andReturn();

        // then: 실제 삭제 폼에 version이 있고 공지·대상 행은 물리적으로 사라짐
        String expectedVersionField = "name=\"expectedVersion\" value=\"0\"";
        assertThat(detail.getResponse().getContentAsString())
                .contains(
                        "action=\"" + LIST_PATH + "/" + notice.getId() + "/delete\"",
                        expectedVersionField
                );
        assertThat(deleted.getResponse().getRedirectedUrl()).isEqualTo(LIST_PATH);
        assertThat(noticeRepository.findById(notice.getId())).isEmpty();
        assertThat(targetCount(notice.getId())).isZero();
    }

    @Test
    @DisplayName("관리자 공지 목록은 페이지당 10개이며 빈 초과 페이지는 첫 페이지로 이동한다")
    void listUsesTenItemsAndRedirectsPastLastPage() throws Exception {
        // given: ID 동률 정렬까지 포함해 두 페이지가 필요한 공지 11건과 ACTIVE 관리자
        AppUser admin = saveAdmin("notice-page-admin");
        for (int index = 1; index <= 11; index++) {
            publish("페이지 공지 " + index, null, ALL);
        }

        // when: 첫 페이지·둘째 페이지·내용이 없는 셋째 페이지를 차례로 조회
        // then: 10개와 1개로 나뉘고 상세·페이지 링크만 제공하며 초과 페이지는 no-store page 0으로 PRG
        MvcResult firstPage = mockMvc.perform(
                        get(LIST_PATH).queryParam("page", "0").with(admin(admin)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("href=\"/admin/notices?page=1\"")))
                .andReturn();
        MvcResult secondPage = mockMvc.perform(
                        get(LIST_PATH).queryParam("page", "1").with(admin(admin)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("href=\"/admin/notices?page=0\"")))
                .andReturn();
        mockMvc.perform(get(LIST_PATH).queryParam("page", "2").with(admin(admin)))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(LIST_PATH + "?page=0"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"));
        assertThat(firstPage.getResponse().getContentAsString())
                .containsPattern("href=\"/admin/notices/[0-9]+\"")
                .doesNotContainPattern("href=\"/admin/notices/[0-9]+/edit\"")
                .doesNotContainPattern("action=\"/admin/notices/[0-9]+/delete\"");
        assertThat(occurrences(
                firstPage.getResponse().getContentAsString(),
                "<article class=\"notice-admin-row\">"
        )).isEqualTo(10);
        assertThat(occurrences(
                secondPage.getResponse().getContentAsString(),
                "<article class=\"notice-admin-row\">"
        )).isEqualTo(1);
    }

    private MockHttpServletRequestBuilder validCreateRequest(String title) {
        return post(LIST_PATH)
                .param("title", title)
                .param("audience", "ALL");
    }

    private MockHttpServletRequestBuilder selectedCreateRequest(String title) {
        return post(LIST_PATH)
                .param("title", title)
                .param("audience", "SELECTED_CHILDREN");
    }

    private MockHttpServletRequestBuilder validUpdateRequest(Notice notice, String title) {
        return post(LIST_PATH + "/{id}", notice.getId())
                .param("title", title)
                .param("audience", "ALL")
                .param("expectedVersion", Long.toString(notice.getVersion()));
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

    private Notice reloadWithTargets(Notice notice) {
        return noticeRepository.findByIdWithTargets(notice.getId()).orElseThrow();
    }

    private AppUser saveAdmin(String loginId) {
        return appUserRepository.saveAndFlush(
                AppUser.createAdmin(loginId, "{noop}notice-password", "공지 관리자")
        );
    }

    private Child saveChild(String name, ChildStatus status) {
        AppUser parent = AppUser.createInvitedParent(name + " 학부모", null, null);
        parent.completeInvitation("parent-" + name, "{noop}parent-password");
        appUserRepository.saveAndFlush(parent);
        return childRepository.saveAndFlush(Child.create(
                parent,
                name,
                status,
                SwimLevel.UNASSESSED
        ));
    }

    private void advanceVersion(long noticeId, String title) {
        jdbcTemplate.update(
                "UPDATE notice SET title = ?, version = version + 1 WHERE id = ?",
                title,
                noticeId
        );
    }

    private long targetCount(long noticeId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notice_target_child WHERE notice_id = ?",
                Long.class,
                noticeId
        );
        return count == null ? 0 : count;
    }

    private RequestPostProcessor admin(AppUser admin) {
        return user(SsamsPrincipal.from(admin));
    }

    private String selectedTargetFieldset(MvcResult result) throws Exception {
        String html = result.getResponse().getContentAsString();
        var matcher = SELECTED_TARGET_FIELDSET.matcher(html);
        assertThat(matcher.find()).isTrue();
        return matcher.group();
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
