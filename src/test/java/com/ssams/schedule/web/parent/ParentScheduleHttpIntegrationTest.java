package com.ssams.schedule.web.parent;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.content.application.AdminNoticeService;
import com.ssams.content.application.NoticeCommand;
import com.ssams.content.domain.Notice;
import com.ssams.schedule.application.AttendanceState;
import com.ssams.schedule.application.RecurringLessonCommand;
import com.ssams.schedule.application.RecurringLessonService;
import com.ssams.schedule.application.ScheduleEventService;
import com.ssams.schedule.application.ScheduleEventService.CreateCommand;
import com.ssams.schedule.domain.RecurringLessonAttendance;
import com.ssams.schedule.domain.ScheduleEvent;
import com.ssams.schedule.repository.RecurringLessonAttendanceRepository;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

@Import({TestcontainersConfiguration.class, ParentScheduleHttpIntegrationTest.FixedClockConfiguration.class})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ssams.schedule.official-holiday.service-key=")
@DisplayName("실제 학생 등록·배정·출석 요청과 학부모 일정 조회의 MySQL 연결 회귀")
class ParentScheduleHttpIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 10);
    private static final Instant NOW = Instant.parse("2026-09-09T15:30:00Z");
    private static final String PASSWORD = "schedule-http-test-password";

    @TempDir
    static Path imageDirectory;

    @DynamicPropertySource
    static void privateImageDirectory(DynamicPropertyRegistry registry) {
        registry.add("ssams.notice.images.directory", () -> imageDirectory.toString());
    }

    @Value("${local.server.port}") int port;
    @Autowired AppUserRepository users;
    @Autowired ChildRepository children;
    @Autowired RecurringLessonService lessons;
    @Autowired ScheduleEventService events;
    @Autowired AdminNoticeService notices;
    @Autowired RecurringLessonParticipationRepository participations;
    @Autowired RecurringLessonAttendanceRepository attendance;
    @Autowired JdbcTemplate jdbc;

    private final List<HttpClient> clients = new ArrayList<>();
    private AppUser admin;
    private AppUser coach;
    private AppUser parent;
    private Child selected;
    private Child foreignChild;

    @BeforeEach
    void createSyntheticFamilies() {
        jdbc.update("DELETE FROM notice");
        jdbc.update("DELETE FROM notice_image_deletion");
        jdbc.update("DELETE FROM schedule_event_target");
        jdbc.update("DELETE FROM schedule_event");
        jdbc.update("DELETE FROM facility_closure");
        jdbc.update("DELETE FROM holiday_sync_state");
        jdbc.update("DELETE FROM recurring_lesson_attendance");
        jdbc.update("DELETE FROM recurring_lesson_occurrence");
        jdbc.update("DELETE FROM recurring_lesson_participation");
        jdbc.update("DELETE FROM recurring_lesson_weekday");
        jdbc.update("DELETE FROM recurring_lesson");
        jdbc.update("DELETE FROM account_invitation");
        children.deleteAllInBatch();
        users.deleteAllInBatch();
        admin = users.saveAndFlush(AppUser.createAdmin(
                "schedule-http-admin", "{noop}" + PASSWORD, "검증 관리자"));
        coach = users.saveAndFlush(AppUser.createCoach(
                "schedule-http-coach", "{noop}" + PASSWORD, "검증 강사"));
        parent = saveParent("schedule-http-parent", "검증 학부모");
        selected = children.saveAndFlush(Child.create(parent, "기존 선택 학생"));
        AppUser otherParent = saveParent("schedule-http-other-parent", "다른 검증 학부모");
        foreignChild = children.saveAndFlush(Child.create(otherParent, "타인 전용 학생"));
    }

    @AfterEach
    void closeClients() {
        clients.forEach(HttpClient::close);
        clients.clear();
    }

    @Test
    void registeringAndAssigningAChildIncludesExistingAllContentButNotLessonsBeforeParticipation() throws Exception {
        // given: 학생 등록 전에 만들어 둔 목·금 수업과 미래 전체 일정·공지 및 기존 학생 전용 콘텐츠
        HttpClient adminClient = login(admin);
        HttpClient parentClient = login(parent);
        long lessonId = createThursdayFridayLesson(adminClient);
        long allEventId = createEvent("신규 학생도 참여하는 기존 전체 일정", LocalTime.of(16, 0),
                ScheduleEvent.TargetScope.ALL);
        createEvent("기존 학생에게만 보이는 선택 일정", LocalTime.of(15, 0),
                ScheduleEvent.TargetScope.SELECTED, selected.getId());
        long allNoticeId = notices.create(admin.getId(), new NoticeCommand(
                "등록 전 게시한 전체 공지", "신규 학생에게도 공개할 본문", Notice.Audience.ALL,
                List.of(), false));
        notices.create(admin.getId(), new NoticeCommand(
                "기존 학생에게만 보이는 선택 공지", "기존 학생 전용 본문", Notice.Audience.SELECTED_CHILDREN,
                List.of(selected.getId()), false));

        // when: 실제 관리자 세션에서 새 학생을 등록하고 내일부터 배정한 뒤 기존 학부모 세션으로 조회
        HttpResponse<String> registrationForm = get(adminClient, "/admin/children/new");
        assertThat(registrationForm.statusCode()).isEqualTo(200);
        HttpResponse<String> registered = post(adminClient, "/admin/children", form(
                "_csrf", input(registrationForm.body(), "_csrf"),
                "submissionToken", input(registrationForm.body(), "submissionToken"),
                "childName", "새로 등록한 학생", "childStatus", "ACTIVE", "swimLevel", "UNASSESSED",
                "parentMode", "EXISTING", "existingParentId", parent.getId().toString()));
        assertThat(registered.statusCode()).isEqualTo(200);
        Child added = children.findAllByParent_Id(parent.getId()).stream()
                .filter(child -> child.getName().equals("새로 등록한 학생"))
                .findFirst().orElseThrow();
        HttpResponse<String> childDetail = get(adminClient, "/admin/children/" + added.getId());
        HttpResponse<String> assigned = post(adminClient,
                "/admin/children/" + added.getId() + "/lesson-participations", form(
                        "_csrf", input(childDetail.body(), "_csrf"),
                        "lessonId", Long.toString(lessonId), "startDate", TODAY.plusDays(1).toString()));
        HttpResponse<String> home = get(parentClient, childPath(added));
        HttpResponse<String> beforeParticipation = calendar(parentClient, added, TODAY);
        HttpResponse<String> firstLessonDay = calendar(parentClient, added, TODAY.plusDays(1));
        HttpResponse<String> noticeList = get(parentClient, childPath(added) + "/notices");

        // then: 신규 학생은 기존 ALL을 즉시 보고 참여 시작일 전 수업·명시 대상이 아닌 콘텐츠는 보지 못함
        assertRedirect(assigned, "/admin/children/" + added.getId());
        assertThat(registered.body()).contains("href=\"/admin/children/" + added.getId() + "\"");
        assertThat(added.getCreatedAt()).isEqualTo(NOW);
        assertThat(participations.findAllByRecurringLesson_IdAndChildIdOrderByStartDateAscIdAsc(
                lessonId, added.getId())).singleElement().satisfies(participation -> {
                    assertThat(participation.getStartDate()).isEqualTo(TODAY.plusDays(1));
                    assertThat(participation.getEndDate()).isNull();
                });
        assertThat(home.statusCode()).isEqualTo(200);
        assertThat(home.body()).contains("신규 학생도 참여하는 기존 전체 일정",
                        "등록 전 게시한 전체 공지", childPath(added) + "/schedule?date=" + TODAY,
                        childPath(added) + "/notices/" + allNoticeId)
                .doesNotContain("기존 학생에게만 보이는 선택 일정", "기존 학생에게만 보이는 선택 공지",
                        "기존 학생 전용 본문", "타인 전용 학생");
        assertThat(agenda(beforeParticipation.body()))
                .contains("신규 학생도 참여하는 기존 전체 일정", "entry-event")
                .doesNotContain("entry-regular", "17:00", "기존 학생에게만 보이는 선택 일정");
        assertThat(agenda(firstLessonDay.body())).contains("entry-regular", "17:00")
                .doesNotContain("parent-schedule-empty", "parent-schedule-attendance");
        assertThat(noticeList.statusCode()).isEqualTo(200);
        assertThat(noticeList.body()).contains("등록 전 게시한 전체 공지")
                .doesNotContain("기존 학생에게만 보이는 선택 공지");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM schedule_event_target WHERE event_id = ?",
                Long.class, allEventId)).isZero();
        assertSensitiveHeaders(home);
        assertSensitiveHeaders(noticeList);
    }

    @ParameterizedTest(name = "{0}의 출석을 {1}이 결석으로 바꾸고 미입력 복귀까지 학부모에게 반영")
    @CsvSource({"ADMIN, COACH", "COACH, ADMIN"})
    void staffAttendanceChangesAndClearingReachOnlyTheSelectedParentsCalendar(
            String firstRole, String secondRole
    ) throws Exception {
        // given: 실제 관리자·강사·학부모 세션과 본인·타인 학생이 같은 오늘 정규수업에 참여하는 상태
        HttpClient adminClient = login(admin);
        HttpClient coachClient = login(coach);
        HttpClient parentClient = login(parent);
        HttpClient firstWriter = firstRole.equals("ADMIN") ? adminClient : coachClient;
        HttpClient secondWriter = secondRole.equals("ADMIN") ? adminClient : coachClient;
        long lessonId = lessons.create(new RecurringLessonCommand(
                Set.of(DayOfWeek.THURSDAY), LocalTime.of(17, 0), TODAY.minusWeeks(1)));
        lessons.enroll(lessonId, selected.getId(), TODAY);
        lessons.enroll(lessonId, foreignChild.getId(), TODAY);
        createEvent("출석을 입력하지 않는 개별 일정", LocalTime.of(19, 0),
                ScheduleEvent.TargetScope.SELECTED, selected.getId());

        // when: 첫 역할이 출석, 다른 역할이 결석, 첫 역할이 미입력으로 실제 POST하고 매번 학부모가 재조회
        saveAttendance(firstWriter, lessonId, AttendanceState.PRESENT);
        HttpResponse<String> present = calendar(parentClient, selected, TODAY);
        saveAttendance(secondWriter, lessonId, AttendanceState.ABSENT);
        HttpResponse<String> absent = calendar(parentClient, selected, TODAY);
        saveAttendance(firstWriter, lessonId, AttendanceState.UNRECORDED);
        HttpResponse<String> unrecorded = calendar(parentClient, selected, TODAY);

        // then: 본인 자녀 배지만 출석→결석→없음으로 바뀌고 타인 결석과 개별 일정은 영향을 받지 않음
        assertThat(agenda(present.body())).contains("is-present", "출석을 입력하지 않는 개별 일정")
                .doesNotContain("is-absent");
        assertThat(agenda(absent.body())).contains("is-absent").doesNotContain("is-present");
        assertThat(agenda(unrecorded.body())).contains("entry-regular", "출석을 입력하지 않는 개별 일정")
                .doesNotContain("parent-schedule-attendance", "is-present", "is-absent");
        for (HttpResponse<String> response : List.of(present, absent, unrecorded)) {
            assertThat(response.body()).doesNotContain("타인 전용 학생", "다른 검증 학부모",
                    "/attendance/lessons/", "expectedRevision", "entries[");
            assertThat(eventEntry(agenda(response.body())))
                    .contains("출석을 입력하지 않는 개별 일정")
                    .doesNotContain("parent-schedule-attendance");
        }
        assertThat(attendance.findAll()).singleElement().satisfies(row -> {
            assertThat(row.getChildId()).isEqualTo(foreignChild.getId());
            assertThat(row.getStatus()).isEqualTo(RecurringLessonAttendance.Status.ABSENT);
        });
    }

    private long createThursdayFridayLesson(HttpClient client) throws Exception {
        HttpResponse<String> page = get(client, "/admin/schedule/lessons/new");
        assertThat(page.statusCode()).isEqualTo(200);
        HttpResponse<String> response = post(client, "/admin/schedule/lessons", form(
                "_csrf", input(page.body(), "_csrf"),
                "weekdays", "THURSDAY", "weekdays", "FRIDAY",
                "startTime", "17:00", "startDate", TODAY.minusWeeks(1).toString()));
        assertThat(response.statusCode()).isBetween(300, 399);
        String path = URI.create(response.headers().firstValue("Location").orElseThrow()).getPath();
        var matcher = Pattern.compile("/admin/schedule/lessons/(\\d+)").matcher(path);
        assertThat(matcher.matches()).isTrue();
        return Long.parseLong(matcher.group(1));
    }

    private void saveAttendance(HttpClient client, long lessonId, AttendanceState selectedState) throws Exception {
        String path = "/attendance/lessons/" + lessonId + "/occurrences/" + TODAY;
        HttpResponse<String> register = get(client, path);
        assertThat(register.statusCode()).isEqualTo(200);
        Map<Long, AttendanceState> states = Map.of(
                selected.getId(), selectedState, foreignChild.getId(), AttendanceState.ABSENT);
        StringBuilder body = new StringBuilder(form("_csrf", input(register.body(), "_csrf"),
                "expectedRevision", input(register.body(), "expectedRevision")));
        for (int index = 0; index < states.size(); index++) {
            String prefix = "entries[" + index + "]";
            long childId = Long.parseLong(input(register.body(), prefix + ".childId"));
            assertThat(states).containsKey(childId);
            body.append('&').append(form(prefix + ".childId", Long.toString(childId),
                    prefix + ".state", states.get(childId).name()));
        }
        HttpResponse<String> saved = post(client, path, body.toString());
        assertRedirect(saved, path);
        assertSensitiveHeaders(saved);
    }

    private HttpResponse<String> calendar(HttpClient client, Child child, LocalDate date) throws Exception {
        HttpResponse<String> response = get(client, childPath(child) + "/schedule?date=" + date);
        assertThat(response.statusCode()).isEqualTo(200);
        assertSensitiveHeaders(response);
        return response;
    }

    private long createEvent(String title, LocalTime startTime,
                             ScheduleEvent.TargetScope targetScope, Long... childIds) {
        events.create(new CreateCommand(title,
                List.of(TODAY), startTime, targetScope, List.of(childIds), List.of()));
        return jdbc.queryForObject("SELECT MAX(id) FROM schedule_event", Long.class);
    }

    private HttpClient login(AppUser account) throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        clients.add(client);
        HttpResponse<String> page = get(client, "/login");
        HttpResponse<String> response = post(client, "/login", form(
                "loginId", account.getLoginId(), "password", PASSWORD, "_csrf", input(page.body(), "_csrf")));
        assertThat(response.statusCode()).isBetween(300, 399);
        assertThat(response.headers().firstValue("Location").orElseThrow()).doesNotContain("login");
        return client;
    }

    private HttpResponse<String> get(HttpClient client, String path) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(20))
                        .header("Accept-Language", "ko").GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(HttpClient client, String path, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(30))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .header("Accept-Language", "ko")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private AppUser saveParent(String loginId, String name) {
        AppUser account = AppUser.createInvitedParent(name, null, null);
        account.completeInvitation(loginId, "{noop}" + PASSWORD);
        return users.saveAndFlush(account);
    }

    private URI uri(String path) { return URI.create("http://localhost:" + port + path); }

    private static String childPath(Child child) { return "/parent/children/" + child.getId(); }

    private static String form(String... namesAndValues) {
        List<String> fields = new ArrayList<>();
        for (int index = 0; index < namesAndValues.length; index += 2) {
            fields.add(URLEncoder.encode(namesAndValues[index], StandardCharsets.UTF_8) + "="
                    + URLEncoder.encode(namesAndValues[index + 1], StandardCharsets.UTF_8));
        }
        return String.join("&", fields);
    }

    private static String input(String html, String name) {
        var matcher = Pattern.compile("<input[^>]*name=\"" + Pattern.quote(name)
                + "\"[^>]*value=\"([^\"]*)\"").matcher(html);
        if (!matcher.find()) throw new AssertionError("Expected form field missing: " + name);
        return matcher.group(1).replace("&amp;", "&");
    }

    private static String agenda(String html) {
        var matcher = Pattern.compile("<section\\b[^>]*id=\"parent-schedule-agenda\"[^>]*>(.*?)</section>",
                Pattern.DOTALL).matcher(html);
        if (!matcher.find()) throw new AssertionError("Expected parent schedule agenda missing");
        return matcher.group(1);
    }

    private static String eventEntry(String agenda) {
        var matcher = Pattern.compile("<li\\b[^>]*class=\"[^\"]*entry-event[^\"]*\"[^>]*>(.*?)</li>",
                Pattern.DOTALL).matcher(agenda);
        if (!matcher.find()) throw new AssertionError("Expected non-attendance event missing");
        return matcher.group(1);
    }

    private static void assertRedirect(HttpResponse<String> response, String path) {
        assertThat(response.statusCode()).isBetween(300, 399);
        assertThat(URI.create(response.headers().firstValue("Location").orElseThrow()).getPath()).isEqualTo(path);
    }

    private static void assertSensitiveHeaders(HttpResponse<String> response) {
        assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        assertThat(response.headers().firstValue("Referrer-Policy")).contains("no-referrer");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        assertThat(response.headers().firstValue("X-Robots-Tag").orElse("")).contains("noindex");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean @Primary
        Clock parentScheduleHttpClock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
    }
}
