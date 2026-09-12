package com.ssams.schedule.web.coach;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.domain.FacilityClosure;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonOccurrence;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.domain.ScheduleEvent;
import com.ssams.schedule.repository.FacilityClosureRepository;
import com.ssams.schedule.repository.RecurringLessonOccurrenceRepository;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import com.ssams.schedule.repository.ScheduleEventRepository;
import jakarta.persistence.EntityManager;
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
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@Transactional
@DisplayName("강사 전체 일정 웹 통합 테스트")
class CoachScheduleWebIntegrationTest {

    private static final String PATH = "/coach/schedule";
    private static final LocalDate DATE = LocalDate.of(2036, 9, 10);
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");

    @Autowired MockMvc mockMvc;
    @Autowired AppUserRepository users;
    @Autowired ChildRepository children;
    @Autowired RecurringLessonRepository lessons;
    @Autowired RecurringLessonParticipationRepository participations;
    @Autowired RecurringLessonOccurrenceRepository occurrences;
    @Autowired ScheduleEventRepository events;
    @Autowired FacilityClosureRepository closures;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;
    @Autowired Clock clock;

    @Test
    @DisplayName("강사는 모든 정규수업·대상별 특별 일정·휴관과 변경 상태를 조회한다")
    void coachSeesEveryScheduleAndOnlyAvailableLessonsLinkToAttendance() throws Exception {
        // given: 서로 다른 학부모의 학생과 수업, 변경·휴강·휴관 회차 및 대상별 특별 일정
        AppUser coach = coach();
        Child firstChild = child("schedule-first", "첫 학생");
        Child secondChild = child("schedule-second", "두 번째 학생");
        RecurringLesson firstLesson = lesson(firstChild, LocalTime.of(17, 0));
        RecurringLesson secondLesson = lesson(secondChild, LocalTime.of(18, 0));
        RecurringLessonOccurrence changed = RecurringLessonOccurrence.create(firstLesson, DATE);
        changed.changeStartTime(LocalTime.of(17, 30));
        occurrences.saveAndFlush(changed);
        RecurringLessonOccurrence cancelled = RecurringLessonOccurrence.create(secondLesson, DATE.plusWeeks(1));
        cancelled.cancel();
        occurrences.saveAndFlush(cancelled);
        closures.saveAndFlush(FacilityClosure.createCustom(DATE.plusWeeks(2), "전체 시설 점검"));
        event("첫 학생 개별 일정", DATE, firstChild);
        event("다른 학생 개별 일정", DATE, secondChild);
        events.saveAndFlush(ScheduleEvent.create("전체 특별 일정", ScheduleEvent.TargetScope.ALL,
                DATE.atTime(19, 0).atZone(BUSINESS_ZONE).toInstant(), List.of()));
        long occurrenceCount = occurrences.count();

        // when: 강사 계정으로 월간 일정을 열고 정규수업의 출석부로 이동
        String page = mockMvc.perform(get(PATH).param("date", DATE.toString())
                        .locale(Locale.KOREAN).with(as(coach)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn().getResponse().getContentAsString();
        String register = mockMvc.perform(get(attendancePath(secondLesson, DATE)).with(as(coach)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then: 전체 대상·시간·상태를 보이고 유효한 회차의 학생을 확인하며 관리 링크나 빈 이동 링크는 없음
        assertThat(page).contains("첫 학생 개별 일정", "다른 학생 개별 일정", "전체 특별 일정",
                        "전체 시설 점검", "17:30", "18:00", "시간 변경", "휴강", "휴관 제외",
                        "href=\"" + attendancePath(firstLesson, DATE) + "\"",
                        "href=\"" + attendancePath(secondLesson, DATE) + "\"",
                        "data-calendar-day-dialog", "data-calendar-filter=\"LESSON\"")
                .doesNotContain("/admin/schedule", "수업 관리", "휴관일 관리", "특별 일정 관리",
                        "data-calendar-closure-manage-url", "href=\"\"",
                        "href=\"" + attendancePath(secondLesson, DATE.plusWeeks(1)) + "\"",
                        "href=\"" + attendancePath(firstLesson, DATE.plusWeeks(2)) + "\"");
        assertThat(register).contains("두 번째 학생").doesNotContain("첫 학생");
        assertThat(occurrences.count()).isEqualTo(occurrenceCount);
    }

    @Test
    @DisplayName("강사 달력의 월·날짜·오늘 이동은 강사 경로를 유지하며 이동한 달을 조회한다")
    void dateAndMonthNavigationStayInCoachCalendar() throws Exception {
        // given: 서로 다른 두 달에 특별 일정이 있는 강사 계정
        AppUser coach = coach();
        Child child = child("schedule-month", "월 이동 학생");
        event("현재 달 일정", DATE, child);
        event("다음 달 일정", DATE.plusMonths(1), child);

        // when: 현재 달과 다음 달의 강사 일정을 순서대로 조회
        String page = mockMvc.perform(get(PATH).param("date", DATE.toString()).with(as(coach)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String nextPage = mockMvc.perform(get(PATH).param("date", DATE.plusMonths(1).toString()).with(as(coach)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then: 날짜 이동과 언어 복귀 경로가 강사 경로이고 각 달의 일정만 해당 월에 표시
        assertThat(page).contains("href=\"/coach/schedule?date=2036-08-01\"",
                        "href=\"/coach/schedule?date=2036-10-01\"",
                        "data-calendar-day-url=\"/coach/schedule?date=2036-09-10\"",
                        "href=\"/coach/schedule?date=" + LocalDate.now(clock.withZone(BUSINESS_ZONE)) + "\"",
                        "name=\"returnTo\" value=\"/coach/schedule?date=2036-09-10\"", "현재 달 일정")
                .doesNotContain("다음 달 일정", "/admin/schedule");
        assertThat(nextPage).contains("다음 달 일정").doesNotContain("현재 달 일정");
    }

    @Test
    @DisplayName("날짜 없이 강사 일정을 열면 한국 시간의 오늘을 선택한다")
    void missingDateUsesBusinessToday() throws Exception {
        // given: 활성 강사 계정과 애플리케이션 시계의 한국 날짜
        AppUser coach = coach();
        LocalDate today = LocalDate.now(clock.withZone(BUSINESS_ZONE));

        // when: 날짜 매개변수 없이 강사 달력을 조회
        // then: 오늘 날짜를 선택하고 언어 변경 후에도 같은 날짜로 복귀함
        mockMvc.perform(get(PATH).with(as(coach)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "name=\"returnTo\" value=\"/coach/schedule?date=" + today + "\"")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-a-date", "2036-02-30", "0999-12-31", "10000-01-01"})
    @DisplayName("잘못된 날짜나 지원 범위를 벗어난 날짜는 400으로 거부한다")
    void invalidDateIsRejected(String date) throws Exception {
        // given: 활성 강사 계정과 잘못된 형식 또는 지원 범위 밖의 날짜
        AppUser coach = coach();

        // when: 잘못된 날짜로 강사 달력을 조회
        // then: 오류가 있는 날짜를 임의로 보정하지 않고 캐시하지 않는 400 응답을 반환함
        mockMvc.perform(get(PATH).param("date", date).with(as(coach)))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
    }

    @Test
    @DisplayName("학부모는 강사 전체 일정에 접근할 수 없고 본인 학생의 일정만 조회한다")
    void parentCannotGainTheCoachsAllChildrenScope() throws Exception {
        // given: 서로 다른 학부모에게 연결된 학생과 각 학생의 개별 일정
        Child ownChild = child("schedule-own", "본인 학생");
        Child otherChild = child("schedule-other", "타인 학생");
        event("본인 전용 일정", DATE, ownChild);
        event("타인 전용 일정", DATE, otherChild);
        AppUser parent = users.findByLoginId("schedule-own").orElseThrow();

        // when: 학부모가 자신의 달력과 강사의 전체 달력을 요청
        String page = mockMvc.perform(get("/parent/children/{id}/schedule", ownChild.getId())
                        .param("date", DATE.toString()).with(as(parent)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        // then: 본인 전용 일정만 표시되며 강사 전체 범위에는 접근하지 못함
        assertThat(page).contains("본인 전용 일정").doesNotContain("타인 전용 일정", "/coach/schedule");
        mockMvc.perform(get(PATH).with(as(parent)))
                .andExpect(status().isForbidden()).andExpect(forwardedUrl("/access-denied"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin/schedule/events", "/admin/schedule/closures", "/admin/schedule/lessons"})
    @DisplayName("강사의 전체 일정 조회 권한은 관리자 일정 변경 권한을 허용하지 않는다")
    void coachCannotSubmitScheduleManagement(String path) throws Exception {
        // given: 활성 강사 계정과 정상 CSRF 토큰이 있는 일정 변경 요청
        AppUser coach = coach();

        // when: 강사가 관리자 일정 변경 URL로 요청
        // then: 양식 내용 검증 이전에 관리자 권한 검사에서 거부함
        mockMvc.perform(post(path).with(as(coach)).with(csrf()))
                .andExpect(status().isForbidden()).andExpect(forwardedUrl("/access-denied"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUSPENDED", "WITHDRAWN"})
    @DisplayName("기존 로그인 정보가 있어도 DB에서 중지된 강사는 전체 일정을 볼 수 없다")
    void disabledCoachCannotReuseOldSession(String status) throws Exception {
        // given: 활성 상태에서 발급된 로그인 정보와 이후 DB에서 중지된 강사 계정
        AppUser coach = coach();
        RequestPostProcessor oldSession = as(coach);
        jdbc.update("UPDATE app_user SET status = ? WHERE id = ?", status, coach.getId());
        entityManager.clear();

        // when: 이전 로그인 정보를 사용해 전체 달력에 재접근
        // then: DB의 최신 계정 상태를 검사하여 일정 노출을 차단함
        mockMvc.perform(get(PATH).with(oldSession))
                .andExpect(status().isForbidden()).andExpect(forwardedUrl("/access-denied"));
    }

    @Test
    @DisplayName("기존 강사 로그인 정보가 있어도 DB에서 학부모로 바뀐 계정은 전체 일정을 볼 수 없다")
    void formerCoachCannotReuseStaffAuthority() throws Exception {
        // given: 강사로 로그인한 이후 DB 역할이 학부모로 바뀐 계정
        AppUser coach = coach();
        RequestPostProcessor oldSession = as(coach);
        jdbc.update("UPDATE app_user SET role = 'PARENT' WHERE id = ?", coach.getId());
        entityManager.clear();

        // when: 세션에 남아 있는 강사 권한으로 전체 달력을 요청
        // then: DB에 저장된 현재 역할을 검사해 전체 일정 접근을 거부함
        mockMvc.perform(get(PATH).with(oldSession))
                .andExpect(status().isForbidden()).andExpect(forwardedUrl("/access-denied"));
    }

    @Test
    @DisplayName("익명 사용자의 강사 일정 요청은 로그인으로 이동한다")
    void anonymousRequestRequiresLogin() throws Exception {
        // given: 로그인하지 않은 사용자

        // when: 강사 일정을 조회
        // then: 데이터를 표시하지 않고 로그인 화면으로 이동함
        mockMvc.perform(get(PATH)).andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
    }

    private AppUser coach() {
        return users.saveAndFlush(AppUser.createCoach("schedule-coach", "{noop}test-password", "일정 강사"));
    }

    private Child child(String loginId, String name) {
        AppUser parent = AppUser.createInvitedParent("일정 학부모", null, null);
        parent.completeInvitation(loginId, "{noop}test-password");
        return children.saveAndFlush(Child.create(users.saveAndFlush(parent), name));
    }

    private RecurringLesson lesson(Child child, LocalTime time) {
        RecurringLesson lesson = lessons.saveAndFlush(RecurringLesson.create(DATE, time, Set.of(DATE.getDayOfWeek())));
        participations.saveAndFlush(RecurringLessonParticipation.create(lesson, child.getId(), DATE, null));
        return lesson;
    }

    private void event(String title, LocalDate date, Child child) {
        events.saveAndFlush(ScheduleEvent.create(title, ScheduleEvent.TargetScope.SELECTED,
                date.atTime(19, 0).atZone(BUSINESS_ZONE).toInstant(), List.of(child.getId())));
    }

    private static RequestPostProcessor as(AppUser account) {
        return user(SsamsPrincipal.from(account));
    }

    private static String attendancePath(RecurringLesson lesson, LocalDate date) {
        return "/attendance/lessons/" + lesson.getId() + "/occurrences/" + date;
    }
}
