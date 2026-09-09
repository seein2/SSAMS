package com.ssams.schedule.web.admin;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.application.FacilityClosureService;
import com.ssams.schedule.application.ScheduleEventService;
import com.ssams.schedule.application.ScheduleEventService.CreateCommand;
import com.ssams.schedule.domain.ScheduleEvent;
import com.ssams.schedule.repository.ScheduleEventRepository;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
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

@Import({
        TestcontainersConfiguration.class,
        AdminScheduleEventWebIntegrationTest.FixedClockConfiguration.class
})
@AutoConfigureMockMvc
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class AdminScheduleEventWebIntegrationTest {

    private static final String LIST_PATH = "/admin/schedule/events";
    private static final Instant NOW = Instant.parse("2026-09-10T00:00:00Z");
    private static final LocalDate FUTURE_DATE = LocalDate.of(2026, 9, 11);

    @Autowired
    MockMvc mockMvc;

    @Autowired
    ScheduleEventService eventService;

    @Autowired
    ScheduleEventRepository eventRepository;

    @Autowired
    FacilityClosureService closureService;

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
        eventRepository.deleteAllInBatch();
        jdbcTemplate.update("DELETE FROM facility_closure");
        invitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @Test
    void eventManagementIsAdminOnlyAndEveryMutationRequiresCsrf() throws Exception {
        // given: 수정·숨김 가능한 미래 일정과 유효한 일정 등록 요청
        long eventId = createAllEvent("관리 일정");

        // when: 익명·COACH·PARENT가 관리 화면에 접근하고 ADMIN이 CSRF 없이 변경 요청
        // then: ADMIN 목록에 상세 링크만 제공하고 등록·수정·숨김 모두 CSRF가 없으면 거부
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
                .andExpect(view().name("schedule/admin/events/list"))
                .andExpect(content().string(containsString("href=\"/css/admin-app.css\"")))
                .andExpect(content().string(containsString("href=\"/css/admin-schedule.css\"")))
                .andExpect(content().string(containsString("특별 일정 관리")))
                .andExpect(content().string(containsString("특별 일정 추가")))
                .andExpect(content().string(containsString(
                        "<article class=\"schedule-list-item\">"
                )))
                .andExpect(content().string(containsString("관리 일정")))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/events/" + eventId + "\""
                )))
                .andExpect(content().string(not(containsString(
                        "href=\"/admin/schedule/events/" + eventId + "/edit\""
                ))))
                .andExpect(content().string(not(containsString(
                        "action=\"/admin/schedule/events/" + eventId + "/hide\""
                ))))
                .andExpect(content().string(not(containsString(
                        "name=\"returnToList\" value=\"true\""
                ))))
                .andExpect(content().string(not(containsString(
                        "data-confirm-message=\"“관리 일정” 일정을 삭제할까요? "
                                + "삭제 후 복구할 수 없습니다.\""
                ))))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/events/new\""
                )));
        mockMvc.perform(validCreateRequest().with(user("coach").roles("COACH")).with(csrf()))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
        mockMvc.perform(validCreateRequest().with(admin()))
                .andExpect(status().isForbidden());
        mockMvc.perform(validUpdateRequest(eventId).with(admin()))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(LIST_PATH + "/" + eventId + "/hide").with(admin()))
                .andExpect(status().isForbidden());
        assertThat(eventRepository.findById(eventId).orElseThrow().getStatus())
                .isEqualTo(ScheduleEvent.Status.ACTIVE);
    }

    @Test
    void formsUseNoStoreCsrfAndOnlyOfferActiveChildren() throws Exception {
        // given: 선택 가능한 ACTIVE 학생과 선택지에서 제외할 INACTIVE 학생
        Child laterName = saveChild("하늘", ChildStatus.ACTIVE);
        Child earlierName = saveChild("가람", ChildStatus.ACTIVE);
        saveChild("비활성 제외 학생", ChildStatus.INACTIVE);

        // when: ADMIN이 달력에서 선택한 날짜와 함께 일정 등록 화면을 조회
        // then: 날짜를 편집 가능한 값으로 채우고 ACTIVE 학생만 이름순 단순 목록으로 노출
        mockMvc.perform(get(LIST_PATH + "/new")
                        .queryParam("date", "2026-09-15")
                        .with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/events/new"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(containsString("<noscript>")))
                .andExpect(content().string(containsString("disabled=\"disabled\"")))
                .andExpect(content().string(containsString("aria-current=\"page\"")))
                .andExpect(content().string(containsString("id=\"title\"")))
                .andExpect(content().string(containsString(
                        "id=\"title\" type=\"text\" maxlength=\"100\" required"
                )))
                .andExpect(content().string(containsString(
                        "id=\"startTime\" type=\"time\" step=\"60\" required"
                )))
                .andExpect(content().string(not(containsString("name=\"type\""))))
                .andExpect(content().string(containsString(
                        "name=\"eventDates\" value=\"2026-09-15\""
                )))
                .andExpect(content().string(containsString(
                        "name=\"returnTo\" "
                                + "value=\"/admin/schedule/events/new\""
                )))
                .andExpect(content().string(containsString("data-event-target-list")))
                .andExpect(content().string(containsString("data-select-all-targets")))
                .andExpect(content().string(containsString("data-clear-targets")))
                .andExpect(content().string(containsString("가람")))
                .andExpect(content().string(containsString("하늘")))
                .andExpect(content().string(org.hamcrest.Matchers.stringContainsInOrder(
                        "가람",
                        "하늘"
                )))
                .andExpect(content().string(containsString(
                        "id=\"selectedChild-" + earlierName.getId() + "\""
                )))
                .andExpect(content().string(containsString(
                        "id=\"selectedChild-" + laterName.getId() + "\""
                )))
                .andExpect(content().string(not(containsString("비활성 제외 학생"))));
    }

    @Test
    void createDisplaysKoreanLocalDateTimeAndStoresUtcWithoutAllTargetRows()
            throws Exception {
        // given: KST 2026년 9월 11일 18시 30분의 제목이 있는 전체 대상 일정

        // when: ADMIN이 CSRF와 함께 일정을 등록
        mockMvc.perform(post(LIST_PATH)
                        .with(admin())
                        .with(csrf())
                        .param("title", "  구청장배 수영 대회  ")
                        .param("eventDates", "2026-09-11")
                        .param("startTime", "18:30")
                        .param("targetScope", "ALL"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(LIST_PATH));
        ScheduleEvent stored = eventRepository.findAll().getFirst();

        // then: 정규화한 제목과 UTC 시각을 저장하고 KST 조회와 상세의 수정·삭제 동작을 제공
        assertThat(stored.getStartAt()).isEqualTo(Instant.parse("2026-09-11T09:30:00Z"));
        assertThat(stored.getTitle()).isEqualTo("구청장배 수영 대회");
        assertThat(targetCount(stored.getId())).isZero();
        mockMvc.perform(get(LIST_PATH).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("구청장배 수영 대회")))
                .andExpect(content().string(containsString("2026-09-11 · 18:30")));
        mockMvc.perform(get(LIST_PATH + "/" + stored.getId()).with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/events/detail"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("날짜 · 시간")))
                .andExpect(content().string(not(containsString("Asia/Seoul"))))
                .andExpect(content().string(containsString("전체 학생")))
                .andExpect(content().string(containsString(
                        "일정 시작 시점까지 등록된 학생도 포함됩니다."
                )))
                .andExpect(content().string(not(containsString("id=\"event-targets-heading\""))))
                .andExpect(content().string(containsString("name=\"_csrf\"")))
                .andExpect(content().string(containsString(
                        "href=\"" + LIST_PATH + "/" + stored.getId() + "/edit\""
                )))
                .andExpect(content().string(containsString(
                        "action=\"" + LIST_PATH + "/" + stored.getId() + "/hide\""
                )))
                .andExpect(content().string(containsString(
                        "data-confirm-message=\"“구청장배 수영 대회” 일정을 삭제할까요? "
                                + "삭제 후 복구할 수 없습니다.\""
                )));
    }

    @Test
    void closureAddedAfterFormOpenRequiresFreshExplicitConfirmation() throws Exception {
        // given: 관리자가 아직 휴관일이 아닌 날짜의 일정 등록 화면을 먼저 연 상태
        mockMvc.perform(get(LIST_PATH + "/new")
                        .queryParam("date", FUTURE_DATE.toString())
                        .with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString(
                        "data-closure-confirmation-panel"
                ))));
        closureService.createCustom(List.of(FUTURE_DATE), "구청 시설 점검");

        // when: 열린 화면에서 확인 없이 저장한 뒤 서버가 보여 준 같은 날짜를 확인해 재요청
        mockMvc.perform(validCreateRequest().with(admin()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/events/new"))
                .andExpect(content().string(containsString(
                        "선택한 날짜는 휴관일입니다"
                )))
                .andExpect(content().string(containsString("구청 시설 점검")))
                .andExpect(content().string(containsString(
                        "data-closure-confirmation-panel"
                )))
                .andExpect(content().string(containsString(
                        "data-closure-date=\"2026-09-11\""
                )));
        assertThat(eventRepository.count()).isZero();

        mockMvc.perform(validCreateRequest()
                        .with(admin())
                        .with(csrf())
                        .param("closureConfirmedDates", FUTURE_DATE.toString()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(LIST_PATH));

        // then: 최초 요청은 저장하지 않고 정확한 휴관일 확인이 포함된 일정 한 건만 등록
        assertThat(eventRepository.count()).isEqualTo(1);
        assertThat(eventRepository.findAll().getFirst().getTitle()).isEqualTo("등록할 일정");
    }

    @Test
    void invalidBindingAndTargetRequestsShowSafeLocalizedErrors() throws Exception {
        // given: ACTIVE 학생과 날짜 형식 오류·빈 제목·빈 대상·중복 대상을 각각 담은 요청
        Child child = saveChild("중복 대상 학생", ChildStatus.ACTIVE);

        // when: 잘못된 날짜, 공백 제목과 잘못된 SELECTED 대상을 제출
        // then: 기술 오류나 일부 저장 없이 안전한 현지화 오류와 기존 화면을 반환
        mockMvc.perform(post(LIST_PATH)
                        .with(admin())
                        .with(csrf())
                        .param("title", "유효한 일정")
                        .param("eventDates", "not-a-date")
                        .param("startTime", "17:00")
                        .param("targetScope", "ALL"))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/events/new"))
                .andExpect(content().string(containsString("날짜를 YYYY-MM-DD 형식으로 쉼표로 구분해 입력")))
                .andExpect(content().string(not(containsString("Failed to convert"))));
        mockMvc.perform(post(LIST_PATH)
                        .with(admin())
                        .with(csrf())
                        .param("title", "   ")
                        .param("eventDates", "2026-09-11")
                        .param("startTime", "17:00")
                        .param("targetScope", "ALL"))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/events/new"))
                .andExpect(content().string(containsString("특별 일정 제목을 입력")));
        mockMvc.perform(post(LIST_PATH)
                        .with(admin())
                        .with(csrf())
                        .param("title", "대상 없는 일정")
                        .param("eventDates", "2026-09-11")
                        .param("startTime", "17:00")
                        .param("targetScope", "SELECTED"))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/events/new"))
                .andExpect(content().string(containsString("대상 범위와 선택 학생")));
        mockMvc.perform(post(LIST_PATH)
                        .with(admin())
                        .with(csrf())
                        .param("title", "중복 대상 일정")
                        .param("eventDates", "2026-09-11")
                        .param("startTime", "17:00")
                        .param("targetScope", "SELECTED")
                        .param(
                                "selectedChildIds",
                                child.getId().toString(),
                                child.getId().toString()
                        ))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/events/new"))
                .andExpect(content().string(containsString("대상 범위와 선택 학생")));
        assertThat(eventRepository.count()).isZero();
    }

    @Test
    void adminUpdatesFutureEventAndTargetScope() throws Exception {
        // given: ACTIVE 학생 한 명을 선택한 미래 일정
        Child child = saveChild("수정 전 대상", ChildStatus.ACTIVE);
        long eventId = createSelectedEvent("수정 전 보충", child.getId());

        // when: 수정 화면을 연 뒤 제목·다음 날 19시·ALL 대상으로 변경
        mockMvc.perform(get(LIST_PATH + "/" + eventId + "/edit").with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/events/edit"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("수정 전 대상")))
                .andExpect(content().string(containsString(
                        "<strong data-selected-target-count>1</strong>"
                )))
                .andExpect(content().string(containsString("name=\"_csrf\"")));
        mockMvc.perform(post(LIST_PATH + "/" + eventId)
                        .with(admin())
                        .with(csrf())
                        .param("title", "  단체 사진 촬영  ")
                        .param("eventDate", "2026-09-12")
                        .param("startTime", "19:00")
                        .param("targetScope", "ALL"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(LIST_PATH + "/" + eventId));

        // then: 같은 일정 행의 내용과 UTC 시각이 바뀌고 기존 선택 관계는 제거
        ScheduleEvent updated = eventRepository.findById(eventId).orElseThrow();
        assertThat(updated.getTitle()).isEqualTo("단체 사진 촬영");
        assertThat(updated.getTargetScope()).isEqualTo(ScheduleEvent.TargetScope.ALL);
        assertThat(updated.getStartAt()).isEqualTo(Instant.parse("2026-09-12T10:00:00Z"));
        assertThat(targetCount(eventId)).isZero();
    }

    @Test
    void inactiveExistingTargetIsReadOnlyAndPreservedDuringFutureEdit() throws Exception {
        // given: 선택 대상이 된 뒤 INACTIVE로 바뀐 학생과 새 ACTIVE 학생이 있는 미래 일정
        Child inactiveTarget = saveChild("보존할 비활성 대상", ChildStatus.ACTIVE);
        Child activeTarget = saveChild("새 활성 대상", ChildStatus.ACTIVE);
        long eventId = createSelectedEvent("대상 이력 일정", inactiveTarget.getId());
        setChildStatus(inactiveTarget.getId(), ChildStatus.INACTIVE);

        // when: ADMIN이 수정 화면에서 새 ACTIVE 학생만 선택해 저장
        mockMvc.perform(get(LIST_PATH + "/" + eventId + "/edit").with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("보존할 비활성 대상")))
                .andExpect(content().string(containsString(
                        "<strong data-selected-target-count>0</strong>"
                )))
                .andExpect(content().string(not(containsString(
                        "id=\"selectedChild-" + inactiveTarget.getId() + "\""
                ))))
                .andExpect(content().string(containsString(
                        "id=\"selectedChild-" + activeTarget.getId() + "\""
                )));
        mockMvc.perform(post(LIST_PATH + "/" + eventId)
                        .with(admin())
                        .with(csrf())
                        .param("title", "대상 이력 일정")
                        .param("eventDate", "2026-09-12")
                        .param("startTime", "17:30")
                        .param("targetScope", "SELECTED")
                        .param("selectedChildIds", activeTarget.getId().toString()))
                .andExpect(status().is3xxRedirection());

        // then: 기존 INACTIVE 대상은 읽기 전용 이력으로 남고 새 ACTIVE 대상도 함께 저장
        assertThat(targetIds(eventId))
                .containsExactlyInAnyOrder(inactiveTarget.getId(), activeTarget.getId());
        mockMvc.perform(get(LIST_PATH + "/" + eventId).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(matchesPattern(
                        "(?s).*<dt>\\s*대상 범위\\s*</dt>\\s*"
                                + "<dd>\\s*<span>\\s*선택 학생\\s*</span>\\s*</dd>.*"
                )))
                .andExpect(content().string(containsString(
                        "class=\"schedule-section event-targets-section\""
                )))
                .andExpect(content().string(containsString("id=\"event-targets-heading\"")))
                .andExpect(content().string(containsString("보존할 비활성 대상")))
                .andExpect(content().string(containsString("새 활성 대상")));
    }

    @Test
    void startedEventCannotOpenOrSubmitEditButDetailRemainsReadable() throws Exception {
        // given: UTC 시간이 현재와 같아져 이미 시작된 일정
        long eventId = createAllEvent("이미 시작된 일정");
        setEventStartAt(eventId, "2026-09-10 00:00:00.000000");

        // when: ADMIN이 목록·상세·수정 화면을 조회하고 형식이 잘못된 수정 POST도 직접 요청
        // then: 목록은 상세 링크만 제공하고 상세의 삭제는 유지하며 edit GET·POST는 no-store 404로 거부
        mockMvc.perform(get(LIST_PATH).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "href=\"" + LIST_PATH + "/" + eventId + "\""
                )))
                .andExpect(content().string(not(containsString(
                        "href=\"/admin/schedule/events/" + eventId + "/edit\""
                ))))
                .andExpect(content().string(not(containsString(
                        "action=\"/admin/schedule/events/" + eventId + "/hide\""
                ))));
        mockMvc.perform(get(LIST_PATH + "/" + eventId).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("이미 시작된 일정")))
                .andExpect(content().string(containsString(
                        "action=\"" + LIST_PATH + "/" + eventId + "/hide\""
                )))
                .andExpect(content().string(not(containsString("특별 일정 수정"))));
        mockMvc.perform(get(LIST_PATH + "/" + eventId + "/edit").with(admin()))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        mockMvc.perform(post(LIST_PATH + "/" + eventId)
                        .with(admin())
                        .with(csrf())
                        .param("title", "직접 수정 시도")
                        .param("eventDate", "not-a-date"))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"));
        assertThat(eventRepository.findById(eventId).orElseThrow().getTitle())
                .isEqualTo("이미 시작된 일정");
    }

    @Test
    void deletingFromListReturnsToListWithSuccessMessage() throws Exception {
        // given: 목록에서 삭제할 수 있는 미래 특별 일정
        long eventId = createAllEvent("목록에서 삭제할 일정");

        // when: ADMIN이 목록 출처 값을 포함해 특별 일정 삭제를 요청
        mockMvc.perform(post(LIST_PATH + "/" + eventId + "/hide")
                        .with(admin())
                        .with(csrf())
                        .param("returnToList", "true"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(LIST_PATH))
                .andExpect(flash().attribute(
                        "scheduleEventSuccess",
                        "특별 일정을 삭제했습니다."
                ));

        // then: 행을 HIDDEN으로 보존하고 특별 일정 목록에서는 더 이상 노출하지 않음
        assertThat(eventStatus(eventId)).isEqualTo("HIDDEN");
        mockMvc.perform(get(LIST_PATH).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("목록에서 삭제할 일정"))));
    }

    @Test
    void hideBeforeAndAfterStartKeepsRowsAndExcludesNormalViews() throws Exception {
        // given: 같은 선택 대상이 있는 미래 기타 일정과 이미 시작된 기타 일정
        Child child = saveChild("숨김 이력 대상", ChildStatus.ACTIVE);
        long futureEventId = createSelectedEvent("미래 숨김 일정", child.getId());
        long startedEventId = createEvent(
                "시작 후 숨김 일정",
                LocalDate.of(2026, 9, 12),
                LocalTime.of(17, 0),
                ScheduleEvent.TargetScope.SELECTED,
                child.getId()
        );
        setEventStartAt(startedEventId, "2026-09-10 00:00:00.000000");

        // when: ADMIN이 시작 전·후 두 일정을 모두 삭제 동작으로 숨김
        mockMvc.perform(post(LIST_PATH + "/" + futureEventId + "/hide")
                        .with(admin())
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/schedule?date=2026-09-11"));
        mockMvc.perform(post(LIST_PATH + "/" + startedEventId + "/hide")
                        .with(admin())
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/schedule?date=2026-09-10"));

        // then: 일정·대상 행은 HIDDEN 이력으로 남고 목록과 직접 상세에서는 모두 제외
        assertThat(eventStatus(futureEventId)).isEqualTo("HIDDEN");
        assertThat(eventStatus(startedEventId)).isEqualTo("HIDDEN");
        assertThat(targetIds(futureEventId)).containsExactly(child.getId());
        assertThat(targetIds(startedEventId)).containsExactly(child.getId());
        mockMvc.perform(get(LIST_PATH).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("미래 숨김 일정"))))
                .andExpect(content().string(not(containsString("시작 후 숨김 일정"))));
        mockMvc.perform(get(LIST_PATH + "/" + futureEventId).with(admin()))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"));
        mockMvc.perform(get(LIST_PATH + "/" + startedEventId).with(admin()))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"));
        mockMvc.perform(get(LIST_PATH + "/999999").with(admin()))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
        mockMvc.perform(post(LIST_PATH + "/999999/hide")
                        .with(admin())
                        .with(csrf()))
                .andExpect(status().isNotFound())
                .andExpect(view().name("error/404"));
    }

    @Test
    void multipleDatesShareTargetsAndDuplicateDatesAreSavedOnce() throws Exception {
        // given: 두 달에 걸친 날짜와 중복 날짜, 공통 대상 학생을 담은 등록 요청
        Child child = saveChild("다중 일정 대상", ChildStatus.ACTIVE);

        // when: 같은 날짜가 중복 포함된 다중 날짜 요청을 제출
        mockMvc.perform(post(LIST_PATH).with(admin()).with(csrf())
                        .param("title", "공통 보충 수업")
                        .param("eventDates", "2026-10-04, 2026-09-11, 2026-09-11")
                        .param("startTime", "18:30")
                        .param("targetScope", "SELECTED")
                        .param("selectedChildIds", child.getId().toString()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(LIST_PATH))
                .andExpect(flash().attribute("scheduleEventSuccess", "특별 일정 2개를 등록했습니다."));

        // then: 중복 날짜를 합친 일정 두 건에 같은 제목·시각·대상을 저장
        assertThat(eventRepository.findAll()).hasSize(2).allSatisfy(event -> {
            assertThat(event.getTitle()).isEqualTo("공통 보충 수업");
            assertThat(targetIds(event.getId())).containsExactly(child.getId());
        });
        assertThat(eventRepository.findAll()).extracting(ScheduleEvent::getStartAt)
                .containsExactlyInAnyOrder(Instant.parse("2026-09-11T09:30:00Z"),
                        Instant.parse("2026-10-04T09:30:00Z"));
    }

    @Test
    void malformedDateRetainsAllInputsAndDoesNotPartiallySave() throws Exception {
        // given: 유효한 날짜와 존재하지 않는 날짜, 선택 학생이 함께 입력된 폼
        Child child = saveChild("입력 보존 대상", ChildStatus.ACTIVE);

        // when: 잘못된 날짜가 포함된 다중 등록 요청을 제출
        var result = mockMvc.perform(post(LIST_PATH).with(admin()).with(csrf())
                        .param("title", "보존할 제목")
                        .param("eventDates", "2026-09-11, 2026-02-30")
                        .param("startTime", "18:30")
                        .param("targetScope", "SELECTED")
                        .param("selectedChildIds", child.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/events/new"))
                .andExpect(content().string(containsString("2026-09-11, 2026-02-30")))
                .andExpect(content().string(containsString("날짜를 YYYY-MM-DD 형식으로 쉼표로 구분해 입력")))
                .andReturn();

        // then: 일부 일정도 저장하지 않고 날짜 원문·제목·시각·학생을 유지
        ScheduleEventForm.Create form = (ScheduleEventForm.Create) result.getModelAndView()
                .getModel().get("scheduleEventForm");
        assertThat(eventRepository.count()).isZero();
        assertThat(form.getTitle()).isEqualTo("보존할 제목");
        assertThat(form.getStartTime()).isEqualTo(LocalTime.of(18, 30));
        assertThat(form.getSelectedChildIds()).containsExactly(child.getId());
    }

    @Test
    void everySelectedClosureRequiresItsOwnConfirmationBeforeBatchSave() throws Exception {
        // given: 서로 다른 사유의 휴관일 두 날짜
        closureService.createCustom(List.of(FUTURE_DATE), "시설 점검");
        closureService.createCustom(List.of(FUTURE_DATE.plusDays(1)), "임시 휴관");

        // when: 첫 날짜만 확인하면 두 휴관일을 다시 보여 주고 두 날짜를 모두 확인해 재제출
        mockMvc.perform(batchClosureRequest().with(admin()).with(csrf())
                        .param("closureConfirmedDates", FUTURE_DATE.toString()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("시설 점검")))
                .andExpect(content().string(containsString("임시 휴관")));
        assertThat(eventRepository.count()).isZero();
        mockMvc.perform(batchClosureRequest().with(admin()).with(csrf())
                        .param("closureConfirmedDates", FUTURE_DATE.toString(), FUTURE_DATE.plusDays(1).toString()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(LIST_PATH));

        // then: 미확인 날짜가 있을 때는 저장하지 않고 모든 확인 후에만 두 건 저장
        assertThat(eventRepository.count()).isEqualTo(2);
    }

    private MockHttpServletRequestBuilder batchClosureRequest() {
        return post(LIST_PATH)
                .param("title", "휴관일 보충")
                .param("eventDates", FUTURE_DATE + ", " + FUTURE_DATE.plusDays(1))
                .param("startTime", "18:30").param("targetScope", "ALL");
    }

    private MockHttpServletRequestBuilder validCreateRequest() {
        return post(LIST_PATH)
                .param("title", "등록할 일정")
                .param("eventDates", "2026-09-11")
                .param("startTime", "18:30")
                .param("targetScope", "ALL");
    }

    private MockHttpServletRequestBuilder validUpdateRequest(long eventId) {
        return post(LIST_PATH + "/" + eventId)
                .param("title", "수정할 일정")
                .param("eventDate", "2026-09-12")
                .param("startTime", "17:00")
                .param("targetScope", "ALL");
    }

    private long createAllEvent(String title) {
        return createEvent(
                title,
                FUTURE_DATE,
                LocalTime.of(17, 0),
                ScheduleEvent.TargetScope.ALL
        );
    }

    private long createSelectedEvent(String title, long childId) {
        return createEvent(
                title,
                FUTURE_DATE,
                LocalTime.of(17, 0),
                ScheduleEvent.TargetScope.SELECTED,
                childId
        );
    }

    private long createEvent(
            String title,
            LocalDate eventDate,
            LocalTime startTime,
            ScheduleEvent.TargetScope targetScope,
            Long... selectedChildIds
    ) {
        eventService.create(new CreateCommand(
                title, List.of(eventDate), startTime,
                targetScope, List.of(selectedChildIds), List.of()));
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM schedule_event", Long.class);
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

    private void setChildStatus(long childId, ChildStatus status) {
        jdbcTemplate.update(
                "UPDATE child SET status = ? WHERE id = ?",
                status.name(),
                childId
        );
    }

    private void setEventStartAt(long eventId, String utcDateTime) {
        jdbcTemplate.update(
                "UPDATE schedule_event SET start_at = CAST(? AS DATETIME(6)) WHERE id = ?",
                utcDateTime,
                eventId
        );
    }

    private long targetCount(long eventId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM schedule_event_target WHERE event_id = ?",
                Long.class,
                eventId
        );
        return count == null ? 0 : count;
    }

    private List<Long> targetIds(long eventId) {
        return jdbcTemplate.queryForList(
                "SELECT child_id FROM schedule_event_target WHERE event_id = ? ORDER BY child_id",
                Long.class,
                eventId
        );
    }

    private String eventStatus(long eventId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM schedule_event WHERE id = ?",
                String.class,
                eventId
        );
    }

    private RequestPostProcessor admin() {
        return user("admin").roles("ADMIN");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedScheduleEventWebClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
