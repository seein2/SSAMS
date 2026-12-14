package com.ssams.child.web.admin;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.application.ChildManagementService;
import com.ssams.child.application.ParentChildDashboardService;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import com.ssams.swim.repository.SwimRecordRepository;
import com.ssams.swim.web.SwimRecordGraph;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import org.springframework.test.web.servlet.MvcResult;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import({
        TestcontainersConfiguration.class,
        AdminChildManagementWebIntegrationTest.FixedClockConfiguration.class
})
@AutoConfigureMockMvc
@SpringBootTest
@DisplayName("관리자 학생 관리 웹 통합 테스트")
class AdminChildManagementWebIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 10);

    @Autowired
    MockMvc mockMvc;

    @Autowired
    ChildManagementService childManagementService;

    @Autowired
    ParentChildDashboardService parentChildDashboardService;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    AccountInvitationRepository invitationRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    RecurringLessonRepository lessonRepository;

    @Autowired
    RecurringLessonParticipationRepository participationRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    SwimRecordRepository swimRecords;

    @BeforeEach
    void cleanDatabase() {
        swimRecords.deleteAllInBatch();
        jdbcTemplate.update("DELETE FROM schedule_event_target");
        jdbcTemplate.update("DELETE FROM schedule_event");
        jdbcTemplate.update("DELETE FROM facility_closure");
        jdbcTemplate.update("DELETE FROM recurring_lesson_occurrence");
        participationRepository.deleteAllInBatch();
        jdbcTemplate.update("DELETE FROM recurring_lesson_weekday");
        lessonRepository.deleteAllInBatch();
        invitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @Test
    @DisplayName("학생 관리 목록은 대표 학부모를 표시하고 INACTIVE 항목을 구분한다")
    void listShowsRepresentativeParentAndDistinguishesInactiveItems()
            throws Exception {
        // given: 서로 다른 학부모와 현재 수강·미래 참여·종료 이력을 둔 ACTIVE·INACTIVE 학생
        AppUser activeParent = saveActiveParent(
                "list.active.parent",
                "활성 학생 학부모",
                "010-1111-1111",
                "active-list@example.test"
        );
        AppUser invitedParent = appUserRepository.saveAndFlush(
                AppUser.createInvitedParent(
                        "비활성 학생 학부모",
                        "010-2222-2222",
                        "inactive-list@example.test"
                )
        );
        Child activeChild = childRepository.saveAndFlush(
                Child.create(activeParent, "가람", ChildStatus.ACTIVE, SwimLevel.BLUE)
        );
        Child inactiveChild = childRepository.saveAndFlush(
                Child.create(invitedParent, "나래", ChildStatus.INACTIVE, SwimLevel.RED)
        );
        saveParticipation(
                activeChild,
                saveLesson(LocalTime.of(17, 0), TODAY.minusMonths(1), null, DayOfWeek.MONDAY),
                TODAY.minusDays(5),
                null
        );
        saveParticipation(
                activeChild,
                saveLesson(LocalTime.of(18, 0), TODAY.minusMonths(1), null, DayOfWeek.TUESDAY),
                TODAY.plusDays(2),
                null
        );
        saveParticipation(
                activeChild,
                saveLesson(
                        LocalTime.of(20, 0),
                        TODAY.minusMonths(2),
                        TODAY.minusDays(1),
                        DayOfWeek.WEDNESDAY
                ),
                TODAY.minusMonths(2),
                null
        );

        // when: 관리자가 학생 관리 목록을 조회
        MvcResult result = mockMvc.perform(get("/admin/children").with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/list"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();

        // then: 이름·상태·대표 학부모가 보이고 수영 단계·연락처·수업은 숨겨지며 INACTIVE 행이 구분됨
        String html = result.getResponse().getContentAsString();
        assertThat(html)
                .contains(
                        "가람",
                        "나래",
                        "활성",
                        "비활성",
                        "child-search.js",
                        "dashboard-card-detail",
                        "활성 학생 학부모",
                        "비활성 학생 학부모",
                        "대표 학부모",
                        "href=\"/admin/children/new\"",
                        "class=\"child-management-link\"",
                        "href=\"/admin/children/" + inactiveChild.getId() + "\"",
                        "child-management-item--inactive"
                )
                .doesNotContain(
                        "swim-level-indicator",
                        "010-1111-1111",
                        "010-2222-2222",
                        "active-list@example.test",
                        "inactive-list@example.test",
                        "활성·비활성 학생의 이름, 상태, 현재 수영 단계를 한눈에 확인합니다.",
                        "현재·예정 수업",
                        "수강 중",
                        "참여 예정",
                        "수강 이력",
                        "17:00",
                        "18:00",
                        "20:00",
                        "<table"
                );
        assertThat(html).containsSubsequence(
                "href=\"/admin/children/" + activeChild.getId() + "\"",
                "child-management-item--inactive",
                "href=\"/admin/children/" + inactiveChild.getId() + "\""
        );
    }

    @Test
    @DisplayName("학생 목록은 검색어와 선택한 상태를 실시간 검색 폼에 표시한다")
    void listRendersNameStatusAndSubmitInOneSearchForm() throws Exception {
        // given: 검색 폼과 학생 목록을 표시할 등록 학생
        saveManagedChild(
                "form",
                "검색 폼 학생",
                ChildStatus.ACTIVE,
                SwimLevel.YELLOW
        );

        // when: 관리자가 이름·상태 검색 조건으로 학생 목록을 조회
        MvcResult result = mockMvc.perform(get("/admin/children")
                        .with(admin())
                        .param("name", "검색")
                        .param("status", "ACTIVE"))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/list"))
                .andReturn();

        // then: 기존 검색 주소의 이름과 선택 상태를 유지하고 상태 선택지를 모두 표시
        assertThat(result.getResponse().getContentAsString())
                .contains(
                        "action=\"/admin/children\"",
                        "method=\"get\"",
                        "role=\"search\"",
                        "type=\"search\"",
                        "name=\"name\"",
                        "name=\"status\"",
                        "value=\"검색\"",
                        "value=\"ACTIVE\"",
                        "value=\"INACTIVE\"",
                        "checked=\"checked\"",
                        "type=\"radio\"",
                        ">전체</span>",
                        "data-filtered=\"true\""
                )
                .doesNotContain("초기화", "Clear filters");
    }

    @Test
    @DisplayName("이름 검색은 앞뒤 공백을 제거한 부분 일치로 필터링한다")
    void listSearchesByStrippedPartialName() throws Exception {
        // given: 이름에 '민'을 포함한 학생 두 명과 포함하지 않은 학생
        saveManagedChild("minjun", "김민준", ChildStatus.ACTIVE, SwimLevel.BLUE);
        saveManagedChild("minseo", "박민서", ChildStatus.INACTIVE, SwimLevel.RED);
        saveManagedChild("seojun", "이서준", ChildStatus.ACTIVE, SwimLevel.WHITE);

        // when: 관리자가 앞뒤 공백이 있는 '민' 이름 조건으로 검색
        MvcResult result = mockMvc.perform(get("/admin/children")
                        .with(admin())
                        .param("name", "  민  "))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/list"))
                .andReturn();

        // then: 정규화한 부분 일치 조건의 두 학생만 보이고 검색어도 정규화됨
        assertThat(result.getResponse().getContentAsString())
                .contains("김민준", "박민서", "value=\"민\"")
                .doesNotContain("이서준", "value=\"  민  \"");
    }

    @Test
    @DisplayName("학생 상태 검색은 선택한 상태의 학생만 필터링한다")
    void listFiltersByStatus() throws Exception {
        // given: ACTIVE와 INACTIVE 상태인 학생이 각각 등록된 목록
        saveManagedChild("status-active", "푸른 검색 학생", ChildStatus.ACTIVE, SwimLevel.BLUE);
        saveManagedChild(
                "status-inactive",
                "붉은 검색 학생",
                ChildStatus.INACTIVE,
                SwimLevel.RED
        );

        // when: 관리자가 INACTIVE 상태로 학생 목록을 검색
        MvcResult result = mockMvc.perform(get("/admin/children")
                        .with(admin())
                        .param("status", "INACTIVE"))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/list"))
                .andReturn();

        // then: INACTIVE 학생만 표시되고 ACTIVE 학생은 표시되지 않음
        assertThat(result.getResponse().getContentAsString())
                .contains("붉은 검색 학생", "child-management-item--inactive")
                .doesNotContain("푸른 검색 학생");
    }

    @Test
    @DisplayName("이름과 상태 검색은 AND 조건으로 필터링한다")
    void listCombinesNameAndStatusWithAndCondition() throws Exception {
        // given: 이름 부분 일치와 상태 조건의 일부만 겹치는 세 학생
        saveManagedChild("and-active", "김민준", ChildStatus.ACTIVE, SwimLevel.BLUE);
        saveManagedChild("and-inactive", "박민서", ChildStatus.INACTIVE, SwimLevel.RED);
        saveManagedChild("and-other", "이서준", ChildStatus.ACTIVE, SwimLevel.WHITE);

        // when: 관리자가 '민' 이름과 ACTIVE 상태를 함께 지정해 검색
        MvcResult result = mockMvc.perform(get("/admin/children")
                        .with(admin())
                        .param("name", "민")
                        .param("status", "ACTIVE"))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/list"))
                .andReturn();

        // then: 두 조건을 모두 만족하는 학생만 표시됨
        assertThat(result.getResponse().getContentAsString())
                .contains("김민준")
                .doesNotContain("박민서", "이서준");
    }

    @Test
    @DisplayName("검색 결과가 없으면 전용 문구만 표시한다")
    void listShowsFilteredEmptyMessageWithoutResetWhenSearchHasNoMatches()
            throws Exception {
        // given: 검색어와 일치하지 않는 학생은 등록된 상태
        saveManagedChild("empty", "가람", ChildStatus.ACTIVE, SwimLevel.YELLOW);

        // when: 관리자가 일치하는 학생이 없는 이름으로 검색
        MvcResult result = mockMvc.perform(get("/admin/children")
                        .with(admin())
                        .param("name", "없는 학생"))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/list"))
                .andReturn();

        // then: 일반 미등록 안내 대신 검색 결과 전용 문구만 표시되고 초기화는 없음
        assertThat(result.getResponse().getContentAsString())
                .contains("검색 조건에 맞는 학생이 없습니다.")
                .doesNotContain("등록된 학생이 없습니다.", "가람", "초기화");
    }

    @Test
    @DisplayName("지원하지 않는 학생 상태 검색은 400을 반환한다")
    void listRejectsInvalidStatusWithBadRequest() throws Exception {
        // given: ChildStatus에 정의되지 않은 상태 검색 값
        String invalidStatus = "UNKNOWN";

        // when: 관리자가 잘못된 Enum 상태로 학생 목록을 요청
        MvcResult result = mockMvc.perform(get("/admin/children")
                        .with(admin())
                        .param("status", invalidStatus))
                .andReturn();

        // then: Spring Enum 바인딩 실패로 400 Bad Request가 반환됨
        assertThat(result.getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    @DisplayName("학생 상세는 배정 후보와 수강 중만 표시하고 예정·종료 이력은 숨긴다")
    void detailShowsCandidatesAndActiveLessonsWithoutPlannedOrEndedHistory()
            throws Exception {
        // given: 배정 후보와 수강 중·미래 참여·종료 이력이 각각 있는 ACTIVE 학생
        AppUser parent = saveActiveParent(
                "detail.lesson.parent",
                "상세 수업 학부모",
                null,
                null
        );
        Child child = childRepository.saveAndFlush(Child.create(parent, "상세 수업 학생"));
        RecurringLesson activeLesson = saveLesson(
                LocalTime.of(16, 10),
                TODAY.minusMonths(1),
                null,
                DayOfWeek.MONDAY
        );
        RecurringLesson plannedLesson = saveLesson(
                LocalTime.of(17, 20),
                TODAY.minusMonths(1),
                null,
                DayOfWeek.TUESDAY
        );
        RecurringLesson endedLesson = saveLesson(
                LocalTime.of(18, 30),
                TODAY.minusMonths(2),
                TODAY.minusDays(1),
                DayOfWeek.WEDNESDAY
        );
        RecurringLesson candidateLesson = saveLesson(
                LocalTime.of(19, 40),
                TODAY.minusWeeks(1),
                null,
                DayOfWeek.THURSDAY
        );
        RecurringLessonParticipation activeParticipation = saveParticipation(
                child,
                activeLesson,
                TODAY.minusDays(5),
                null
        );
        saveParticipation(
                child,
                plannedLesson,
                TODAY.plusDays(2),
                null
        );
        saveParticipation(child, endedLesson, TODAY.minusMonths(2), null);

        // when: 관리자가 해당 학생 상세를 조회
        MvcResult result = mockMvc.perform(get(
                        "/admin/children/{childId}", child.getId())
                        .with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/detail"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();

        // then: 배정 후보와 수강 중 상태·즉시 종료 동작만 표시하고 예정·종료 이력은 숨김
        assertThat(result.getResponse().getContentAsString())
                .contains(
                        "id=\"lessons\"",
                        "action=\"/admin/children/" + child.getId()
                                + "/lesson-participations\"",
                        "value=\"" + candidateLesson.getId() + "\"",
                        "id=\"lessons\"",
                        "id=\"child-active-lessons-heading\"",
                        "수강 중",
                        "16:10",
                        "19:40",
                        "href=\"/admin/schedule/lessons/" + activeLesson.getId() + "\"",
                        "/participations/" + activeParticipation.getId() + "/end",
                        "aria-describedby=\"child-participation-label-"
                                + activeParticipation.getId() + "\"",
                        "오늘 날짜로 이 학생의 수강을 종료할까요?",
                        "name=\"_csrf\"",
                        "data-submit-once"
                )
                .doesNotContain(
                        "href=\"#child-parent-heading\"",
                        "href=\"#lessons\"",
                        "id=\"child-planned-lessons-heading\"",
                        "id=\"child-ended-lessons-heading\"",
                        "참여 예정",
                        "수강 이력",
                        "17:20",
                        "18:30",
                        "href=\"/admin/schedule/lessons/" + plannedLesson.getId() + "\"",
                        "href=\"/admin/schedule/lessons/" + endedLesson.getId() + "\"",
                        "name=\"lastLessonDate\""
                );
    }

    @Test
    @DisplayName("학생 상세·수정은 학부모 정보를 읽기 전용으로 표시하고 초대 대기 상세만 재발급한다")
    void detailAndEditShowReadOnlyParentAndOnlyDetailOffersInvitationAction()
            throws Exception {
        // given: 연락처가 있는 INVITED 학부모의 학생과 ACTIVE 학부모의 학생
        AppUser invitedParent = appUserRepository.saveAndFlush(
                AppUser.createInvitedParent(
                        "초대 대기 학부모",
                        "010-3333-3333",
                        "invited-detail@example.test"
                )
        );
        Child invitedChild = childRepository.saveAndFlush(
                Child.create(invitedParent, "초대 학생")
        );
        AppUser activeParent = saveActiveParent(
                "private.parent.login",
                "활성 학부모",
                "010-4444-4444",
                "active-detail@example.test"
        );
        Child activeChild = childRepository.saveAndFlush(
                Child.create(activeParent, "활성 학생")
        );

        // when: 관리자가 두 학생의 상세를 각각 조회
        MvcResult invitedResult = mockMvc.perform(get(
                        "/admin/children/{childId}", invitedChild.getId())
                        .with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/detail"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();
        MvcResult activeResult = mockMvc.perform(get(
                        "/admin/children/{childId}", activeChild.getId())
                        .with(admin()))
                .andExpect(status().isOk())
                .andReturn();
        MvcResult editResult = mockMvc.perform(get(
                        "/admin/children/{childId}/edit", invitedChild.getId())
                        .with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/edit"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();

        // then: 이름·상태·전화·이메일은 읽기 전용이고 재발급은 INVITED 상세에만 CSRF와 함께 제공됨
        String invitedHtml = invitedResult.getResponse().getContentAsString();
        String reissueAction = "/admin/parents/" + invitedParent.getId()
                + "/invitations/reissue";
        assertThat(invitedHtml)
                .contains(
                        "href=\"/css/admin-app.css\"",
                        "href=\"/css/admin-child.css\"",
                        "admin-page-heading",
                        "child-detail-grid",
                        "초대 대기 학부모",
                        "010-3333-3333",
                        "invited-detail@example.test",
                        "초대 대기",
                        "action=\"" + reissueAction + "\"",
                        "name=\"returnChildId\" value=\"" + invitedChild.getId() + "\"",
                        "name=\"_csrf\"",
                        "data-confirm-message=\"현재 사용할 수 있는 기존 초대 코드를 모두 무효화하고",
                        "학생 정보 수정"
                )
                .doesNotContain(
                        "loginId",
                        "password",
                        "계정 #",
                        "학생 기본정보와 현재 수강 중인 반복수업을 확인합니다.",
                        "재발급하면 현재 사용할 수 있는 모든 기존 초대 코드가"
                );
        assertThat(activeResult.getResponse().getContentAsString())
                .contains("활성 학부모", "010-4444-4444", "active-detail@example.test")
                .doesNotContain(
                        "private.parent.login",
                        "/admin/parents/" + activeParent.getId() + "/invitations/reissue"
                );
        assertThat(editResult.getResponse().getContentAsString())
                .contains(
                        "href=\"/css/admin-app.css\"",
                        "href=\"/css/admin-child.css\"",
                        "admin-page-heading",
                        "child-edit-layout",
                        "초대 대기 학부모",
                        "010-3333-3333",
                        "invited-detail@example.test",
                        "name=\"name\"",
                        "name=\"status\"",
                        "name=\"swimLevel\""
                )
                .doesNotContain(
                        "name=\"representativeParentName\"",
                        "name=\"representativeParentPhone\"",
                        "name=\"representativeParentEmail\"",
                        reissueAction,
                        "학생 기본정보만 수정합니다.",
                        "비활성으로 바꿔도 기존 수강",
                        "대표 학부모 정보는 이 화면에서 변경할 수 없습니다."
                );
    }

    @Test
    @DisplayName("학생 정보 수정은 공백 정규화 후 저장하고 학부모와 참여 이력을 유지한다")
    void updateNormalizesNameAndPreservesParentAndParticipation() throws Exception {
        // given: 대표 학부모와 진행 중 참여가 있는 ACTIVE 학생 및 앞뒤 공백을 포함한 100자 이름
        AppUser parent = saveActiveParent(
                "update.parent",
                "수정 유지 학부모",
                "010-5555-5555",
                "update-parent@example.test"
        );
        Child child = childRepository.saveAndFlush(Child.create(parent, "수정 전 학생"));
        saveParticipation(
                child,
                saveLesson(LocalTime.of(17, 30), TODAY.minusDays(10), null, DayOfWeek.FRIDAY),
                TODAY.minusDays(5),
                null
        );
        long participationCount = participationRepository.count();
        String normalizedName = "가".repeat(100);

        // when: 관리자가 이름·상태·수영 단계를 수정
        mockMvc.perform(post("/admin/children/{childId}", child.getId())
                        .with(admin())
                        .with(csrf())
                        .param("name", "  " + normalizedName + "  ")
                        .param("status", "INACTIVE")
                        .param("swimLevel", "BLACK"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/children/" + child.getId()))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));

        // then: 정규화한 세 필드만 바뀌고 대표 학부모와 참여 행은 그대로 유지됨
        var updated = childManagementService.find(child.getId());
        assertThat(updated.name()).isEqualTo(normalizedName);
        assertThat(updated.status()).isEqualTo(ChildStatus.INACTIVE);
        assertThat(updated.swimLevel()).isEqualTo(SwimLevel.BLACK);
        assertThat(updated.representativeParentId()).isEqualTo(parent.getId());
        assertThat(updated.representativeParentName()).isEqualTo("수정 유지 학부모");
        assertThat(participationRepository.count()).isEqualTo(participationCount);
        var parentDashboard = parentChildDashboardService.findDashboard(
                parent.getId(),
                child.getId()
        );
        assertThat(parentDashboard.selectedChildName()).isEqualTo(normalizedName);
        assertThat(parentDashboard.selectedChildSwimLevel()).isEqualTo(SwimLevel.BLACK);
        assertThat(parentDashboard.selectableChildren())
                .singleElement()
                .satisfies(summary -> {
                    assertThat(summary.name()).isEqualTo(normalizedName);
                    assertThat(summary.swimLevel()).isEqualTo(SwimLevel.BLACK);
                });
    }

    @Test
    @DisplayName("잘못된 수정 입력은 오류와 입력값을 표시하고 저장하지 않는다")
    void invalidUpdateRedisplaysAccessibleErrorsWithoutSaving() throws Exception {
        // given: 기존 이름·상태·수영 단계가 저장된 학생
        AppUser parent = saveActiveParent(
                "invalid.parent",
                "검증 학부모",
                null,
                null
        );
        Child child = childRepository.saveAndFlush(
                Child.create(parent, "검증 학생", ChildStatus.ACTIVE, SwimLevel.YELLOW)
        );

        // when: 빈 이름과 존재하지 않는 Enum 값을 제출
        MvcResult result = mockMvc.perform(post("/admin/children/{childId}", child.getId())
                        .with(admin())
                        .with(csrf())
                        .param("name", "   ")
                        .param("status", "BROKEN")
                        .param("swimLevel", "BLUE"))
                .andExpect(status().isOk())
                .andExpect(view().name("child/admin/edit"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();

        // then: 오류 요약과 필드 연결이 제공되고 기존 값은 변경되지 않음
        assertThat(result.getResponse().getContentAsString())
                .contains(
                        "id=\"child-edit-error-summary\"",
                        "tabindex=\"-1\"",
                        "id=\"name-error\"",
                        "aria-invalid=\"true\"",
                        "학생 상태를 다시 선택해 주세요."
                );
        var unchanged = childManagementService.find(child.getId());
        assertThat(unchanged.name()).isEqualTo("검증 학생");
        assertThat(unchanged.status()).isEqualTo(ChildStatus.ACTIVE);
        assertThat(unchanged.swimLevel()).isEqualTo(SwimLevel.YELLOW);
    }

    @Test
    void administratorCanFilterRecentRecordsOfAnInactiveStudent() throws Exception {
        // given: 비활성 학생의 기간 안팎 배영 100m 기록과 다른 학생의 기록
        AppUser parent = saveActiveParent("graph.parent", "기록 학부모", null, null);
        AppUser actor = appUserRepository.saveAndFlush(AppUser.createAdmin("graph.admin", "{noop}password", "관리자"));
        Child selected = childRepository.saveAndFlush(Child.create(parent, "비활성 학생", ChildStatus.INACTIVE, SwimLevel.BLUE));
        Child sibling = childRepository.saveAndFlush(Child.create(parent, "다른 학생"));
        swimRecords.saveAllAndFlush(Set.of(
                SwimRecord.create(selected.getId(), TODAY.minusMonths(3), SwimStroke.BACKSTROKE, 100, 65_000, actor.getId()),
                SwimRecord.create(selected.getId(), TODAY, SwimStroke.BACKSTROKE, 100, 64_000, actor.getId()),
                SwimRecord.create(selected.getId(), TODAY.minusMonths(3).minusDays(1), SwimStroke.BACKSTROKE, 100, 63_000, actor.getId()),
                SwimRecord.create(selected.getId(), TODAY, SwimStroke.FREESTYLE, 50, 32_000, actor.getId()),
                SwimRecord.create(sibling.getId(), TODAY, SwimStroke.BACKSTROKE, 100, 62_000, actor.getId())
        ));

        // when: 관리자가 학생 상세에서 배영 100m를 선택
        var result = mockMvc.perform(get("/admin/children/{childId}", selected.getId()).with(admin())
                        .param("stroke", "BACKSTROKE").param("distanceM", "100"))
                .andExpect(status().isOk()).andReturn();

        // then: 해당 학생의 선택 조건과 기간에 해당하는 두 기록을 그래프에 표시함
        var graph = (SwimRecordGraph) result.getModelAndView().getModel().get("recordGraph");
        assertThat(graph.points()).extracting(SwimRecordGraph.Point::time).containsExactly("1:05.00", "1:04.00");
        assertThat(result.getResponse().getContentAsString())
                .contains("data-record-filters-auto-submit", "record-filters.js", "child-record-graph-title", "<polyline");
    }

    @Test
    void invalidGraphDistanceReturnsBadRequest() throws Exception {
        // given: 등록된 학생
        AppUser parent = saveActiveParent("invalid.graph.parent", "학부모", null, null);
        Child child = childRepository.saveAndFlush(Child.create(parent, "학생"));

        // when: 관리자가 지원하지 않는 거리로 기록을 요청
        var response = mockMvc.perform(get("/admin/children/{childId}", child.getId())
                .with(admin()).param("distanceM", "30"));

        // then: 잘못된 요청으로 처리함
        response.andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("학생 관리·상세·수정은 ADMIN 전용이고 수정에는 CSRF가 필요하다")
    void endpointsRequireAdminAndUpdateRequiresCsrf() throws Exception {
        // given: 수정 대상 학생과 ADMIN이 아닌 학부모·코치 사용자
        AppUser parent = saveActiveParent("secure.parent", "보안 학부모", null, null);
        Child child = childRepository.saveAndFlush(Child.create(parent, "보안 학생"));

        // when: 목록·상세·수정 조회와 수정 POST를 권한 또는 CSRF 없이 요청
        mockMvc.perform(get("/admin/children"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
        mockMvc.perform(get("/admin/children/{childId}", child.getId())
                        .with(user("coach").roles("COACH")))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
        mockMvc.perform(get("/admin/children/{childId}", child.getId())
                        .with(user("parent").roles("PARENT")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/admin/children/{childId}/edit", child.getId())
                        .with(user("coach").roles("COACH")))
                .andExpect(status().isForbidden());
        mockMvc.perform(validUpdate(child).with(admin()))
                .andExpect(status().isForbidden());
        mockMvc.perform(validUpdate(child)
                        .with(user("coach").roles("COACH"))
                        .with(csrf()))
                .andExpect(status().isForbidden());

        // then: 학생 정보는 기존 값으로 유지되고 ADMIN+CSRF 요청만 허용됨
        assertThat(childManagementService.find(child.getId()).name()).isEqualTo("보안 학생");
        mockMvc.perform(validUpdate(child).with(admin()).with(csrf()))
                .andExpect(status().is3xxRedirection());
        assertThat(childManagementService.find(child.getId()).name()).isEqualTo("변경 학생");
    }

    @Test
    @DisplayName("없는 학생 상세와 수정 화면은 캐시되지 않는 동일한 404를 반환한다")
    void missingChildPagesReturnNoStoreNotFound() throws Exception {
        // given: 존재하지 않는 양수 학생 ID
        long missingId = Long.MAX_VALUE;

        // when: 관리자가 해당 학생의 상세와 수정 화면을 요청
        MvcResult detail = mockMvc.perform(get("/admin/children/{childId}", missingId)
                        .with(admin()))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"))
                .andReturn();
        MvcResult edit = mockMvc.perform(get("/admin/children/{childId}/edit", missingId)
                        .with(admin()))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"))
                .andReturn();

        // then: 두 응답 모두 민감 화면 캐시를 막고 요청 ID를 본문에 노출하지 않음
        assertThat(detail.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(edit.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(detail.getResponse().getContentAsString()).doesNotContain(String.valueOf(missingId));
        assertThat(edit.getResponse().getContentAsString()).doesNotContain(String.valueOf(missingId));
    }

    @Test
    @DisplayName("학생 수정 Form 문자열 표현은 학생 이름을 노출하지 않는다")
    void editFormToStringRedactsStudentName() {
        // given: 개인정보인 학생 이름과 수정할 상태·단계가 담긴 Form
        ChildEditForm form = new ChildEditForm();
        form.setName("로그에 남으면 안 되는 학생");
        form.setHealthNote("민감한 학생 메모");
        form.setStatus(ChildStatus.INACTIVE);
        form.setSwimLevel(SwimLevel.RED);

        // when: Form의 문자열 표현을 생성
        String rendered = form.toString();

        // then: 이름은 가려지고 민감하지 않은 Enum 값만 진단 정보로 남음
        assertThat(rendered)
                .contains("name=[REDACTED]", "status=INACTIVE", "swimLevel=RED")
                .doesNotContain("로그에 남으면 안 되는 학생", "민감한 학생 메모");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "기존 메모"})
    @DisplayName("학생 메모를 신규 저장하거나 수정하면 상세와 수정 화면에서 안전하게 다시 표시한다")
    void savesAndReloadsStudentNote(String previousNote) throws Exception {
        // given: 메모가 없거나 기존 메모가 있는 학생
        Child child = Child.create(saveActiveParent("note.parent", "학부모", null, null), "메모 학생");
        child.changeHealthNote(previousNote);
        childRepository.saveAndFlush(child);
        String note = "첫째 줄\n<script>alert(1)</script>";

        // when: 관리자가 여러 줄과 HTML 문자가 포함된 메모를 저장
        mockMvc.perform(post("/admin/children/{childId}", child.getId()).with(admin()).with(csrf())
                        .param("name", child.getName()).param("status", "ACTIVE")
                        .param("swimLevel", "UNASSESSED").param("healthNote", note))
                .andExpect(redirectedUrl("/admin/children/" + child.getId()));

        // then: DB에 저장되고 상세·수정 화면에서 줄바꿈을 유지한 안전한 텍스트로 표시
        assertThat(childManagementService.find(child.getId()).healthNote()).isEqualTo(note);
        for (String suffix : new String[]{"", "/edit"}) {
            String html = mockMvc.perform(get("/admin/children/" + child.getId() + suffix).with(admin()))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(html).contains("학생 메모", "첫째 줄\n&lt;script&gt;alert(1)&lt;/script&gt;")
                    .doesNotContain("<script>alert(1)</script>");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " \n\t "})
    @DisplayName("메모를 비우면 저장된 메모를 삭제하고 상세에서 빈 상태를 표시한다")
    void blankNoteClearsStoredNote(String input) throws Exception {
        // given: 기존 학생 메모
        Child child = Child.create(saveActiveParent("clear.parent", "학부모", null, null), "메모 학생");
        child.changeHealthNote("기존 메모");
        childRepository.saveAndFlush(child);

        // when: 빈 값 또는 공백만으로 메모를 수정
        mockMvc.perform(post("/admin/children/{childId}", child.getId()).with(admin()).with(csrf())
                        .param("name", child.getName()).param("status", "ACTIVE")
                        .param("swimLevel", "UNASSESSED").param("healthNote", input))
                .andExpect(redirectedUrl("/admin/children/" + child.getId()));

        // then: 메모를 NULL로 저장하고 상세 화면에 미등록 문구를 표시
        assertThat(childManagementService.find(child.getId()).healthNote()).isNull();
        String html = mockMvc.perform(get("/admin/children/{childId}", child.getId()).with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(html).contains("등록된 메모가 없습니다.").doesNotContain("기존 메모");
    }

    @Test
    @DisplayName("1,000자를 넘는 메모는 오류와 입력값을 유지하고 기존 정보를 보존한다")
    void oversizedNoteIsRejectedWithoutSaving() throws Exception {
        // given: 기존 메모와 이름을 가진 학생
        Child child = Child.create(saveActiveParent("long.parent", "학부모", null, null), "기존 학생");
        child.changeHealthNote("보존할 메모");
        childRepository.saveAndFlush(child);
        String note = "가".repeat(1001);

        // when: 1,001자 메모와 변경된 이름을 제출
        String html = mockMvc.perform(post("/admin/children/{childId}", child.getId()).with(admin()).with(csrf())
                        .param("name", "변경 학생").param("status", "ACTIVE")
                        .param("swimLevel", "UNASSESSED").param("healthNote", note))
                .andExpect(status().isOk()).andExpect(view().name("child/admin/edit"))
                .andReturn().getResponse().getContentAsString();

        // then: 오류와 입력값을 다시 표시하고 저장된 이름과 메모는 유지
        assertThat(html).contains("학생 메모는 1,000자 이하로 입력해 주세요.", note, "healthNote-error");
        var unchanged = childManagementService.find(child.getId());
        assertThat(unchanged.name()).isEqualTo("기존 학생");
        assertThat(unchanged.healthNote()).isEqualTo("보존할 메모");
    }

    private AppUser saveActiveParent(
            String loginId,
            String name,
            String phone,
            String email
    ) {
        AppUser parent = AppUser.createInvitedParent(name, phone, email);
        parent.completeInvitation(loginId, "{noop}parent-password");
        return appUserRepository.saveAndFlush(parent);
    }

    private Child saveManagedChild(
            String accountSuffix,
            String childName,
            ChildStatus status,
            SwimLevel swimLevel
    ) {
        AppUser parent = saveActiveParent(
                "search." + accountSuffix,
                childName + " 학부모",
                null,
                null
        );
        return childRepository.saveAndFlush(Child.create(
                parent,
                childName,
                status,
                swimLevel
        ));
    }

    private RecurringLesson saveLesson(
            LocalTime startTime,
            LocalDate startDate,
            LocalDate endDate,
            DayOfWeek weekday
    ) {
        RecurringLesson lesson = RecurringLesson.create(
                startDate,
                startTime,
                Set.of(weekday)
        );
        if (endDate != null) {
            lesson.closeOn(endDate);
        }
        return lessonRepository.saveAndFlush(lesson);
    }

    private RecurringLessonParticipation saveParticipation(
            Child child,
            RecurringLesson lesson,
            LocalDate startDate,
            LocalDate endDate
    ) {
        return participationRepository.saveAndFlush(
                RecurringLessonParticipation.create(
                        lesson,
                        child.getId(),
                        startDate,
                        endDate
                )
        );
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
    validUpdate(Child child) {
        return post("/admin/children/{childId}", child.getId())
                .param("name", "변경 학생")
                .param("status", "ACTIVE")
                .param("swimLevel", "BLUE");
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor admin() {
        return user("admin").roles("ADMIN");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2026-09-09T15:30:00Z"), ZoneOffset.UTC);
        }
    }
}
