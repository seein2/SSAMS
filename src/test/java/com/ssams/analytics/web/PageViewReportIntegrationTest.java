package com.ssams.analytics.web;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserRole;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.analytics.application.PageViewReportService.ParentActivity;
import com.ssams.analytics.application.PageViewReportService.Report;
import com.ssams.analytics.repository.PageViewRepository.ParentScreenViews;
import com.ssams.auth.security.SsamsPrincipal;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import({TestcontainersConfiguration.class, PageViewReportIntegrationTest.FixedClockConfiguration.class})
@AutoConfigureMockMvc
@SpringBootTest(properties = "ssams.schedule.official-holiday.service-key=")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PageViewReportIntegrationTest {

    private static final String REPORT_URL = "/internal/analytics";

    @Autowired MockMvc mvc;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    private AppUser admin;
    private AppUser otherAdmin;
    private AppUser parent;
    private AppUser secondParent;
    private AppUser suspendedParent;
    private AppUser withdrawnParent;
    private Map<UserRole, AppUser> nonAdmins;

    @BeforeAll
    void createAccounts() {
        admin = users.saveAndFlush(AppUser.createAdmin("report-admin", "{noop}password", "관리자"));
        otherAdmin = users.saveAndFlush(AppUser.createAdmin("other-admin", "{noop}password", "관리자"));
        parent = saveParent("report-parent", "방문한 학부모");
        secondParent = saveParent("report-second-parent", "두 번째 학부모");
        saveParent("report-idle-parent", "미방문 학부모");
        users.saveAndFlush(AppUser.createInvitedParent("초대 대기 학부모", null, null));
        suspendedParent = saveParent("report-suspended-parent", "정지 학부모");
        suspendedParent.suspend();
        users.saveAndFlush(suspendedParent);
        withdrawnParent = saveParent("report-withdrawn-parent", "탈퇴 학부모");
        withdrawnParent.withdraw();
        users.saveAndFlush(withdrawnParent);
        nonAdmins = Map.of(
                UserRole.PARENT, parent,
                UserRole.COACH, users.saveAndFlush(AppUser.createCoach("report-coach", "{noop}password", "코치"))
        );
        jdbc.update("UPDATE app_user SET created_at = ? WHERE role = 'PARENT'",
                LocalDateTime.parse("2026-12-05T14:59:00"));
        AppUser newParent = saveParent("report-new-parent", "다음 날 등록 학부모");
        jdbc.update("UPDATE app_user SET created_at = ? WHERE id = ?",
                LocalDateTime.parse("2026-12-06T15:00:00"), newParent.getId());
    }

    @BeforeEach
    void clearViews() {
        jdbc.update("DELETE FROM page_view");
    }

    @Test
    void selectedDayIncludesParentsRegisteredByThatDayRegardlessOfCurrentStatus() throws Exception {
        // given: 선택일에 방문한 정지·탈퇴 학부모, 미방문 학부모, 시작일과 종료일 자정 경계의 조회
        insertView(parent.getId(), 1, "parent_schedule", "2026-12-05T14:59:59.999999");
        insertView(parent.getId(), 1, "parent_home", "2026-12-05T15:00:00");
        insertView(parent.getId(), 1, "parent_home", "2026-12-05T15:01:00");
        insertView(parent.getId(), 1, "parent_settings", "2026-12-05T15:02:00");
        insertView(parent.getId(), 2, "parent_records", "2026-12-06T14:59:59.999999");
        insertView(parent.getId(), 2, "parent_notice_detail", "2026-12-06T15:00:00");
        insertView(secondParent.getId(), 1, "parent_schedule", "2026-12-05T15:00:01");
        insertView(suspendedParent.getId(), 1, "parent_home", "2026-12-05T16:00:00");
        insertView(withdrawnParent.getId(), 1, "parent_home", "2026-12-05T16:00:00");
        insertView(admin.getId(), 1, "parent_home", "2026-12-05T16:00:00");

        // when: 관리자가 한국 시간 12월 6일 하루를 선택함
        var result = mvc.perform(get(REPORT_URL).with(asAdmin())
                        .param("date", "2026-12-06"))
                .andExpect(status().isOk())
                .andExpect(view().name("analytics/page-views"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andReturn();

        // then: 선택일까지 등록된 학부모의 방문 내역을 현재 상태와 무관하게 보여줌
        Report report = (Report) result.getModelAndView().getModel().get("report");
        assertThat(report.visitedAccounts()).isEqualTo(4);
        assertThat(report.totalAccounts()).isEqualTo(6);
        assertThat(report.parents()).extracting(ParentActivity::name)
                .containsExactlyInAnyOrder("방문한 학부모", "두 번째 학부모", "정지 학부모", "탈퇴 학부모",
                        "미방문 학부모", "초대 대기 학부모");
        assertThat(report.parents()).extracting(ParentActivity::visits).containsExactly(2L, 1L, 1L, 1L, 0L, 0L);
        assertThat(report.parents().getFirst().screens()).containsExactly(
                new ParentScreenViews(parent.getId(), "parent_home", 2),
                new ParentScreenViews(parent.getId(), "parent_records", 1),
                new ParentScreenViews(parent.getId(), "parent_settings", 1)
        );
        assertThat(report.parents()).contains(
                new ParentActivity("정지 학부모", 1, List.of(new ParentScreenViews(suspendedParent.getId(), "parent_home", 1))),
                new ParentActivity("탈퇴 학부모", 1, List.of(new ParentScreenViews(withdrawnParent.getId(), "parent_home", 1)))
        );
        assertThat(report.parents().getLast().screens()).isEmpty();
        assertThat(result.getResponse().getContentAsString())
                .contains("선택일 방문 계정 수", "<strong>4</strong> / <span>6</span>", "홈 2회", "기록 1회", "마이페이지 1회", "조회 없음")
                .doesNotContain("parent_home", "parent_records", "parent_settings", "공지 상세", "다음 날 등록 학부모");
    }

    @Test
    void parentScreenViewsFollowNavigationOrderRegardlessOfViewCount() throws Exception {
        // given: 마이페이지를 가장 많이 조회하고 나머지 화면도 메뉴의 역순으로 조회한 학부모
        insertView(parent.getId(), 1, "parent_settings", "2026-12-05T15:00:00");
        insertView(parent.getId(), 1, "parent_settings", "2026-12-05T15:01:00");
        insertView(parent.getId(), 1, "parent_notice_detail", "2026-12-05T15:02:00");
        insertView(parent.getId(), 1, "parent_notices", "2026-12-05T15:03:00");
        insertView(parent.getId(), 1, "parent_records", "2026-12-05T15:04:00");
        insertView(parent.getId(), 1, "parent_schedule", "2026-12-05T15:05:00");
        insertView(parent.getId(), 1, "parent_home", "2026-12-05T15:06:00");

        // when: 관리자가 해당 날짜를 조회함
        var result = mvc.perform(get(REPORT_URL).with(asAdmin()).param("date", "2026-12-06"))
                .andExpect(status().isOk())
                .andReturn();

        // then: 화면을 고정된 메뉴 순서로 보여주고 화면별 조회 횟수를 유지함
        Report report = (Report) result.getModelAndView().getModel().get("report");
        assertThat(report.parents().getFirst().screens()).extracting(ParentScreenViews::screenCode)
                .containsExactly("parent_home", "parent_schedule", "parent_records", "parent_notices",
                        "parent_notice_detail", "parent_settings");
        assertThat(result.getResponse().getContentAsString()).contains(
                "홈 1회", "스케줄 1회", "기록 1회", "공지 1회", "공지 상세 1회", "마이페이지 2회");
    }

    @Test
    void defaultReportShowsTodayInKoreaWithZeroVisitsForAllParents() throws Exception {
        // given: 한국 시간은 12월 7일이고 기록된 화면 조회는 없음

        // when: 관리자가 날짜를 지정하지 않고 통계 주소를 엶
        var response = mvc.perform(get(REPORT_URL).with(asAdmin()));

        // then: 12월 7일을 선택하고 그날 등록한 학부모도 포함해 방문 0/7을 표시함
        response.andExpect(status().isOk())
                .andExpect(model().attribute("selectedDate", LocalDate.parse("2026-12-07")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("오늘 방문 계정 수")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("<strong>0</strong> / <span>7</span>")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("src=\"/js/page-view-report.js\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("다음 날 등록 학부모")));
    }

    @Test
    void unsupportedDateReturnsFeedbackWithoutReport() throws Exception {
        // given: 통계에서 지원하는 범위보다 이른 날짜

        // when: 관리자가 해당 날짜의 통계를 요청함
        var response = mvc.perform(get(REPORT_URL).with(asAdmin()).param("date", "0999-12-31"));

        // then: 400 응답에 날짜 입력 오류를 표시함
        response.andExpect(status().isBadRequest())
                .andExpect(model().attribute("dateError", true))
                .andExpect(model().attributeDoesNotExist("report"));
    }

    @Test
    void anotherAdminCanReadTheReport() throws Exception {
        // given: 다른 관리자 계정

        // when: 해당 관리자가 통계 주소를 직접 엶
        var response = mvc.perform(get(REPORT_URL).with(user(SsamsPrincipal.from(otherAdmin))));

        // then: 통계 화면을 표시함
        response.andExpect(status().isOk())
                .andExpect(view().name("analytics/page-views"));
    }

    @ParameterizedTest
    @EnumSource(value = UserRole.class, names = {"PARENT", "COACH"})
    void nonAdminCannotReadTheReport(UserRole role) throws Exception {
        // given: 활성 상태인 학부모 또는 코치 계정
        AppUser account = nonAdmins.get(role);

        // when: 해당 계정으로 로그인해 통계 주소를 직접 엶
        var response = mvc.perform(get(REPORT_URL).with(user(SsamsPrincipal.from(account))));

        // then: 403을 반환함
        response.andExpect(status().isForbidden());
    }

    @Test
    void anonymousVisitorNeedsToLogIn() throws Exception {
        // given: 로그인하지 않은 브라우저

        // when: 통계 주소를 직접 엶
        var response = mvc.perform(get(REPORT_URL));

        // then: 로그인 화면으로 이동함
        response.andExpect(status().is3xxRedirection());
    }

    private RequestPostProcessor asAdmin() {
        return user(SsamsPrincipal.from(admin));
    }

    private AppUser saveParent(String loginId, String name) {
        AppUser account = AppUser.createInvitedParent(name, null, null);
        account.completeInvitation(loginId, "{noop}password");
        return users.saveAndFlush(account);
    }

    private void insertView(long userId, long visitNo, String screenCode, String viewedAt) {
        jdbc.update("INSERT INTO page_view (user_id, visit_no, screen_code, viewed_at) VALUES (?, ?, ?, ?)",
                userId, visitNo, screenCode, LocalDateTime.parse(viewedAt));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock reportClock() {
            return Clock.fixed(Instant.parse("2026-12-06T15:30:00Z"), ZoneOffset.UTC);
        }
    }
}
