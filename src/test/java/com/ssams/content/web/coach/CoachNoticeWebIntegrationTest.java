package com.ssams.content.web.coach;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.content.domain.Notice;
import com.ssams.content.repository.NoticeRepository;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static com.ssams.content.domain.Notice.Audience.ALL;
import static com.ssams.content.domain.Notice.Audience.SELECTED_CHILDREN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@DisplayName("강사 공지 조회 웹 통합 테스트")
class CoachNoticeWebIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired AppUserRepository userRepository;
    @Autowired ChildRepository childRepository;
    @Autowired NoticeRepository noticeRepository;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void clearNotices() {
        noticeRepository.deleteAllInBatch();
    }

    @Test
    void activeCoachSeesAllAudiencesWithoutChildSelectionOrManagementActions() throws Exception {
        // given: 서로 다른 학부모의 학생에게 공개한 개별 공지와 전체 공지
        AppUser coach = coach();
        Child first = child("첫 번째 학생");
        Child second = child("두 번째 학생");
        Notice all = publish("모든 학생 공지", "전체 내용", ALL);
        Notice firstOnly = publish("첫째 개별 공지", "첫째 내용", SELECTED_CHILDREN, first.getId());
        Notice secondOnly = publish("둘째 개별 공지", "둘째 내용", SELECTED_CHILDREN, second.getId());

        // when: 강사가 자녀 선택 없이 공지 목록을 요청
        String html = mvc.perform(get("/coach/notices").with(user(SsamsPrincipal.from(coach))))
                .andExpect(status().isOk())
                .andExpect(view().name("content/list"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andReturn().getResponse().getContentAsString();

        // then: 모든 공개 대상의 제목·미리보기와 강사 메뉴만 보이고 운영 버튼은 없음
        assertThat(html).contains(all.getTitle(), firstOnly.getTitle(), secondOnly.getTitle(),
                        "전체 내용", "첫째 내용", "둘째 내용", "href=\"/coach/notices/" + secondOnly.getId() + "\"",
                        "href=\"/coach\"", "href=\"/coach/schedule\"", "href=\"/records/main\"",
                        "aria-current=\"page\"")
                .doesNotContain("class=\"child-selector", "/admin/notices", "name=\"audience\"", "/edit", "/delete");
    }

    @Test
    void coachReadsSelectedNoticeBodyWithEscapedMarkup() throws Exception {
        // given: 개별 학생에게 공개한 HTML 모양 제목·본문과 강사
        AppUser coach = coach();
        Child target = child("개별 대상");
        Notice notice = publish("<script>alert(1)</script>", "첫 줄\n<img src=x onerror=alert(1)>",
                SELECTED_CHILDREN, target.getId());

        // when: 강사가 개별 공지의 상세 URL을 직접 요청
        String html = mvc.perform(get("/coach/notices/{id}", notice.getId()).with(user(SsamsPrincipal.from(coach))))
                .andExpect(status().isOk())
                .andExpect(view().name("content/detail"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andReturn().getResponse().getContentAsString();

        // then: 본문은 안전한 텍스트로 표시되고 강사 공지 목록으로 돌아감
        assertThat(html).contains("&lt;script&gt;alert(1)&lt;/script&gt;", "첫 줄\n&lt;img src=x onerror=alert(1)&gt;",
                        "href=\"/coach/notices\"", "value=\"/coach/notices/" + notice.getId() + "\"")
                .doesNotContain("<script>alert(1)</script>", "<img src=x onerror=alert(1)>",
                        "/admin/notices", "name=\"audience\"", "/edit", "/delete");
    }

    @Test
    void coachListPaginatesAndRedirectsEmptyOverflowToFirstPage() throws Exception {
        // given: 활성 강사와 페이지당 10개보다 많은 공지 11건
        AppUser coach = coach();
        for (int index = 0; index < 11; index++) {
            publish("강사 페이지 공지 " + index, null, ALL);
        }

        // when: 강사가 첫 페이지·다음 페이지와 빈 초과 페이지를 요청
        String first = mvc.perform(get("/coach/notices").with(user(SsamsPrincipal.from(coach))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String second = mvc.perform(get("/coach/notices").param("page", "1")
                        .with(user(SsamsPrincipal.from(coach))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var overflow = mvc.perform(get("/coach/notices").param("page", "2")
                .with(user(SsamsPrincipal.from(coach))));

        // then: 10개·1개씩 표시하고 현재 페이지 및 이전·다음 링크를 유지하며 초과 요청은 첫 페이지로 이동
        assertThat(first.split("<a class=\"notice-reader-link\"", -1)).hasSize(11);
        assertThat(second.split("<a class=\"notice-reader-link\"", -1)).hasSize(2);
        assertThat(first).contains("href=\"/coach/notices?page=1\"");
        assertThat(second).contains("href=\"/coach/notices?page=0\"", "value=\"/coach/notices?page=1\"");
        overflow.andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/coach/notices?page=0"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "01", "abc", "2147483648", "214748365"})
    void malformedOrUnboundedPageIsBadRequest(String page) throws Exception {
        // given: 활성 강사와 형식 또는 조회 범위를 벗어난 페이지 값
        AppUser coach = coach();

        // when: 잘못된 페이지로 강사 공지 목록을 요청
        var response = mvc.perform(get("/coach/notices").param("page", page)
                .with(user(SsamsPrincipal.from(coach))));

        // then: 페이지 값을 묵시적으로 보정하지 않고 캐시되지 않는 400을 반환
        response.andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"));
    }

    @Test
    void unknownNoticeIsNotFoundWithoutLeakingOtherContent() throws Exception {
        // given: 활성 강사와 존재하는 비공개 대상 공지
        AppUser coach = coach();
        Notice notice = publish("다른 공지 제목", "다른 공지 본문", ALL);

        // when: 존재하지 않는 공지 ID를 요청
        String html = mvc.perform(get("/coach/notices/{id}", Long.MAX_VALUE)
                        .with(user(SsamsPrincipal.from(coach))))
                .andExpect(status().isNotFound())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andReturn().getResponse().getContentAsString();

        // then: 다른 공지의 내용은 응답에 포함되지 않음
        assertThat(html).doesNotContain(notice.getTitle(), notice.getBody());
    }

    @Test
    void anonymousAndParentCannotUseCoachNoticeRoutes() throws Exception {
        // given: 활성 학부모와 전체 공지
        AppUser parent = parent();
        Notice notice = publish("역할 제한 공지", null, ALL);

        // when: 익명 사용자와 학부모가 강사 목록·상세를 요청
        // then: 익명은 로그인으로 이동하고 학부모에게는 403을 반환
        for (String path : List.of("/coach/notices", "/coach/notices/" + notice.getId())) {
            mvc.perform(get(path)).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login"));
            mvc.perform(get(path).with(user(SsamsPrincipal.from(parent))))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void activeAdminCanAlsoReadCoachNoticeRoutes() throws Exception {
        // given: 현재 활성 관리자와 공개된 공지
        AppUser admin = userRepository.saveAndFlush(AppUser.createAdmin(UUID.randomUUID().toString(),
                "{noop}password", "관리자"));
        Notice notice = publish("관리자 조회 공지", "관리자 조회 본문", ALL);

        // when: 관리자가 강사용 공지 목록과 상세를 요청
        var list = mvc.perform(get("/coach/notices").with(user(SsamsPrincipal.from(admin))));
        var detail = mvc.perform(get("/coach/notices/{id}", notice.getId())
                .with(user(SsamsPrincipal.from(admin))));

        // then: 기존 강사 화면 접근 정책대로 관리자에게도 읽기를 허용
        list.andExpect(status().isOk()).andExpect(view().name("content/list"));
        detail.andExpect(status().isOk()).andExpect(view().name("content/detail"));
    }

    @Test
    void staleCoachPrincipalCannotReadAfterRoleChangesToParent() throws Exception {
        // given: 로그인 뒤 DB의 역할이 학부모로 바뀐 기존 강사 로그인 주체
        AppUser coach = coach();
        SsamsPrincipal principal = SsamsPrincipal.from(coach);
        Notice notice = publish("역할 변경 후 차단할 공지", null, ALL);
        jdbc.update("UPDATE app_user SET role = 'PARENT' WHERE id = ?", coach.getId());

        // when: 이전 강사 로그인 주체로 전체 공지 목록과 상세를 요청
        // then: 현재 계정 역할을 다시 확인하여 학부모의 전체 공지 접근을 차단
        for (String path : List.of("/coach/notices", "/coach/notices/" + notice.getId())) {
            mvc.perform(get(path).with(user(principal))).andExpect(status().isForbidden());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUSPENDED", "INVITED"})
    void staleCoachPrincipalCannotReadAfterAccountBecomesInactive(String status) throws Exception {
        // given: 로그인 당시에는 활성 강사였지만 DB 상태가 비활성으로 바뀐 계정
        AppUser coach = coach();
        SsamsPrincipal principal = SsamsPrincipal.from(coach);
        Notice notice = publish("비활성 접근 제한 공지", null, ALL);
        jdbc.update("UPDATE app_user SET status = ? WHERE id = ?", status, coach.getId());

        // when: 이전 로그인 주체로 강사 공지 목록·상세를 요청
        // then: 현재 DB 상태를 다시 확인하여 두 요청 모두 거부
        for (String path : List.of("/coach/notices", "/coach/notices/" + notice.getId())) {
            mvc.perform(get(path).with(user(principal))).andExpect(status().isForbidden());
        }
    }

    @Test
    void coachCannotCreateUpdateOrDeleteNoticesThroughAdminRoutes() throws Exception {
        // given: 활성 강사와 변경하면 안 되는 기존 공지
        AppUser coach = coach();
        Notice notice = publish("유지할 공지", "유지할 내용", ALL);

        // when: 강사가 CSRF 토큰을 포함해 관리자 공지 생성·수정·삭제 URL을 직접 호출
        // then: 모든 변경 요청은 거부되고 기존 공지 한 건의 내용이 유지
        for (String path : List.of("/admin/notices", "/admin/notices/" + notice.getId(),
                "/admin/notices/" + notice.getId() + "/delete")) {
            mvc.perform(post(path).with(user(SsamsPrincipal.from(coach))).with(csrf())
                            .param("title", "변경 시도").param("audience", "ALL")
                            .param("expectedVersion", Long.toString(notice.getVersion())))
                    .andExpect(status().isForbidden());
        }
        assertThat(noticeRepository.count()).isEqualTo(1);
        assertThat(noticeRepository.findById(notice.getId()).orElseThrow().getTitle()).isEqualTo("유지할 공지");
    }

    private AppUser coach() {
        return userRepository.saveAndFlush(AppUser.createCoach(UUID.randomUUID().toString(),
                "{noop}password", "강사"));
    }

    private AppUser parent() {
        AppUser parent = AppUser.createInvitedParent("학부모", null, null);
        parent.completeInvitation(UUID.randomUUID().toString(), "{noop}password");
        return userRepository.saveAndFlush(parent);
    }

    private Child child(String name) {
        return childRepository.saveAndFlush(Child.create(parent(), name));
    }

    private Notice publish(String title, String body, Notice.Audience audience, Long... childIds) {
        return noticeRepository.saveAndFlush(Notice.publish(title, body, audience, List.of(childIds)));
    }
}
