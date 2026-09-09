package com.ssams.schedule.web.admin;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.application.RecurringLessonCommand;
import com.ssams.schedule.application.RecurringLessonOccurrenceService;
import com.ssams.schedule.application.RecurringLessonService;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasProperty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import({
        TestcontainersConfiguration.class,
        AdminRecurringLessonWebIntegrationTest.FixedClockConfiguration.class
})
@AutoConfigureMockMvc
@SpringBootTest
class AdminRecurringLessonWebIntegrationTest {

    private static final String LIST_PATH = "/admin/schedule/lessons";
    private static final LocalDate TODAY = LocalDate.of(2026, 9, 10);

    @Autowired
    MockMvc mockMvc;

    @Autowired
    RecurringLessonService lessonService;

    @Autowired
    RecurringLessonOccurrenceService occurrenceService;

    @Autowired
    RecurringLessonRepository lessonRepository;

    @Autowired
    RecurringLessonParticipationRepository participationRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    AccountInvitationRepository invitationRepository;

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
    void lessonManagementIsAdminOnlyAndMutationsRequireCsrf() throws Exception {
        // given: 익명·COACH·PARENT·ADMIN 요청과 수업·회차 관리 엔드포인트
        MockHttpServletRequestBuilder createRequest = validCreateRequest();

        // when: 각 역할로 수업 관리 목록을 조회하고 ADMIN이 CSRF 없이 변경 요청을 전송
        // then: ADMIN만 목록을 조회하며 수업·참여·회차 변경은 모두 CSRF로 보호됨
        mockMvc.perform(get(LIST_PATH))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
        mockMvc.perform(get(LIST_PATH).with(user("coach").roles("COACH")))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
        mockMvc.perform(get(LIST_PATH).with(user("parent").roles("PARENT")))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
        mockMvc.perform(get(LIST_PATH).with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/list"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        mockMvc.perform(validCreateRequest()
                        .with(user("coach").roles("COACH"))
                        .with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
        mockMvc.perform(createRequest.with(admin()))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(LIST_PATH + "/1/end")
                        .with(admin())
                        .param("lastOperationDate", "2026-09-11"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(LIST_PATH + "/1/participations")
                        .with(admin())
                        .param("childId", "1")
                        .param("startDate", "2026-09-11"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(LIST_PATH + "/1/participations/1/end")
                        .with(admin()))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(LIST_PATH + "/1/participations/1/cancel")
                        .with(admin()))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(LIST_PATH + "/1/occurrences/2026-09-14/cancel")
                        .with(admin()))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(LIST_PATH + "/1/occurrences/2026-09-14/time")
                        .with(admin())
                        .param("changedStartTime", "18:00"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(LIST_PATH + "/1/occurrences/2026-09-14/restore")
                        .with(admin()))
                .andExpect(status().isForbidden());
        assertThat(lessonRepository.count()).isZero();
    }

    @Test
    void newLessonPageReturnsToLessonManagement() throws Exception {
        // given: 수업 관리 목록에서 수업 추가 화면으로 이동한 ADMIN

        // when: 수업 추가 화면을 조회
        // then: 시간과 KST 오늘 시작일만 입력받고 공통 관리자 디자인의 취소 링크와 no-store 헤더를 제공
        var result = mockMvc.perform(get(LIST_PATH + "/new").with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/new"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(model().attribute(
                        "recurringLessonCreateForm",
                        hasProperty("startDate", is(TODAY))
                ))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/lessons\""
                )))
                .andExpect(content().string(containsString("href=\"/css/admin-app.css\"")))
                .andExpect(content().string(containsString("href=\"/css/admin-schedule.css\"")))
                .andExpect(content().string(containsString("취소")))
                .andReturn();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains(
                        "id=\"startTime\" type=\"time\"",
                        "step=\"60\"",
                        "id=\"startDate\" type=\"date\"",
                        "value=\"2026-09-10\"",
                        "max=\"2026-09-10\""
                )
                .doesNotContain("<select id=\"startTime\"", "id=\"endDate\"");
    }

    @Test
    void lessonListShowsActiveAndEndedLessons() throws Exception {
        // given: 진행 중인 수업과 오늘 마지막 운영일을 기록한 종료 수업
        RecurringLesson active = lessonRepository.save(RecurringLesson.create(
                TODAY,
                LocalTime.of(17, 0),
                Set.of(DayOfWeek.TUESDAY)
        ));
        RecurringLesson ended = RecurringLesson.create(
                LocalDate.of(2026, 8, 1),
                LocalTime.of(19, 0),
                Set.of(DayOfWeek.THURSDAY)
        );
        ended.closeOn(TODAY);
        lessonRepository.save(ended);

        // when: ADMIN이 수업 관리 목록을 조회
        var result = mockMvc.perform(get(LIST_PATH).locale(Locale.KOREAN).with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/list"))
                .andReturn();

        // then: 두 수업의 시작일·진행 상태와 상세 링크를 표시하고 목록에는 관리 동작을 제공하지 않음
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains(
                        "href=\"" + LIST_PATH + "/" + active.getId() + "\"",
                        "href=\"" + LIST_PATH + "/" + ended.getId() + "\"",
                        "수업 시작일",
                        ">진행 중</span>",
                        ">종료</span>"
                )
                .doesNotContain(
                        "href=\"" + LIST_PATH + "/" + active.getId() + "/end\"",
                        "href=\"" + LIST_PATH + "/" + ended.getId() + "/end\"",
                        "/edit\""
                );
    }

    @Test
    void minutePrecisionTimeRemainsAvailableForOccurrenceChanges() throws Exception {
        // given: 17시 15분으로 저장된 진행 중인 반복수업
        RecurringLesson lesson = lessonRepository.save(RecurringLesson.create(
                LocalDate.of(2026, 9, 1),
                LocalTime.of(17, 15),
                Set.of(DayOfWeek.MONDAY)
        ));

        // when: ADMIN이 해당 날짜의 회차 관리 화면을 조회
        var detailResult = mockMvc.perform(get(LIST_PATH + "/" + lesson.getId())
                        .queryParam("date", "2026-09-14")
                        .with(admin()))
                .andExpect(status().isOk())
                .andReturn();
        // then: 분 단위 원래 시간이 회차 변경 입력에 그대로 표시됨
        assertThat(detailResult.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("id=\"changedStartTime\" type=\"time\"", "value=\"17:15");
    }

    @Test
    void adminCreatesLessonAndViewsDetailWithoutCaching() throws Exception {
        // given: 월·수·금 17시와 과거 수업 시작일 입력

        // when: ADMIN이 CSRF와 함께 수업을 생성하고 생성된 상세를 조회
        mockMvc.perform(validCreateRequest().with(admin()).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/admin/schedule/lessons/*"));
        long lessonId = lessonRepository.findAll().getFirst().getId();

        // then: 종료일 없이 저장하고 상세에 요일·시각·시작일·종료 동작만 표시하며 캐시하지 않음
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate()).isNull();
        mockMvc.perform(get(LIST_PATH + "/" + lessonId).with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/detail"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("href=\"/css/admin-schedule.css\"")))
                .andExpect(content().string(not(containsString(
                        "href=\"/css/schedule-calendar.css\""
                ))))
                .andExpect(content().string(containsString("월")))
                .andExpect(content().string(containsString("수")))
                .andExpect(content().string(containsString("금")))
                .andExpect(content().string(containsString("17:00")))
                .andExpect(content().string(containsString("수업 시작일")))
                .andExpect(content().string(containsString("2026-09-01")))
                .andExpect(content().string(containsString(
                        "href=\"" + LIST_PATH + "/" + lessonId + "/end\""
                )))
                .andExpect(content().string(containsString(
                        "현재 수업을 종료한 뒤 새 수업을 등록"
                )))
                .andExpect(content().string(containsString("수업 관리로 돌아가기")))
                .andExpect(content().string(not(containsString("수업 기간"))))
                .andExpect(content().string(not(containsString("/edit\""))))
                .andExpect(content().string(not(containsString("name=\"endDate\""))))
                .andExpect(content().string(not(containsString("회차 저장 방식"))))
                .andExpect(content().string(containsString("name=\"_csrf\"")));
    }

    @Test
    void lessonDetailShowsSelectedNormalOccurrenceWithOneTimeRow() throws Exception {
        // given: 월요일 17시 반복수업과 아직 변경되지 않은 9월 14일 회차
        long lessonId = createLesson();
        LocalDate lessonDate = LocalDate.of(2026, 9, 14);

        // when: ADMIN이 달력에서 해당 수업 회차의 상세로 이동
        // then: 선택 날짜를 유지하고 시간 한 행·휴강·시간 변경 동작만 표시함
        var result = mockMvc.perform(get(LIST_PATH + "/" + lessonId)
                        .queryParam("date", lessonDate.toString())
                        .with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/detail"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule?date=2026-09-14\""
                )))
                .andExpect(content().string(containsString(
                        "name=\"returnTo\" value=\"/admin/schedule/lessons/"
                                + lessonId + "?date=2026-09-14\""
                )))
                .andReturn();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("id=\"lesson-occurrence\"")
                .containsOnlyOnce("<dt>시간</dt>")
                .contains(
                        "<dd>17:00</dd>",
                        "class=\"schedule-facts compact-schedule-facts\"",
                        "class=\"calendar-occurrence-actions\"",
                        "class=\"calendar-time-change-form\"",
                        "href=\"" + LIST_PATH + "/" + lessonId + "/end\"",
                        ">휴강</button>",
                        "id=\"changedStartTime\" type=\"time\"",
                        "step=\"60\"",
                        "value=\"17:00\""
                )
                .doesNotContain(">되돌리기</button>", "<select id=\"changedStartTime\"");
    }

    @Test
    void lessonEndFormProvidesSafeDateMinimumAndSubmissionProtection() throws Exception {
        // given: 9월 1일부터 진행 중이고 종료일이 없는 반복수업
        long lessonId = createLesson();

        // when: ADMIN이 수업 종료 화면을 조회
        var result = mockMvc.perform(get(LIST_PATH + "/" + lessonId + "/end")
                        .locale(Locale.KOREAN)
                        .with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/end"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(model().attribute(
                        "recurringLessonEndForm",
                        hasProperty("lastOperationDate", is(TODAY))
                ))
                .andReturn();

        // then: KST 오늘을 기본값·최대값으로, 수업 시작일을 최솟값으로 제공하며 제출을 보호
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains(
                        "action=\"" + LIST_PATH + "/" + lessonId + "/end\"",
                        "id=\"lastOperationDate\" type=\"date\"",
                        "value=\"2026-09-10\"",
                        "min=\"2026-09-01\"",
                        "max=\"2026-09-10\"",
                        "data-submit-once",
                        "data-submit-status-target=\"lesson-end-status\"",
                        "data-confirm-message=\"선택한 날짜를 이 수업의 마지막 운영일로 지정할까요?\"",
                        "name=\"_csrf\""
                );
    }

    @Test
    void adminEndsLessonTodayAndDetailImmediatelyShowsEndedState() throws Exception {
        // given: 종료일이 없는 진행 중 반복수업
        long lessonId = lessonService.create(new RecurringLessonCommand(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        ));
        long lessonCount = lessonRepository.count();

        // when: ADMIN이 KST 오늘을 마지막 운영일로 제출
        var result = mockMvc.perform(post(LIST_PATH + "/" + lessonId + "/end")
                        .locale(Locale.KOREAN)
                        .with(admin())
                        .with(csrf())
                        .param("lastOperationDate", TODAY.toString()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(LIST_PATH + "/" + lessonId))
                .andReturn();

        // then: 같은 수업 행에 오늘을 기록하고 PRG 상세에서 즉시 종료 상태와 읽기 전용 정보를 표시
        assertThat(lessonRepository.count()).isEqualTo(lessonCount);
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate())
                .isEqualTo(TODAY);
        mockMvc.perform(get(LIST_PATH + "/" + lessonId)
                        .with(admin())
                        .flashAttrs(result.getFlashMap()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("수업의 마지막 운영일을 기록했습니다")))
                .andExpect(content().string(containsString(">종료</span>")))
                .andExpect(content().string(containsString("마지막 운영일(당일 포함)")))
                .andExpect(content().string(containsString("2026-09-10")))
                .andExpect(content().string(not(containsString(
                        "href=\"" + LIST_PATH + "/" + lessonId + "/end\""
                ))))
                .andExpect(content().string(not(containsString("name=\"childId\""))));
    }

    @ParameterizedTest(name = "[{index}] 잘못된 마지막 운영일 {0}")
    @CsvSource({
            "not-a-date, 마지막 운영일을 다시 입력해 주세요",
            "2026-08-31, 마지막 운영일은 수업 시작일 이상이고 오늘 또는 과거",
            "2026-09-11, 마지막 운영일은 수업 시작일 이상이고 오늘 또는 과거"
    })
    void invalidLessonEndDateKeepsInputAndDoesNotChangeLesson(
            String submittedDate,
            String expectedMessage
    ) throws Exception {
        // given: 종료일이 없는 진행 중 반복수업과 형식 또는 허용 범위를 벗어난 마지막 운영일
        long lessonId = lessonService.create(new RecurringLessonCommand(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        ));

        // when: ADMIN이 잘못된 마지막 운영일로 수업 종료를 제출
        var result = mockMvc.perform(post(LIST_PATH + "/" + lessonId + "/end")
                        .locale(Locale.KOREAN)
                        .with(admin())
                        .with(csrf())
                        .param("lastOperationDate", submittedDate))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/end"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();

        // then: 같은 폼에 안전한 현지화 오류와 입력값을 보존하고 수업 종료일은 변경하지 않음
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains(expectedMessage, "value=\"" + submittedDate + "\"")
                .doesNotContain("ScheduleValidationException", "Failed to convert");
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate()).isNull();
    }

    @Test
    void participationConflictKeepsLessonEndInputAndHistoryUnchanged() throws Exception {
        // given: 오늘 시작하는 참여 예정이 있는 종료일 없는 진행 중 반복수업
        Child child = saveChild("종료 충돌 학생", ChildStatus.ACTIVE);
        long lessonId = lessonService.create(new RecurringLessonCommand(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        ));
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                TODAY
        );

        // when: ADMIN이 오늘보다 이른 9월 9일로 수업 종료를 제출
        var result = mockMvc.perform(post(LIST_PATH + "/" + lessonId + "/end")
                        .locale(Locale.KOREAN)
                        .with(admin())
                        .with(csrf())
                        .param("lastOperationDate", "2026-09-09"))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/end"))
                .andReturn();

        // then: 참여 충돌 안내와 입력 날짜를 보존하며 수업과 참여 이력을 전혀 변경하지 않음
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains(
                        "마지막 운영일 뒤까지 이어지는 학생 참여기간이 있습니다",
                        "value=\"2026-09-09\""
                )
                .doesNotContain("ScheduleValidationException");
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate()).isNull();
        assertThat(participationRepository.findById(participationId)).isPresent();
    }

    @Test
    void lessonDetailShowsChangedTimeAndRestoreAction() throws Exception {
        // given: 월요일 17시 수업의 9월 14일 회차만 18시 15분으로 변경됨
        long lessonId = createLesson();
        LocalDate lessonDate = LocalDate.of(2026, 9, 14);
        occurrenceService.changeTime(lessonId, lessonDate, LocalTime.of(18, 15));

        // when: ADMIN이 변경된 회차의 수업 상세를 조회
        // then: 기존·표시 시간을 나누지 않고 변경 시각 한 행과 되돌리기 동작을 표시함
        var result = mockMvc.perform(get(LIST_PATH + "/" + lessonId)
                        .queryParam("date", lessonDate.toString())
                        .with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("기존 시간"))))
                .andExpect(content().string(not(containsString("표시 시간"))))
                .andReturn();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .containsOnlyOnce("<dt>시간</dt>")
                .contains(
                        "<dd>18:15</dd>",
                        ">휴강</button>",
                        ">되돌리기</button>",
                        "id=\"changedStartTime\" type=\"time\"",
                        "value=\"18:15\""
                )
                .doesNotContain("<select id=\"changedStartTime\"");
    }

    @Test
    void lessonDetailShowsOriginalTimeAndOnlyRestoreForCancelledOccurrence() throws Exception {
        // given: 월요일 17시 수업의 9월 14일 회차가 휴강 처리됨
        long lessonId = createLesson();
        LocalDate lessonDate = LocalDate.of(2026, 9, 14);
        occurrenceService.cancel(lessonId, lessonDate);

        // when: ADMIN이 휴강 회차의 수업 상세를 조회
        // then: 원래 시각 한 행을 유지하고 휴강·시간변경 대신 되돌리기만 표시함
        var result = mockMvc.perform(get(LIST_PATH + "/" + lessonId)
                        .queryParam("date", lessonDate.toString())
                        .with(admin()))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .containsOnlyOnce("<dt>시간</dt>")
                .contains("<dd>17:00</dd>", ">되돌리기</button>")
                .doesNotContain(">휴강</button>", "name=\"changedStartTime\"");
    }

    @Test
    void occurrenceMutationsRedirectToSelectedLessonDetail() throws Exception {
        // given: 월요일 17시 반복수업의 9월 14일·21일 회차
        long lessonId = createLesson();
        LocalDate cancelledDate = LocalDate.of(2026, 9, 14);
        LocalDate changedDate = LocalDate.of(2026, 9, 21);

        // when: ADMIN이 휴강·시간변경·되돌리기를 CSRF와 함께 차례로 요청
        mockMvc.perform(post(LIST_PATH + "/" + lessonId
                        + "/occurrences/" + cancelledDate + "/cancel")
                        .with(admin()).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(
                        LIST_PATH + "/" + lessonId
                                + "?date=2026-09-14#lesson-occurrence"
                ));
        assertThat(occurrenceService.findAllIncludingExceptions(
                cancelledDate,
                cancelledDate
        ).getFirst().status().name()).isEqualTo("CANCELLED");

        mockMvc.perform(post(LIST_PATH + "/" + lessonId
                        + "/occurrences/" + changedDate + "/time")
                        .with(admin()).with(csrf())
                        .param("changedStartTime", "18:15"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(
                        LIST_PATH + "/" + lessonId
                                + "?date=2026-09-21#lesson-occurrence"
                ));
        assertThat(occurrenceService.findAllIncludingExceptions(
                changedDate,
                changedDate
        ).getFirst().effectiveStartTime()).isEqualTo(LocalTime.of(18, 15));

        mockMvc.perform(post(LIST_PATH + "/" + lessonId
                        + "/occurrences/" + changedDate + "/restore")
                        .with(admin()).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(
                        LIST_PATH + "/" + lessonId
                                + "?date=2026-09-21#lesson-occurrence"
                ));

        // then: 각 작업은 선택 회차 상태를 변경하고 같은 날짜의 수업 상세로 PRG함
        assertThat(occurrenceService.findAllIncludingExceptions(
                changedDate,
                changedDate
        ).getFirst().status().name()).isEqualTo("NORMAL");
    }

    @Test
    void detailOffersOnlyActiveStudentsAndLeavesStartDateForAdminInput() throws Exception {
        // given: 배정 후보 ACTIVE·INACTIVE 학생과 이미 명단에 등록된 ACTIVE 학생
        Child activeChild = saveChild("활성 학생", ChildStatus.ACTIVE);
        saveChild("비활성 학생", ChildStatus.INACTIVE);
        Child enrolledChild = saveChild("명단 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson();
        lessonService.enroll(
                lessonId,
                enrolledChild.getId(),
                TODAY.minusDays(1)
        );

        // when: ADMIN이 수업 상세의 학생 추가 폼을 조회
        var result = mockMvc.perform(get(LIST_PATH + "/" + lessonId).with(admin()))
                .andExpect(status().isOk())
                .andExpect(model().attribute(
                        "participationStartForm",
                        hasProperty("startDate", nullValue())
                ))
                .andExpect(content().string(containsString("활성 학생")))
                .andExpect(content().string(not(containsString("비활성 학생"))))
                .andExpect(content().string(containsString(
                        "value=\"" + activeChild.getId() + "\""
                )))
                .andExpect(content().string(not(containsString("name=\"endDate\""))))
                .andExpect(content().string(not(containsString("학생 삭제"))))
                .andReturn();

        // then: 명단에는 이름·수강 중 상태·즉시 종료만 표시하고 후보 추가는 접힌 보조 UI로 제공함
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains(
                        "href=\"/admin/children/" + enrolledChild.getId() + "\"",
                        ">수강 중</span>",
                        "/participations/",
                        "/end\"",
                        "오늘 날짜로 이 학생의 수강을 종료할까요?",
                        "<details class=\"participation-add-details\">",
                        "name=\"startDate\""
                )
                .doesNotContain(
                        TODAY.minusDays(1).toString(),
                        "name=\"lastLessonDate\""
                )
                .containsSubsequence(
                        "class=\"participation-list\"",
                        "href=\"/admin/children/" + enrolledChild.getId() + "\"",
                        "<details class=\"participation-add-details\">"
                );
    }

    @Test
    void endedLessonDetailShowsDatesWithoutManagementForms() throws Exception {
        // given: 8월 1일에 시작해 9월 5일에 종료된 반복수업
        RecurringLesson ended = RecurringLesson.create(
                LocalDate.of(2026, 8, 1),
                LocalTime.of(17, 0),
                Set.of(DayOfWeek.MONDAY)
        );
        ended.closeOn(LocalDate.of(2026, 9, 5));
        long lessonId = lessonRepository.save(ended).getId();

        // when: ADMIN이 과거 캘린더 회차를 선택해 종료된 수업 상세를 조회
        var result = mockMvc.perform(get(LIST_PATH + "/" + lessonId)
                        .queryParam("date", "2026-08-31")
                        .with(admin()))
                .andExpect(status().isOk())
                .andReturn();

        // then: 시작일·마지막 운영일·과거 회차는 표시하되 어떤 관리 폼도 제공하지 않음
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains(
                        "수업 시작일",
                        "2026-08-01",
                        "마지막 운영일(당일 포함)",
                        "2026-09-05",
                        ">종료</span>",
                        "id=\"lesson-occurrence\""
                )
                .doesNotContain(
                        "<span aria-hidden=\"true\"> ~ </span>",
                        "href=\"" + LIST_PATH + "/" + lessonId + "/end\"",
                        "/occurrences/",
                        "id=\"changedStartTime\"",
                        "name=\"childId\"",
                        "name=\"lastLessonDate\""
                );
    }

    @Test
    void adminCancelsPlannedParticipationAndStudentBecomesCandidateAgain() throws Exception {
        // given: 9월 21일부터 28일까지 참여 예정인 ACTIVE 학생과 진행 중인 반복수업
        Child child = saveChild("취소 예정 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson();
        RecurringLesson lesson = lessonRepository.findById(lessonId).orElseThrow();
        long participationId = participationRepository.saveAndFlush(
                RecurringLessonParticipation.create(
                        lesson,
                        child.getId(),
                        LocalDate.of(2026, 9, 21),
                        LocalDate.of(2026, 9, 28)
                )
        ).getId();

        // when: ADMIN이 유한 참여 예정의 취소 버튼을 확인하고 CSRF와 함께 요청
        mockMvc.perform(get(LIST_PATH + "/" + lessonId).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "action=\"/admin/schedule/lessons/" + lessonId
                                + "/participations/" + participationId + "/cancel\""
                )));
        var result = mockMvc.perform(post(LIST_PATH + "/" + lessonId
                        + "/participations/" + participationId + "/cancel")
                        .with(admin())
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(LIST_PATH + "/" + lessonId + "#participations"))
                .andReturn();

        // then: 종료일이 있는 미래 참여 행이 사라지고 같은 학생을 다시 추가할 수 있음
        assertThat(participationRepository.findById(participationId)).isEmpty();
        mockMvc.perform(get(LIST_PATH + "/" + lessonId)
                        .with(admin())
                        .flashAttrs(result.getFlashMap()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("참여 예정을 취소했습니다")))
                .andExpect(content().string(containsString("취소 예정 학생")))
                .andExpect(content().string(containsString(
                        "value=\"" + child.getId() + "\""
                )));
    }

    @Test
    void lessonDetailCannotEndFuturePlannedParticipation() throws Exception {
        // given: 내일부터 시작할 참여 예정과 기존 수업 상세의 종료 URL
        Child child = saveChild("수업 상세 예정 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson();
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                TODAY.plusDays(1)
        );

        // when: ADMIN이 화면을 우회해 예정 참여의 즉시 종료를 요청
        var result = mockMvc.perform(post(LIST_PATH + "/" + lessonId
                        + "/participations/" + participationId + "/end")
                        .with(admin())
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(LIST_PATH + "/" + lessonId + "#participations"))
                .andReturn();

        // then: 종료일을 저장하지 않고 예정 취소를 사용하라는 안전한 오류를 표시함
        assertThat(participationRepository.findById(participationId))
                .get()
                .extracting(RecurringLessonParticipation::getEndDate)
                .isNull();
        mockMvc.perform(get(LIST_PATH + "/" + lessonId)
                        .with(admin())
                        .flashAttrs(result.getFlashMap()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("아직 시작하지 않은")));
    }

    @Test
    void futureLessonStartDateShowsFieldErrorAndKeepsSubmittedValues() throws Exception {
        // given: 올바른 요일·시각과 KST 오늘보다 하루 늦은 수업 시작일

        // when: ADMIN이 미래 시작일로 수업 생성을 제출
        // then: 생성하지 않고 시작일 필드 오류와 제출값을 같은 화면에 표시
        mockMvc.perform(post(LIST_PATH)
                        .with(admin())
                        .with(csrf())
                        .param("weekdays", "MONDAY")
                        .param("startTime", "17:00")
                        .param("startDate", "2026-09-11"))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/new"))
                .andExpect(content().string(containsString(
                        "수업 시작일은 오늘 또는 과거 날짜여야 합니다"
                )))
                .andExpect(content().string(containsString("value=\"2026-09-11\"")))
                .andExpect(content().string(containsString("max=\"2026-09-10\"")))
                .andExpect(content().string(containsString("aria-invalid=\"true\"")));
        assertThat(lessonRepository.count()).isZero();
    }

    @Test
    void invalidParticipationStartDateShowsLocalizedErrorAfterRedirect() throws Exception {
        // given: ACTIVE 학생과 학생을 추가할 수 있는 반복수업
        Child child = saveChild("날짜 오류 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson();

        // when: ADMIN이 형식이 잘못된 참여 시작일을 제출
        var result = mockMvc.perform(post(LIST_PATH + "/" + lessonId + "/participations")
                        .with(admin())
                        .with(csrf())
                        .param("childId", child.getId().toString())
                        .param("startDate", "not-a-date"))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        // then: 기술적인 변환 오류 대신 현지화된 안내를 표시하고 참여 이력을 만들지 않음
        mockMvc.perform(get(LIST_PATH + "/" + lessonId).with(admin())
                        .flashAttrs(result.getFlashMap()))
                .andExpect(status().isOk())
                .andExpect(model().attribute("participationStartFormHasErrors", true))
                .andExpect(content().string(containsString("참여 시작일을 다시 입력해 주세요")))
                .andExpect(content().string(containsString(
                        "<details class=\"participation-add-details\" open=\"open\">"
                )))
                .andExpect(content().string(not(containsString("Failed to convert"))));
        assertThat(participationRepository.count()).isZero();
    }

    @Test
    void adminEndsParticipationAndRejoinsWithNewHistory() throws Exception {
        // given: ACTIVE 학생과 9월 1일부터 시작하는 반복수업
        Child child = saveChild("수강 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson();

        // when: 학생 추가, KST 오늘 수강 종료, 다음 날 재참여를 차례로 요청
        mockMvc.perform(post(LIST_PATH + "/" + lessonId + "/participations")
                        .with(admin())
                        .with(csrf())
                        .param("childId", child.getId().toString())
                        .param("startDate", "2026-09-01"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(
                        LIST_PATH + "/" + lessonId + "#participations"
                ));
        long firstParticipationId = participationRepository.findAll().getFirst().getId();
        mockMvc.perform(post(LIST_PATH + "/" + lessonId
                        + "/participations/" + firstParticipationId + "/end")
                        .with(admin())
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());
        mockMvc.perform(post(LIST_PATH + "/" + lessonId + "/participations")
                        .with(admin())
                        .with(csrf())
                        .param("childId", child.getId().toString())
                        .param("startDate", TODAY.plusDays(1).toString()))
                .andExpect(status().is3xxRedirection());

        // then: 첫 참여는 KST 오늘로 남고 그 다음 날부터 새 참여 행이 추가됨
        assertThat(participationRepository
                .findAllByRecurringLesson_IdAndChildIdOrderByStartDateAscIdAsc(
                        lessonId,
                        child.getId()
                ))
                .extracting(
                        RecurringLessonParticipation::getStartDate,
                        RecurringLessonParticipation::getEndDate
                )
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                LocalDate.of(2026, 9, 1),
                                TODAY
                        ),
                        org.assertj.core.groups.Tuple.tuple(
                                TODAY.plusDays(1),
                                null
                        )
                );
    }

    @Test
    void overlappingParticipationShowsSafeErrorAfterRedirect() throws Exception {
        // given: ACTIVE 학생에게 이미 열린 참여기간이 있는 수업
        Child child = saveChild("중복 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson();
        lessonService.enroll(lessonId, child.getId(), LocalDate.of(2026, 9, 1));

        // when: 같은 학생을 다시 추가하고 리다이렉트된 상세 화면을 조회
        var result = mockMvc.perform(post(LIST_PATH + "/" + lessonId + "/participations")
                        .with(admin())
                        .with(csrf())
                        .param("childId", child.getId().toString())
                        .param("startDate", "2026-09-10"))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        // then: 겹침 오류를 노출하고 학생 이름이나 기간을 URL에 포함하지 않음
        assertThat(result.getResponse().getRedirectedUrl())
                .isEqualTo(LIST_PATH + "/" + lessonId + "#participations")
                .doesNotContain("중복 학생", "2026-09-10");
        mockMvc.perform(get(LIST_PATH + "/" + lessonId).with(admin())
                        .flashAttrs(result.getFlashMap()))
                .andExpect(status().isOk())
                .andExpect(model().attribute(
                        "participationStartForm",
                        hasProperty("startDate", is(LocalDate.of(2026, 9, 10)))
                ))
                .andExpect(content().string(containsString("겹치는 참여기간")));
        assertThat(participationRepository.count()).isEqualTo(1);
    }

    @Test
    void participationEndIgnoresClientDateAndUsesBusinessToday() throws Exception {
        // given: 9월 1일부터 반복수업을 수강 중인 ACTIVE 학생
        Child child = saveChild("종료일 오류 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson();
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 9, 1)
        );

        // when: ADMIN이 제거된 과거 날짜 파라미터를 임의로 덧붙여 수강 종료를 요청
        var result = mockMvc.perform(post(LIST_PATH + "/" + lessonId
                        + "/participations/" + participationId + "/end")
                        .with(admin())
                        .with(csrf())
                        .param("lastLessonDate", "2026-08-31"))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        // then: 클라이언트 날짜를 무시하고 KST 오늘로 종료하며 날짜 입력 UI를 노출하지 않음
        mockMvc.perform(get(LIST_PATH + "/" + lessonId).with(admin())
                        .flashAttrs(result.getFlashMap()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "오늘 날짜로 수강을 종료했습니다"
                )))
                .andExpect(content().string(not(containsString(
                        "name=\"lastLessonDate\""
                ))));
        assertThat(participationRepository.findById(participationId).orElseThrow().getEndDate())
                .isEqualTo(TODAY);
    }

    @Test
    void recurringLessonEditEndpointsAreRemoved() throws Exception {
        // given: 과거부터 진행 중인 월요일 수업
        long lessonId = createLesson();

        // when: ADMIN이 제거된 수정 화면과 저장 주소로 직접 요청
        // then: GET은 존재하지 않는 경로로, POST는 허용하지 않는 메서드로 거부되고 수업은 바뀌지 않음
        mockMvc.perform(get(LIST_PATH + "/" + lessonId + "/edit").with(admin()))
                .andExpect(status().isNotFound());
        mockMvc.perform(post(LIST_PATH + "/" + lessonId)
                        .with(admin())
                        .with(csrf())
                        .param("weekdays", "TUESDAY", "THURSDAY")
                        .param("startTime", "18:00")
                        .param("startDate", TODAY.toString()))
                .andExpect(status().isMethodNotAllowed());
        RecurringLesson unchanged = lessonRepository.findByIdWithWeekdays(lessonId).orElseThrow();
        assertThat(unchanged.getWeekdays()).containsExactly(DayOfWeek.MONDAY);
        assertThat(unchanged.getStartTime()).isEqualTo(LocalTime.of(17, 0));
        assertThat(lessonRepository.count()).isEqualTo(1);
    }

    @Test
    void missingLessonReturnsGenericNoStoreNotFoundPage() throws Exception {
        // given: 존재하지 않는 양수 수업 ID

        // when: ADMIN이 해당 상세를 조회
        // then: 내부 정보 없이 공통 404 화면과 no-store 헤더를 반환
        mockMvc.perform(get(LIST_PATH + "/999999").with(admin()))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("페이지를 찾을 수 없습니다")));
    }

    @Test
    void endedLessonManagementRequestsReturnNotFoundInsteadOfImpossibleForms() throws Exception {
        // given: KST 오늘보다 전에 종료된 과거 반복수업
        RecurringLesson ended = RecurringLesson.create(
                LocalDate.of(2026, 8, 1),
                LocalTime.of(17, 0),
                Set.of(DayOfWeek.MONDAY)
        );
        ended.closeOn(LocalDate.of(2026, 8, 31));
        long lessonId = lessonRepository.save(ended).getId();

        // when: ADMIN이 종료된 수업의 상세와 종료 화면을 조회
        // then: 상세에는 관리 폼이 없고 다시 종료하려는 요청은 공통 404를 반환
        mockMvc.perform(get(LIST_PATH + "/" + lessonId).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString(
                        "href=\"" + LIST_PATH + "/" + lessonId + "/end\""
                ))))
                .andExpect(content().string(not(containsString("name=\"childId\""))))
                .andExpect(content().string(not(containsString("name=\"lastLessonDate\""))));
        mockMvc.perform(get(LIST_PATH + "/" + lessonId + "/end").with(admin()))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
    }

    private MockHttpServletRequestBuilder validCreateRequest() {
        return post(LIST_PATH)
                .param("weekdays", "MONDAY", "WEDNESDAY", "FRIDAY")
                .param("startTime", "17:00")
                .param("startDate", "2026-09-01");
    }

    private long createLesson() {
        return lessonService.create(new RecurringLessonCommand(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        ));
    }

    private Child saveChild(String name, ChildStatus status) {
        AppUser parent = appUserRepository.save(
                AppUser.createInvitedParent(name + " 학부모", null, null)
        );
        return childRepository.save(Child.create(
                parent,
                name,
                status,
                SwimLevel.UNASSESSED
        ));
    }

    private static RequestPostProcessor admin() {
        return user("admin").roles("ADMIN");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedScheduleWebClock() {
            return Clock.fixed(
                    Instant.parse("2026-09-10T00:00:00Z"),
                    ZoneOffset.UTC
            );
        }
    }
}
