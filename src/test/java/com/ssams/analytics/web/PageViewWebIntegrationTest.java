package com.ssams.analytics.web;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.analytics.application.PageViewService;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.content.domain.Notice;
import com.ssams.content.repository.NoticeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest(properties = "ssams.schedule.official-holiday.service-key=")
class PageViewWebIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired AppUserRepository users;
    @Autowired ChildRepository children;
    @Autowired NoticeRepository notices;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean PageViewService pageViews;

    private AppUser parent;
    private String home;

    @BeforeEach
    void createFamily() {
        AppUser account = AppUser.createInvitedParent("학부모", null, null);
        account.completeInvitation("page-view-" + UUID.randomUUID(), "{noop}password");
        parent = users.saveAndFlush(account);
        Child child = children.saveAndFlush(Child.create(parent, "학생"));
        home = "/parent/children/" + child.getId();
    }

    @Test
    void successfulParentPagesStoreScreenCodesInOneVisit() throws Exception {
        // given: 로그인한 학부모에게 표시되는 공지 한 건
        Notice notice = notices.saveAndFlush(Notice.publish("수업 공지", "공지 내용", Notice.Audience.ALL, List.of()));

        // when: 학부모가 홈·일정·기록·공지 목록·공지 상세·마이페이지를 차례대로 엶
        for (String url : List.of(
                home + "?stroke=FREESTYLE&distanceM=50", home + "/schedule", home + "/records",
                home + "/notices", home + "/notices/" + notice.getId(), "/settings")) {
            mvc.perform(get(url).with(asParent()))
                    .andExpect(status().isOk())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML));
        }

        // then: 조회 여섯 건이 화면 코드와 동일한 방문 번호로 저장됨
        assertThat(screenCodes()).containsExactly(
                "parent_home", "parent_schedule", "parent_records", "parent_notices", "parent_notice_detail",
                "parent_settings");
        assertThat(jdbc.queryForList("""
                SELECT DISTINCT visit_no FROM page_view WHERE user_id = ?
                """, Long.class, parent.getId())).containsExactly(1L);
    }

    @Test
    void administratorSettingsRequestDoesNotRecordAParentView() throws Exception {
        // given: 로그인한 관리자 계정
        AppUser admin = users.saveAndFlush(AppUser.createAdmin("page-view-admin", "{noop}password", "관리자"));

        // when: 관리자가 마이페이지를 엶
        mvc.perform(get("/settings").with(user(SsamsPrincipal.from(admin))))
                .andExpect(status().isOk());

        // then: 학부모 화면 조회 기록을 남기지 않음
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM page_view WHERE user_id = ?
                """, Long.class, admin.getId())).isZero();
    }

    @Test
    void redirectedNoticePageDoesNotRecordAView() throws Exception {
        // given: 학부모가 열 수 없는 범위의 공지 페이지 번호
        String missingPage = home + "/notices?page=100";

        // when: 목록 첫 페이지로 이동하는 응답을 받음
        mvc.perform(get(missingPage).with(asParent()))
                .andExpect(status().is3xxRedirection());

        // then: 리다이렉트 응답에는 조회 행을 남기지 않음
        assertThat(screenCodes()).isEmpty();
    }

    @Test
    void missingChildPageDoesNotRecordAView() throws Exception {
        // given: 존재하지 않는 자녀의 일정 주소
        String missingSchedule = "/parent/children/" + Long.MAX_VALUE + "/schedule";

        // when: 로그인한 학부모가 해당 주소를 열어 404 응답을 받음
        mvc.perform(get(missingSchedule).with(asParent()))
                .andExpect(status().isNotFound());

        // then: 오류 화면에는 조회 행을 남기지 않음
        assertThat(screenCodes()).isEmpty();
    }

    @Test
    void unauthenticatedPageRequestDoesNotRecordAView() throws Exception {
        // given: 로그인하지 않은 브라우저

        // when: 학부모 홈 주소에 요청해 로그인 화면으로 이동하는 응답을 받음
        mvc.perform(get(home)).andExpect(status().is3xxRedirection());

        // then: 조회 행을 남기지 않음
        assertThat(screenCodes()).isEmpty();
    }

    @Test
    void headRequestDoesNotRecordAView() throws Exception {
        // given: 로그인한 학부모와 정상적으로 열리는 홈 주소

        // when: 브라우저가 페이지의 헤더만 요청함
        mvc.perform(head(home).with(asParent())).andExpect(status().isOk());

        // then: 조회 행을 남기지 않음
        assertThat(screenCodes()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/settings/password", "/manifest.webmanifest", "/actuator/health"})
    void requestsOutsideTrackedScreensDoNotRecordAView(String path) throws Exception {
        // given: 기록 대상에 포함하지 않은 주소

        // when: 로그인한 학부모가 정상 응답을 받음
        mvc.perform(get(path).with(asParent())).andExpect(status().isOk());

        // then: 조회 행을 남기지 않음
        assertThat(screenCodes()).isEmpty();
    }

    @Test
    void analyticsWriteFailurePreservesPageResponse() throws Exception {
        // given: 화면 조회 이력을 저장하는 DB 작업이 실패함
        doThrow(new DataAccessResourceFailureException("page_view unavailable"))
                .when(pageViews).recordPageView(parent.getId(), "parent_home");

        // when: 로그인한 학부모가 홈을 엶
        var result = mvc.perform(get(home).with(asParent()));

        // then: 홈은 정상적으로 표시되고 조회 이력은 저장되지 않음
        result.andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML));
        assertThat(screenCodes()).isEmpty();
    }

    private RequestPostProcessor asParent() {
        return user(SsamsPrincipal.from(parent));
    }

    private List<String> screenCodes() {
        return jdbc.queryForList("""
                SELECT screen_code FROM page_view WHERE user_id = ? ORDER BY id
                """, String.class, parent.getId());
    }
}
