package com.ssams.child.web.admin;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasProperty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import({
        TestcontainersConfiguration.class,
        AdminChildLessonWebIntegrationTest.FixedClockConfiguration.class
})
@AutoConfigureMockMvc
@SpringBootTest
@DisplayName("관리자 학생 중심 수업 관리 웹 통합 테스트")
class AdminChildLessonWebIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 10);

    @Autowired
    MockMvc mockMvc;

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

    @BeforeEach
    void cleanDatabase() {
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
    @DisplayName("학생 상세에서 비수업 요일 시작일을 그대로 사용해 수업을 배정한다")
    void assignmentKeepsManuallySelectedNonLessonWeekday() throws Exception {
        // given: 목요일인 오늘과 월요일에 반복하는 진행 중 수업을 선택할 ACTIVE 학생
        Child child = saveChild("배정 학생", ChildStatus.ACTIVE);
        RecurringLesson lesson = saveLesson(LocalTime.of(17, 0), DayOfWeek.MONDAY);

        // when: 관리자가 학생 상세에서 오늘을 참여 시작일로 직접 입력해 배정
        MvcResult result = mockMvc.perform(assignmentRequest(child, lesson, TODAY)
                        .with(admin())
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(childLessonsUrl(child)))
                .andExpect(header().string(
                        HttpHeaders.CACHE_CONTROL,
                        containsString("no-store")
                ))
                .andReturn();

        // then: 날짜를 다음 월요일로 이동하지 않고 저장하며 성공 메시지만 flash로 전달함
        assertThat(participationRepository.findAll())
                .singleElement()
                .satisfies(participation -> {
                    assertThat(participation.getChildId()).isEqualTo(child.getId());
                    assertThat(participation.getRecurringLesson().getId())
                            .isEqualTo(lesson.getId());
                    assertThat(participation.getStartDate()).isEqualTo(TODAY);
                    assertThat(participation.getEndDate()).isNull();
        });
        assertThat(result.getFlashMap().containsKey("childLessonSuccess")).isTrue();
        mockMvc.perform(get("/admin/schedule/lessons/{lessonId}", lesson.getId())
                        .with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("배정 학생")))
                .andExpect(content().string(containsString(
                        "href=\"/admin/children/" + child.getId() + "\""
                )));
    }

    @Test
    @DisplayName("배정 검증 실패는 선택한 수업과 날짜를 보존해 학생 상세로 돌아간다")
    void invalidAssignmentPreservesInputWithoutLeakingItInRedirect() throws Exception {
        // given: 9월 1일에 시작한 수업과 그보다 하루 빠른 잘못된 참여 시작일
        Child child = saveChild("날짜 검증 학생", ChildStatus.ACTIVE);
        RecurringLesson lesson = saveLesson(LocalTime.of(18, 0), DayOfWeek.TUESDAY);
        LocalDate invalidStartDate = LocalDate.of(2026, 8, 31);

        // when: 관리자가 수업 범위 밖 날짜로 학생 배정을 요청
        MvcResult result = mockMvc.perform(assignmentRequest(
                            child,
                            lesson,
                            invalidStartDate
                        )
                        .with(admin())
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(childLessonsUrl(child)))
                .andReturn();

        // then: 저장하지 않고 안전한 오류와 입력값을 flash로 복원하며 URL에는 값을 노출하지 않음
        assertThat(participationRepository.count()).isZero();
        assertThat(result.getResponse().getRedirectedUrl())
                .doesNotContain("날짜 검증 학생", invalidStartDate.toString());
        mockMvc.perform(get("/admin/children/{childId}", child.getId())
                        .with(admin())
                        .flashAttrs(result.getFlashMap()))
                .andExpect(status().isOk())
                .andExpect(model().attribute(
                        "childLessonAssignmentForm",
                        hasProperty("lessonId", is(lesson.getId()))
                ))
                .andExpect(model().attribute(
                        "childLessonAssignmentForm",
                        hasProperty("startDate", is(invalidStartDate))
                ))
                .andExpect(content().string(containsString(
                        "value=\"" + invalidStartDate + "\""
                )))
                .andExpect(content().string(containsString("수업 운영기간 안에 있어야")));
    }

    @Test
    @DisplayName("학생 배정의 잘못된 날짜 형식은 현지화된 오류로 안전하게 처리한다")
    void malformedAssignmentDateShowsLocalizedErrorAfterRedirect() throws Exception {
        // given: ACTIVE 학생과 배정 가능한 진행 중 수업 및 형식이 잘못된 날짜 입력
        Child child = saveChild("형식 오류 학생", ChildStatus.ACTIVE);
        RecurringLesson lesson = saveLesson(LocalTime.of(18, 30), DayOfWeek.MONDAY);

        // when: 관리자가 날짜 형식이 아닌 값으로 학생 배정을 요청
        MvcResult result = mockMvc.perform(post(
                            "/admin/children/{childId}/lesson-participations",
                            child.getId()
                        )
                        .param("lessonId", lesson.getId().toString())
                        .param("startDate", "not-a-date")
                        .with(admin())
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(childLessonsUrl(child)))
                .andReturn();

        // then: 기술 오류를 노출하지 않고 날짜 재입력 안내를 표시하며 참여는 저장하지 않음
        mockMvc.perform(get("/admin/children/{childId}", child.getId())
                        .with(admin())
                        .flashAttrs(result.getFlashMap()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("참여 시작일을 다시 입력해 주세요")))
                .andExpect(content().string(not(containsString("Failed to convert"))));
        assertThat(participationRepository.count()).isZero();
    }

    @Test
    @DisplayName("INACTIVE 학생 상세는 신규 배정을 숨기고 현재 수강 종료만 제공한다")
    void inactiveChildDetailHidesAssignmentAndPlannedHistory() throws Exception {
        // given: 배정 후보와 현재·미래 참여를 모두 가진 INACTIVE 학생
        Child child = saveChild("비활성 상세 학생", ChildStatus.INACTIVE);
        saveLesson(LocalTime.of(9, 0), DayOfWeek.MONDAY);
        RecurringLesson currentLesson = saveLesson(
                LocalTime.of(10, 0),
                DayOfWeek.TUESDAY
        );
        RecurringLesson plannedLesson = saveLesson(
                LocalTime.of(11, 0),
                DayOfWeek.WEDNESDAY
        );
        RecurringLessonParticipation current = saveParticipation(
                child,
                currentLesson,
                TODAY.minusDays(3),
                null
        );
        RecurringLessonParticipation planned = saveParticipation(
                child,
                plannedLesson,
                TODAY.plusDays(3),
                null
        );

        // when: 관리자가 INACTIVE 학생 상세를 조회
        MvcResult result = mockMvc.perform(get("/admin/children/{childId}", child.getId())
                        .with(admin()))
                .andExpect(status().isOk())
                .andReturn();

        // then: 신규 배정과 참여 예정은 숨기고 현재 수강 상태·종료 동작만 표시함
        assertThat(result.getResponse().getContentAsString())
                .contains(
                        "비활성 학생에게는 새 수업을 배정할 수 없습니다",
                        "/participations/" + current.getId() + "/end",
                        "수강 중",
                        "수강 종료"
                )
                .doesNotContain(
                        "action=\"/admin/children/" + child.getId()
                                + "/lesson-participations\"",
                        "/participations/" + planned.getId() + "/cancel",
                        "11:00",
                        "name=\"lastLessonDate\""
                );
    }

    @Test
    @DisplayName("수강 중 행은 요일·시간·상태만 표시하고 저장된 날짜는 숨긴다")
    void activeParticipationShowsRuleAndStatusWithoutParticipationDates()
            throws Exception {
        // given: 이미 시작했고 다음 주까지 수강하도록 종료일이 기록된 ACTIVE 학생 참여
        Child child = saveChild("종료 예정 표시 학생", ChildStatus.ACTIVE);
        RecurringLesson lesson = saveLesson(LocalTime.of(12, 30), DayOfWeek.MONDAY);
        LocalDate scheduledEndDate = TODAY.plusDays(7);
        RecurringLessonParticipation participation = saveParticipation(
                child,
                lesson,
                TODAY.minusDays(3),
                scheduledEndDate
        );

        // when: 관리자가 해당 학생 상세를 조회
        MvcResult result = mockMvc.perform(get("/admin/children/{childId}", child.getId())
                        .with(admin()))
                .andExpect(status().isOk())
                .andReturn();

        // then: 요일·시간·수강 중 상태만 표시하고 참여 날짜와 중복 종료 동작은 숨김
        assertThat(result.getResponse().getContentAsString())
                .contains("월", "12:30", "수강 중")
                .doesNotContain(
                        scheduledEndDate.toString(),
                        "/participations/" + participation.getId() + "/end",
                        "name=\"lastLessonDate\""
                );
    }

    @Test
    @DisplayName("INACTIVE 학생도 버튼을 누른 KST 오늘 날짜로 수강을 종료할 수 있다")
    void inactiveChildCanEndExistingParticipation() throws Exception {
        // given: INACTIVE 학생에게 오늘 전에 시작한 종료일 없는 참여가 존재함
        Child child = saveChild("비활성 종료 학생", ChildStatus.INACTIVE);
        RecurringLesson lesson = saveLesson(LocalTime.of(19, 0), DayOfWeek.THURSDAY);
        RecurringLessonParticipation participation = saveParticipation(
                child,
                lesson,
                TODAY.minusDays(5),
                null
        );

        // when: 관리자가 임의 과거 날짜 파라미터를 덧붙여 학생 상세의 수강 종료를 요청
        mockMvc.perform(endRequest(child, lesson, participation)
                        .param("lastLessonDate", TODAY.minusDays(3).toString())
                        .with(admin())
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(childLessonsUrl(child)))
                .andExpect(header().string(
                        HttpHeaders.CACHE_CONTROL,
                        containsString("no-store")
                ));

        // then: 클라이언트 날짜를 무시하고 학생 상태와 무관하게 KST 오늘로 종료됨
        assertThat(participationRepository.findById(participation.getId()))
                .get()
                .extracting(RecurringLessonParticipation::getEndDate)
                .isEqualTo(TODAY);
    }

    @Test
    @DisplayName("학생 상세 전용 참여 예정 취소 주소는 더 이상 제공하지 않는다")
    void childDetailPlannedCancellationEndpointIsRemoved() throws Exception {
        // given: INACTIVE 학생에게 내일부터 시작할 참여 예정이 존재함
        Child child = saveChild("비활성 취소 학생", ChildStatus.INACTIVE);
        RecurringLesson lesson = saveLesson(LocalTime.of(20, 0), DayOfWeek.FRIDAY);
        RecurringLessonParticipation participation = saveParticipation(
                child,
                lesson,
                TODAY.plusDays(1),
                null
        );

        // when: 관리자가 제거된 학생 상세 전용 예정 취소 주소를 직접 요청
        mockMvc.perform(cancelRequest(child, lesson, participation)
                        .with(admin())
                        .with(csrf()))
                .andExpect(status().isNotFound());

        // then: 참여 예정 행은 변경 없이 보존되고 수업 상세의 취소 주소만 사용할 수 있음
        assertThat(participationRepository.findById(participation.getId())).isPresent();
    }

    @Test
    @DisplayName("미래 참여 예정은 종료 요청으로 이력화할 수 없고 취소만 가능하다")
    void plannedParticipationCannotBeEnded() throws Exception {
        // given: ACTIVE 학생에게 내일부터 시작할 종료일 없는 참여 예정이 존재함
        Child child = saveChild("예정 종료 방지 학생", ChildStatus.ACTIVE);
        RecurringLesson lesson = saveLesson(LocalTime.of(15, 0), DayOfWeek.FRIDAY);
        RecurringLessonParticipation participation = saveParticipation(
                child,
                lesson,
                TODAY.plusDays(1),
                null
        );

        // when: 관리자가 화면을 우회해 미래 참여에 즉시 수강 종료를 요청
        MvcResult result = mockMvc.perform(endRequest(child, lesson, participation)
                        .with(admin())
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(childLessonsUrl(child)))
                .andReturn();

        // then: 종료일은 저장하지 않고 취소해야 한다는 안전한 오류를 학생 상세에 표시함
        assertThat(participationRepository.findById(participation.getId()))
                .get()
                .extracting(RecurringLessonParticipation::getEndDate)
                .isNull();
        mockMvc.perform(get("/admin/children/{childId}", child.getId())
                        .with(admin())
                        .flashAttrs(result.getFlashMap()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("아직 시작하지 않은")));
    }

    @Test
    @DisplayName("다른 학생의 참여 ID를 조작한 종료 요청은 404로 거부한다")
    void endingAnotherChildParticipationReturnsGenericNotFound() throws Exception {
        // given: 같은 수업에 참여 중인 원본 학생과 관계없는 요청 경로의 다른 학생
        Child owner = saveChild("원본 참여 학생", ChildStatus.ACTIVE);
        Child attackerTarget = saveChild("다른 경로 학생", ChildStatus.ACTIVE);
        RecurringLesson lesson = saveLesson(LocalTime.of(14, 0), DayOfWeek.WEDNESDAY);
        RecurringLessonParticipation participation = saveParticipation(
                owner,
                lesson,
                TODAY.minusDays(3),
                null
        );

        // when: 다른 학생 경로에서 원본 참여 ID로 종료 요청
        MvcResult result = mockMvc.perform(endRequest(
                            attackerTarget,
                            lesson,
                            participation
                        )
                        .with(admin())
                        .with(csrf()))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"))
                .andExpect(header().string(
                        HttpHeaders.CACHE_CONTROL,
                        containsString("no-store")
                ))
                .andReturn();

        // then: 원본 참여는 변경되지 않고 404 본문에도 학생 관계를 노출하지 않음
        assertThat(participationRepository.findById(participation.getId()))
                .get()
                .extracting(RecurringLessonParticipation::getEndDate)
                .isNull();
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain("원본 참여 학생", "다른 경로 학생");
    }

    @Test
    @DisplayName("학생 중심 배정·종료는 ADMIN 전용이며 CSRF가 필요하다")
    void assignmentAndEndRequireAdminAndCsrf() throws Exception {
        // given: ACTIVE 학생의 배정 대상 수업과 현재 참여
        Child child = saveChild("보안 학생", ChildStatus.ACTIVE);
        RecurringLesson assignmentLesson = saveLesson(
                LocalTime.of(10, 0),
                DayOfWeek.MONDAY
        );
        RecurringLesson currentLesson = saveLesson(
                LocalTime.of(11, 0),
                DayOfWeek.TUESDAY
        );
        RecurringLessonParticipation current = saveParticipation(
                child,
                currentLesson,
                TODAY.minusDays(2),
                null
        );
        MockHttpServletRequestBuilder assignment = assignmentRequest(
                child,
                assignmentLesson,
                TODAY
        );
        MockHttpServletRequestBuilder end = endRequest(child, currentLesson, current);

        // when: ADMIN은 CSRF 없이, COACH는 CSRF와 함께 두 변경 URL을 요청
        // then: 두 요청을 모두 403으로 거부하고 참여 데이터는 변경하지 않음
        mockMvc.perform(assignment.with(admin())).andExpect(status().isForbidden());
        mockMvc.perform(end.with(admin())).andExpect(status().isForbidden());
        mockMvc.perform(assignmentRequest(child, assignmentLesson, TODAY)
                        .with(user("coach").roles("COACH"))
                        .with(csrf()))
                .andExpect(status().isForbidden());
        mockMvc.perform(endRequest(child, currentLesson, current)
                        .with(user("coach").roles("COACH"))
                        .with(csrf()))
                .andExpect(status().isForbidden());
        assertThat(participationRepository.findAll()).hasSize(1);
        assertThat(participationRepository.findById(current.getId()))
                .get()
                .extracting(RecurringLessonParticipation::getEndDate)
                .isNull();
    }

    private Child saveChild(String name, ChildStatus status) {
        AppUser parent = appUserRepository.saveAndFlush(
                AppUser.createInvitedParent(name + " 학부모", null, null)
        );
        return childRepository.saveAndFlush(Child.create(
                parent,
                name,
                status,
                SwimLevel.UNASSESSED
        ));
    }

    private RecurringLesson saveLesson(LocalTime startTime, DayOfWeek weekday) {
        return lessonRepository.saveAndFlush(RecurringLesson.create(
                LocalDate.of(2026, 9, 1),
                startTime,
                Set.of(weekday)
        ));
    }

    private RecurringLessonParticipation saveParticipation(
            Child child,
            RecurringLesson lesson,
            LocalDate startDate,
            LocalDate endDate
    ) {
        return participationRepository.saveAndFlush(RecurringLessonParticipation.create(
                lesson,
                child.getId(),
                startDate,
                endDate
        ));
    }

    private MockHttpServletRequestBuilder assignmentRequest(
            Child child,
            RecurringLesson lesson,
            LocalDate startDate
    ) {
        return post("/admin/children/{childId}/lesson-participations", child.getId())
                .param("lessonId", lesson.getId().toString())
                .param("startDate", startDate.toString());
    }

    private MockHttpServletRequestBuilder endRequest(
            Child child,
            RecurringLesson lesson,
            RecurringLessonParticipation participation
    ) {
        return post(
                "/admin/children/{childId}/lessons/{lessonId}"
                        + "/participations/{participationId}/end",
                child.getId(),
                lesson.getId(),
                participation.getId()
        );
    }

    private MockHttpServletRequestBuilder cancelRequest(
            Child child,
            RecurringLesson lesson,
            RecurringLessonParticipation participation
    ) {
        return post(
                "/admin/children/{childId}/lessons/{lessonId}"
                        + "/participations/{participationId}/cancel",
                child.getId(),
                lesson.getId(),
                participation.getId()
        );
    }

    private static String childLessonsUrl(Child child) {
        return "/admin/children/" + child.getId() + "#lessons";
    }

    private org.springframework.test.web.servlet.request.RequestPostProcessor admin() {
        return user("admin").roles("ADMIN");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(
                    Instant.parse("2026-09-09T15:30:00Z"),
                    ZoneOffset.UTC
            );
        }
    }
}
