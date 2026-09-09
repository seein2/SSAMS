package com.ssams.schedule.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.application.ChildScheduleOption;
import com.ssams.child.application.ChildScheduleSelectionService;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.application.ScheduleEventService.CreateCommand;
import com.ssams.schedule.application.ScheduleEventService.EventDetail;
import com.ssams.schedule.application.ScheduleEventService.EventSummary;
import com.ssams.schedule.domain.FacilityClosure;
import com.ssams.schedule.domain.ScheduleEvent;
import com.ssams.schedule.domain.ScheduleEvent.TargetScope;
import com.ssams.schedule.repository.ScheduleEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static com.ssams.schedule.application.ScheduleValidationException.Reason.EVENT_ALREADY_STARTED;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.EVENT_NOT_IN_FUTURE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.CLOSURE_CONFIRMATION_REQUIRED;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_EVENT;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_EVENT_TARGETS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;

@Import({
        TestcontainersConfiguration.class,
        ScheduleEventServiceIntegrationTest.FixedClockConfiguration.class
})
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class ScheduleEventServiceIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-09-10T00:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 9, 10);

    @Autowired
    ScheduleEventService eventService;

    @MockitoSpyBean
    ScheduleEventRepository eventRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    AccountInvitationRepository invitationRepository;

    @Autowired
    ChildScheduleSelectionService childSelectionService;

    @Autowired
    FacilityClosureService closureService;

    @Autowired
    AdminScheduleCalendarService calendarService;

    @Autowired
    RecurringLessonService lessonService;

    @Autowired
    RecurringLessonOccurrenceService occurrenceService;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanDatabase() {
        jdbcTemplate.update("DELETE FROM schedule_event_target");
        jdbcTemplate.update("DELETE FROM schedule_event");
        jdbcTemplate.update("DELETE FROM facility_closure");
        jdbcTemplate.update("DELETE FROM recurring_lesson_occurrence");
        jdbcTemplate.update("DELETE FROM recurring_lesson_participation");
        jdbcTemplate.update("DELETE FROM recurring_lesson_weekday");
        jdbcTemplate.update("DELETE FROM recurring_lesson");
        invitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @Test
    void createsIndependentEventsForDistinctScatteredDatesWithSharedTargets() {
        // given: 달이 다른 세 날짜 중 하나가 중복되고 공통 대상 학생이 두 명인 요청
        Child first = saveChild("첫 일괄 대상", ChildStatus.ACTIVE);
        Child second = saveChild("둘째 일괄 대상", ChildStatus.ACTIVE);
        List<LocalDate> dates = List.of(TODAY.plusDays(30), TODAY.plusDays(1),
                TODAY.plusDays(3), TODAY.plusDays(1));
        CreateCommand command = new CreateCommand("  외부 대회  ",
                dates, LocalTime.of(18, 30), TargetScope.SELECTED,
                List.of(second.getId(), first.getId()), List.of());

        // when: 한 번의 제출로 여러 날짜의 특별 일정을 등록
        int created = eventService.create(command);

        // then: 중복 날짜를 제외한 세 독립 일정이 같은 제목·시각·대상으로 저장
        assertThat(created).isEqualTo(3);
        assertThat(eventService.findAll()).extracting(EventSummary::eventDate)
                .containsExactly(TODAY.plusDays(30), TODAY.plusDays(3), TODAY.plusDays(1));
        assertThat(eventRepository.findAll()).hasSize(3).allSatisfy(event -> {
            assertThat(event.getTitle()).isEqualTo("외부 대회");
            assertThat(event.getStartAt().atZone(ZoneId.of("Asia/Seoul")).toLocalTime())
                    .isEqualTo(LocalTime.of(18, 30));
            assertThat(targetIds(event.getId())).containsExactly(first.getId(), second.getId());
        });
    }

    @Test
    void onePastDateLeavesNoEvents() {
        // given: 미래 날짜와 이미 지난 날짜를 함께 선택한 일괄 등록 요청
        CreateCommand command = createCommand(List.of(TODAY.plusDays(1), TODAY.minusDays(1)), List.of());

        // when: 일부 날짜만 유효한 일괄 등록을 실행
        // then: 전체 요청을 거부하고 미래 일정도 저장하지 않음
        assertThatThrownBy(() -> eventService.create(command))
                .isInstanceOfSatisfying(ScheduleValidationException.class,
                        error -> assertThat(error.getReason()).isEqualTo(EVENT_NOT_IN_FUTURE));
        assertThat(eventRepository.count()).isZero();
    }

    @Test
    void everyClosureDateRequiresConfirmationBeforeCreatingEvents() {
        // given: 휴관일 두 개 중 첫 날짜만 확인한 일괄 등록
        LocalDate first = TODAY.plusDays(1);
        LocalDate second = TODAY.plusDays(3);
        closureService.createCustom(List.of(first), "첫 시설 점검");
        closureService.createCustom(List.of(second), "둘째 시설 점검");
        List<LocalDate> dates = List.of(second, first);

        // when: 한 휴관일의 확인을 누락한 뒤 두 날짜를 모두 확인해 재시도
        assertClosureConfirmationRequired(() -> eventService.create(
                createCommand(dates, List.of(first))), second);
        assertThat(eventRepository.count()).isZero();
        int created = eventService.create(createCommand(dates, dates));

        // then: 실패 요청은 부분 저장하지 않고 확인을 마친 재시도만 두 일정을 저장
        assertThat(created).isEqualTo(2);
        assertThat(eventRepository.count()).isEqualTo(2);
    }

    @Test
    void changedSelectedDateCannotReuseClosureConfirmation() {
        // given: 이전에 확인한 휴관일 대신 다른 휴관일로 날짜 선택을 변경한 요청
        LocalDate oldDate = TODAY.plusDays(1);
        LocalDate newDate = TODAY.plusDays(3);
        closureService.createCustom(List.of(oldDate), "이전 휴관");
        closureService.createCustom(List.of(newDate), "변경 후 휴관");
        CreateCommand command = createCommand(List.of(newDate), List.of(oldDate));

        // when: 변경 전 날짜의 휴관 확인으로 새 날짜를 등록
        // then: 새 날짜의 확인을 요구하고 일정을 저장하지 않음
        assertClosureConfirmationRequired(
                () -> eventService.create(command), newDate);
        assertThat(eventRepository.count()).isZero();
    }

    @Test
    void persistenceFailureRollsBackAllEventsAndTargets() {
        // given: 두 일정을 INSERT한 뒤 최종 저장 확정 과정에서 발생하는 오류
        Child child = saveChild("롤백 대상", ChildStatus.ACTIVE);
        CreateCommand command = new CreateCommand("외부 대회",
                List.of(TODAY.plusDays(1), TODAY.plusDays(3)), LocalTime.of(18, 30),
                TargetScope.SELECTED, List.of(child.getId()), List.of());
        var originalAnswer = mockingDetails(eventRepository).getMockCreationSettings().getDefaultAnswer();
        doAnswer(invocation -> {
            originalAnswer.answer(invocation);
            eventRepository.flush();
            throw new IllegalStateException("simulated persistence failure");
        }).when(eventRepository).saveAll(any());

        // when: 저장 중 오류가 발생하는 일괄 등록을 실행
        // then: 이미 INSERT한 일정과 대상 연결을 모두 롤백
        assertThatThrownBy(() -> eventService.create(command))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("simulated persistence failure");
        assertThat(eventRepository.count()).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM schedule_event_target", Long.class)).isZero();
    }

    @Test
    void allEventStoresKoreanLocalInputAsUtcWithoutTargetRows() {
        // given: KST 2026년 9월 11일 18시 30분에 모든 학생을 대상으로 하는 대회
        CreateCommand command = createCommand(
                "대회",
                LocalDate.of(2026, 9, 11),
                LocalTime.of(18, 30),
                TargetScope.ALL
        );

        // when: 관리자가 일정을 등록하고 상세를 다시 조회
        long eventId = createEvent(command);
        EventDetail detail = eventService.findDetail(eventId);

        // then: start_at은 UTC로 저장되고 화면 경계는 같은 KST 값이며 학생별 행은 없음
        ScheduleEvent stored = eventRepository.findById(eventId).orElseThrow();
        assertThat(stored.getStartAt()).isEqualTo(Instant.parse("2026-09-11T09:30:00Z"));
        assertThat(detail.eventDate()).isEqualTo(LocalDate.of(2026, 9, 11));
        assertThat(detail.startTime()).isEqualTo(LocalTime.of(18, 30));
        assertThat(detail.targetScope()).isEqualTo(TargetScope.ALL);
        assertThat(targetCount(eventId)).isZero();
    }

    @Test
    void eventTitleIsRequiredNormalizedAndLimitedToOneHundredCharacters() {
        // given: 앞뒤 공백이 있는 유효한 제목과 누락·공백·101자 제목 입력
        long eventId = createEvent(createCommand(
                "  단체 사진 촬영  ",
                LocalDate.of(2026, 9, 11),
                LocalTime.of(10, 0),
                TargetScope.ALL
        ));

        // when: 제목을 누락하거나 공백 또는 최대 길이를 넘겨 각각 등록
        // then: 유효한 제목은 정규화하고 세 잘못된 제목은 모두 거부
        assertThat(eventRepository.findById(eventId).orElseThrow().getTitle())
                .isEqualTo("단체 사진 촬영");
        assertInvalidEvent(createCommand(
                null,
                LocalDate.of(2026, 9, 12),
                LocalTime.of(10, 0),
                TargetScope.ALL
        ));
        assertInvalidEvent(createCommand(
                "   ",
                LocalDate.of(2026, 9, 12),
                LocalTime.of(10, 30),
                TargetScope.ALL
        ));
        assertInvalidEvent(createCommand(
                "가".repeat(101),
                LocalDate.of(2026, 9, 12),
                LocalTime.of(11, 0),
                TargetScope.ALL
        ));
        assertThat(eventRepository.count()).isEqualTo(1);
    }

    @Test
    void selectedEventStoresOnlyDistinctActiveChildren() {
        // given: 두 ACTIVE 학생, 한 INACTIVE 학생과 존재하지 않는 학생 ID
        Child first = saveChild("첫 대상", ChildStatus.ACTIVE);
        Child second = saveChild("둘째 대상", ChildStatus.ACTIVE);
        Child inactive = saveChild("비활성 대상", ChildStatus.INACTIVE);

        // when: 두 ACTIVE 학생은 정상 등록하고 빈·중복·비활성·미존재 대상도 각각 시도
        long eventId = createEvent(createCommand(
                "보충수업",
                LocalDate.of(2026, 9, 11),
                LocalTime.of(17, 0),
                TargetScope.SELECTED,
                first.getId(),
                second.getId()
        ));
        assertInvalidTargets(createCommand(
                "보충수업",
                LocalDate.of(2026, 9, 12),
                LocalTime.of(17, 0),
                TargetScope.SELECTED
        ));
        assertInvalidTargets(createCommand(
                "보충수업",
                LocalDate.of(2026, 9, 12),
                LocalTime.of(18, 0),
                TargetScope.SELECTED,
                first.getId(),
                first.getId()
        ));
        assertInvalidTargets(createCommand(
                "보충수업",
                LocalDate.of(2026, 9, 12),
                LocalTime.of(19, 0),
                TargetScope.SELECTED,
                inactive.getId()
        ));
        assertInvalidTargets(createCommand(
                "보충수업",
                LocalDate.of(2026, 9, 12),
                LocalTime.of(20, 0),
                TargetScope.SELECTED,
                999_999L
        ));
        assertInvalidTargets(createCommand(
                "보충수업",
                LocalDate.of(2026, 9, 12),
                LocalTime.of(21, 0),
                TargetScope.ALL,
                first.getId()
        ));

        // then: 정상 일정의 두 관계만 남고 거부된 요청은 이벤트나 대상을 일부 저장하지 않음
        assertThat(targetIds(eventId)).containsExactly(first.getId(), second.getId());
        assertThat(eventRepository.count()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM schedule_event_target",
                Long.class
        )).isEqualTo(2L);
    }

    @Test
    void updateReplacesActiveTargetsButPreservesExistingInactiveHistory() {
        // given: 두 선택 대상 중 한 명이 이후 INACTIVE가 되고 새 ACTIVE 학생이 있는 미래 일정
        Child removedActive = saveChild("제외할 활성 대상", ChildStatus.ACTIVE);
        Child retainedInactive = saveChild("보존할 비활성 대상", ChildStatus.ACTIVE);
        Child addedActive = saveChild("새 활성 대상", ChildStatus.ACTIVE);
        long eventId = createEvent(createCommand(
                "보충수업",
                LocalDate.of(2026, 9, 11),
                LocalTime.of(17, 0),
                TargetScope.SELECTED,
                removedActive.getId(),
                retainedInactive.getId()
        ));
        setChildStatus(retainedInactive.getId(), ChildStatus.INACTIVE);

        // when: 화면에서 선택 가능한 새 ACTIVE 학생만 남기고 제목·시각도 함께 변경
        eventService.update(eventId, command(
                "  임시 훈련  ",
                LocalDate.of(2026, 9, 12),
                LocalTime.of(18, 30),
                TargetScope.SELECTED,
                addedActive.getId()
        ));

        // then: 제외한 ACTIVE 관계만 사라지고 INACTIVE 이력과 새 대상은 한 트랜잭션으로 보존
        ScheduleEvent stored = eventRepository.findById(eventId).orElseThrow();
        assertThat(stored.getTitle()).isEqualTo("임시 훈련");
        assertThat(stored.getStartAt()).isEqualTo(Instant.parse("2026-09-12T09:30:00Z"));
        assertThat(targetIds(eventId))
                .containsExactly(retainedInactive.getId(), addedActive.getId());
        assertThat(eventService.findDetail(eventId).selectedTargets())
                .extracting(ScheduleEventService.SelectedTarget::childId)
                .containsExactlyInAnyOrder(addedActive.getId(), retainedInactive.getId());
    }

    @Test
    void selectedToAllTransitionRemovesTargetRowsAtomically() {
        // given: ACTIVE 학생 한 명을 명시적으로 선택한 미래 보충수업
        Child child = saveChild("범위 전환 대상", ChildStatus.ACTIVE);
        long eventId = createEvent(createCommand(
                "보충수업",
                LocalDate.of(2026, 9, 11),
                LocalTime.of(17, 0),
                TargetScope.SELECTED,
                child.getId()
        ));

        // when: 같은 일정을 ALL 범위의 대회로 변경
        eventService.update(eventId, command(
                "대회",
                LocalDate.of(2026, 9, 11),
                LocalTime.of(18, 0),
                TargetScope.ALL
        ));

        // then: 일정 변경과 함께 기존 선택 관계가 모두 제거되어 범위와 관계가 일치
        ScheduleEvent stored = eventRepository.findById(eventId).orElseThrow();
        assertThat(stored.getTargetScope()).isEqualTo(TargetScope.ALL);
        assertThat(stored.getTitle()).isEqualTo("대회");
        assertThat(targetCount(eventId)).isZero();
    }

    @Test
    void allToSelectedTransitionStoresTargetsAtomically() {
        // given: 대상 관계가 없는 미래 ALL 대회와 새로 선택할 ACTIVE 학생
        Child child = saveChild("범위 전환 학생", ChildStatus.ACTIVE);
        long eventId = createEvent(createCommand(
                "대회",
                LocalDate.of(2026, 9, 11),
                LocalTime.of(17, 0),
                TargetScope.ALL
        ));

        // when: 같은 일정을 SELECTED 보충수업으로 바꾸며 학생을 함께 선택
        eventService.update(eventId, command(
                "보충수업",
                LocalDate.of(2026, 9, 12),
                LocalTime.of(18, 0),
                TargetScope.SELECTED,
                child.getId()
        ));

        // then: 기존 일정 행의 범위가 바뀌고 선택 대상 관계가 같은 트랜잭션으로 저장
        ScheduleEvent stored = eventRepository.findById(eventId).orElseThrow();
        assertThat(stored.getTargetScope()).isEqualTo(TargetScope.SELECTED);
        assertThat(stored.getTitle()).isEqualTo("보충수업");
        assertThat(stored.getStartAt()).isEqualTo(Instant.parse("2026-09-12T09:00:00Z"));
        assertThat(targetIds(eventId)).containsExactly(child.getId());
        assertThat(eventRepository.count()).isEqualTo(1);
    }

    @Test
    void futureEventCannotMoveToCurrentOrPastStartTime() {
        // given: 현재보다 하루 뒤에 시작하는 수정 가능한 ALL 대회
        long eventId = createEvent(createCommand(
                "대회",
                LocalDate.of(2026, 9, 11),
                LocalTime.of(17, 0),
                TargetScope.ALL
        ));
        Instant originalStartAt = eventRepository.findById(eventId).orElseThrow().getStartAt();

        // when: 시작 시각을 현재 정각과 현재보다 1분 전으로 각각 변경
        // then: 두 요청을 모두 거부하고 원래 제목·시각·대상 범위를 유지
        assertThatThrownBy(() -> eventService.update(eventId, command(
                "보충수업",
                TODAY,
                LocalTime.of(9, 0),
                TargetScope.ALL
        ))).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(EVENT_NOT_IN_FUTURE)
        );
        assertThatThrownBy(() -> eventService.update(eventId, command(
                "과거 변경 시도",
                TODAY,
                LocalTime.of(8, 59),
                TargetScope.ALL
        ))).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(EVENT_NOT_IN_FUTURE)
        );
        ScheduleEvent stored = eventRepository.findById(eventId).orElseThrow();
        assertThat(stored.getTitle()).isEqualTo("대회");
        assertThat(stored.getStartAt()).isEqualTo(originalStartAt);
        assertThat(stored.getTargetScope()).isEqualTo(TargetScope.ALL);
        assertThat(targetCount(eventId)).isZero();
    }

    @Test
    void updateRejectsInvalidNewTargetsWithoutChangingEventOrRelations() {
        // given: 기존 ACTIVE 대상 한 명과 신규 ACTIVE·INACTIVE 학생이 있는 미래 선택 일정
        Child existing = saveChild("기존 수정 대상", ChildStatus.ACTIVE);
        Child newActive = saveChild("신규 활성 대상", ChildStatus.ACTIVE);
        Child inactive = saveChild("신규 비활성 대상", ChildStatus.INACTIVE);
        long eventId = createEvent(createCommand(
                "보충수업",
                LocalDate.of(2026, 9, 11),
                LocalTime.of(17, 0),
                TargetScope.SELECTED,
                existing.getId()
        ));
        Instant originalStartAt = eventRepository.findById(eventId).orElseThrow().getStartAt();

        // when: 신규 INACTIVE·미존재·중복 학생을 각각 추가하는 수정 요청
        assertInvalidUpdateTargets(eventId, command(
                "비활성 추가 시도",
                LocalDate.of(2026, 9, 12),
                LocalTime.of(17, 0),
                TargetScope.SELECTED,
                existing.getId(),
                inactive.getId()
        ));
        assertInvalidUpdateTargets(eventId, command(
                "미존재 추가 시도",
                LocalDate.of(2026, 9, 12),
                LocalTime.of(18, 0),
                TargetScope.SELECTED,
                existing.getId(),
                999_999L
        ));
        assertInvalidUpdateTargets(eventId, command(
                "중복 추가 시도",
                LocalDate.of(2026, 9, 12),
                LocalTime.of(19, 0),
                TargetScope.SELECTED,
                existing.getId(),
                newActive.getId(),
                newActive.getId()
        ));

        // then: 세 요청을 모두 거부하고 원본 일정과 기존 대상 한 행만 원자적으로 유지
        ScheduleEvent stored = eventRepository.findById(eventId).orElseThrow();
        assertThat(stored.getTitle()).isEqualTo("보충수업");
        assertThat(stored.getStartAt()).isEqualTo(originalStartAt);
        assertThat(stored.getTargetScope()).isEqualTo(TargetScope.SELECTED);
        assertThat(targetIds(eventId)).containsExactly(existing.getId());
        assertThat(eventRepository.count()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM schedule_event_target",
                Long.class
        )).isEqualTo(1L);
    }

    @Test
    void targetOnlyUpdateRefreshesEventUpdatedAt() {
        // given: 수정 시각을 과거로 되돌린 미래 SELECTED 일정과 교체할 ACTIVE 대상
        Child original = saveChild("기존 단독 대상", ChildStatus.ACTIVE);
        Child replacement = saveChild("교체 단독 대상", ChildStatus.ACTIVE);
        LocalDate eventDate = LocalDate.of(2026, 9, 11);
        LocalTime startTime = LocalTime.of(17, 0);
        long eventId = createEvent(createCommand(
                "보충수업",
                eventDate,
                startTime,
                TargetScope.SELECTED,
                original.getId()
        ));
        jdbcTemplate.update("""
                UPDATE schedule_event
                SET updated_at = '2026-09-01 00:00:00.000000'
                WHERE id = ?
                """, eventId);

        // when: 제목·범위·시각은 그대로 두고 선택 대상 ID만 교체
        eventService.update(eventId, command(
                "보충수업",
                eventDate,
                startTime,
                TargetScope.SELECTED,
                replacement.getId()
        ));

        // then: 대상 관계와 함께 owner 일정의 수정 시각도 주입 Clock의 현재 Instant로 갱신
        assertThat(targetIds(eventId)).containsExactly(replacement.getId());
        assertThat(eventRepository.findById(eventId).orElseThrow().getUpdatedAt())
                .isEqualTo(NOW);
    }

    @Test
    void currentTimeBoundaryRejectsCreateAndStartedEventUpdate() {
        // given: 현재가 KST 9시이고 10시에 등록했지만 DB상 시작 시각이 현재와 같아진 일정
        long eventId = createEvent(createCommand(
                "대회",
                TODAY,
                LocalTime.of(10, 0),
                TargetScope.ALL
        ));
        setEventStartAt(eventId, "2026-09-10 00:00:00.000000");

        // when: 현재 시각과 같은 새 일정을 등록하고 시작된 기존 일정을 미래 시각으로 변경
        // then: now < start_at 계약의 두 경계를 모두 거부하고 기존 일정은 바꾸지 않음
        assertThatThrownBy(() -> eventService.create(createCommand(
                "보충수업",
                TODAY,
                LocalTime.of(9, 0),
                TargetScope.ALL
        ))).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(EVENT_NOT_IN_FUTURE)
        );
        assertThatThrownBy(() -> eventService.update(eventId, command(
                "변경 시도",
                TODAY,
                LocalTime.of(11, 0),
                TargetScope.ALL
        ))).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(EVENT_ALREADY_STARTED)
        );
        assertThat(eventRepository.findById(eventId).orElseThrow().getTitle())
                .isEqualTo("대회");
    }

    @Test
    void hideAfterStartKeepsEventAndSelectedTargetsButExcludesNormalQueries() {
        // given: 선택 대상 한 명이 있는 일정의 UTC 시작 시각이 현재와 정확히 같은 상태
        Child child = saveChild("숨김 대상", ChildStatus.ACTIVE);
        long eventId = createEvent(createCommand(
                "보충수업",
                TODAY,
                LocalTime.of(10, 0),
                TargetScope.SELECTED,
                child.getId()
        ));
        setEventStartAt(eventId, "2026-09-10 00:00:00.000000");

        // when: 시작된 일정을 삭제 동작으로 숨김 처리
        eventService.hide(eventId);

        // then: 행과 선택 관계는 남지만 ADMIN 기본 목록·상세·학생 일정 조회에서는 제외
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM schedule_event WHERE id = ?",
                String.class,
                eventId
        )).isEqualTo("HIDDEN");
        assertThat(targetIds(eventId)).containsExactly(child.getId());
        assertThat(eventService.findAll()).isEmpty();
        assertThatThrownBy(() -> eventService.findDetail(eventId))
                .isInstanceOf(ScheduleNotFoundException.class);
        assertThat(eventService.findForChild(child.getId(), TODAY, TODAY)).isEmpty();
    }

    @Test
    void adminRangeQueryUsesKoreanDateBoundariesAndExcludesHiddenEvents() {
        // given: KST 조회일의 시작·마지막 분 일정과 다음 날 일정 및 숨긴 일정
        long firstId = createEvent(createCommand(
                "조회일 첫 일정",
                TODAY,
                LocalTime.of(9, 1),
                TargetScope.ALL
        ));
        long lastId = createEvent(createCommand(
                "조회일 마지막 일정",
                TODAY,
                LocalTime.of(23, 59),
                TargetScope.ALL
        ));
        createEvent(createCommand(
                "다음 날 일정",
                TODAY.plusDays(1),
                LocalTime.of(9, 0),
                TargetScope.ALL
        ));
        long hiddenId = createEvent(createCommand(
                "숨긴 일정",
                TODAY,
                LocalTime.of(12, 0),
                TargetScope.ALL
        ));
        eventService.hide(hiddenId);

        // when: ADMIN 통합 달력용으로 KST 하루 범위를 조회
        List<EventSummary> events = eventService.findInRange(TODAY, TODAY);

        // then: 해당 KST 날짜의 ACTIVE 일정만 시간순으로 반환
        assertThat(events).extracting(EventSummary::id)
                .containsExactly(firstId, lastId);
    }

    @Test
    void closureEventRequiresConfirmationForTheSameDateAndRemainsVisible() {
        // given: 미래 자체 휴관일과 해당 날짜에 등록하려는 전체 학생 일정
        LocalDate closureDate = TODAY.plusDays(1);
        closureService.createCustom(List.of(closureDate), "시설 점검");
        CreateCommand unconfirmed = createCommand(
                "외부 대회",
                closureDate,
                LocalTime.of(14, 0),
                TargetScope.ALL
        );
        CreateCommand staleConfirmation = new CreateCommand(
                "외부 대회",
                List.of(closureDate),
                LocalTime.of(14, 0),
                TargetScope.ALL,
                List.of(),
                List.of(closureDate.minusDays(1))
        );

        // when: 확인 없이 등록하고 다른 날짜의 확인을 재사용한 뒤 정확한 날짜로 확인
        assertClosureConfirmationRequired(() -> eventService.create(unconfirmed), closureDate);
        assertClosureConfirmationRequired(
                () -> eventService.create(staleConfirmation),
                closureDate
        );
        long eventId = createEvent(new CreateCommand(
                "외부 대회",
                List.of(closureDate),
                LocalTime.of(14, 0),
                TargetScope.ALL,
                List.of(),
                List.of(closureDate)
        ));

        // then: 미확인 요청은 저장되지 않고 명시적으로 확인한 일정만 휴관일에도 조회됨
        assertThat(eventRepository.count()).isEqualTo(1);
        assertThat(eventService.findInRange(closureDate, closureDate))
                .extracting(EventSummary::id)
                .containsExactly(eventId);
    }

    @Test
    void closureAddedBeforeUpdateIsRecheckedWithoutChangingTheEvent() {
        // given: 일반 날짜의 미래 일정과 수정 대상으로 새로 등록된 자체 휴관일
        LocalDate originalDate = TODAY.plusDays(2);
        LocalDate closureDate = TODAY.plusDays(3);
        long eventId = createEvent(createCommand(
                "기존 일정",
                originalDate,
                LocalTime.of(15, 0),
                TargetScope.ALL
        ));
        closureService.createCustom(List.of(closureDate), "긴급 보수");

        // when: 휴관일 확인 없이 일정 날짜를 옮긴 뒤 같은 날짜를 명시적으로 확인해 재시도
        assertClosureConfirmationRequired(() -> eventService.update(eventId, command(
                "변경 일정",
                closureDate,
                LocalTime.of(16, 0),
                TargetScope.ALL
        )), closureDate);
        ScheduleEvent rejected = eventRepository.findById(eventId).orElseThrow();
        assertThat(rejected.getTitle()).isEqualTo("기존 일정");
        assertThat(rejected.getStartAt())
                .isEqualTo(originalDate.atTime(15, 0).atZone(ZoneId.of("Asia/Seoul"))
                        .toInstant());

        eventService.update(eventId, new ScheduleEventCommand(
                "변경 일정",
                closureDate,
                LocalTime.of(16, 0),
                TargetScope.ALL,
                List.of(),
                true,
                closureDate
        ));

        // then: 거부 시 원본을 유지하고 확인 후에만 휴관일 시각으로 원자적으로 변경
        ScheduleEvent updated = eventRepository.findById(eventId).orElseThrow();
        assertThat(updated.getTitle()).isEqualTo("변경 일정");
        assertThat(updated.getStartAt())
                .isEqualTo(closureDate.atTime(16, 0).atZone(ZoneId.of("Asia/Seoul"))
                        .toInstant());
    }

    @Test
    void adminCalendarKeepsOccurrenceExceptionSeparateFromClosureExclusion() {
        // given: 시간 변경한 금요일 수업과 같은 날의 자체 휴관일·명시 확인한 일정
        LocalDate closureDate = TODAY.plusDays(1);
        long lessonId = lessonService.create(new RecurringLessonCommand(
                Set.of(DayOfWeek.FRIDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        ));
        occurrenceService.changeTime(
                lessonId,
                closureDate,
                LocalTime.of(18, 0)
        );
        closureService.createCustom(List.of(closureDate), "시설 점검");
        long closureId = closureService.findActiveOn(closureDate).stream()
                .filter(closure -> closure.source() == FacilityClosure.Source.CUSTOM)
                .findFirst()
                .orElseThrow()
                .id();
        long eventId = createEvent(new CreateCommand(
                "외부 대회",
                List.of(closureDate),
                LocalTime.of(14, 0),
                TargetScope.ALL,
                List.of(),
                List.of(closureDate)
        ));

        // when: 통합 달력의 해당 월을 조회한 뒤 자체 휴관만 비활성화해 다시 조회
        AdminScheduleCalendarService.CalendarMonth closedMonth =
                calendarService.findMonth(closureDate);
        closureService.deactivateCustom(closureId);
        AdminScheduleCalendarService.CalendarMonth reopenedMonth =
                calendarService.findMonth(closureDate);
        List<AdminScheduleCalendarService.CalendarEntry> closedEntries =
                calendarEntriesOn(closedMonth, closureDate);
        List<AdminScheduleCalendarService.CalendarEntry> reopenedEntries =
                calendarEntriesOn(reopenedMonth, closureDate);

        // then: 휴관 중에도 시간변경 이력을 보존하고 해제 시 변경 시각으로 다시 노출
        assertThat(closedMonth.displayMonth().toString()).isEqualTo("2026-09");
        assertThat(closedMonth.focusDate()).isEqualTo(closureDate);
        assertThat(closedEntries)
                .filteredOn(entry -> entry.kind()
                        == AdminScheduleCalendarService.EntryKind.EVENT)
                .extracting(AdminScheduleCalendarService.CalendarEntry::resourceId)
                .contains(eventId);
        assertThat(closedEntries)
                .filteredOn(entry -> entry.kind()
                        == AdminScheduleCalendarService.EntryKind.CLOSURE)
                .extracting(AdminScheduleCalendarService.CalendarEntry::resourceId)
                .contains(closureId);
        AdminScheduleCalendarService.CalendarEntry closedLesson = closedEntries
                .stream()
                .filter(entry -> entry.kind() == AdminScheduleCalendarService.EntryKind.LESSON)
                .filter(entry -> entry.resourceId() == lessonId)
                .findFirst()
                .orElseThrow();
        assertThat(closedLesson.state())
                .isEqualTo(AdminScheduleCalendarService.EntryState.TIME_CHANGED);
        assertThat(closedLesson.effectiveTime()).isEqualTo(LocalTime.of(18, 0));
        assertThat(closedLesson.closureExcluded()).isTrue();

        AdminScheduleCalendarService.CalendarEntry reopenedLesson = reopenedEntries
                .stream()
                .filter(entry -> entry.kind() == AdminScheduleCalendarService.EntryKind.LESSON)
                .filter(entry -> entry.resourceId() == lessonId)
                .findFirst()
                .orElseThrow();
        assertThat(reopenedLesson.state())
                .isEqualTo(AdminScheduleCalendarService.EntryState.TIME_CHANGED);
        assertThat(reopenedLesson.effectiveTime()).isEqualTo(LocalTime.of(18, 0));
        assertThat(reopenedLesson.closureExcluded()).isFalse();
    }

    @Test
    void childVisibilityUsesAllCreationBoundaryAndSelectedTargets() {
        // given: ALL 일정 시작 전·정각·직후 등록 학생과 별도 SELECTED 대상 학생
        Child before = saveChild("시작 전 학생", ChildStatus.ACTIVE);
        Child exact = saveChild("시작 정각 학생", ChildStatus.ACTIVE);
        Child selectedAfter = saveChild("시작 후 선택 학생", ChildStatus.ACTIVE);
        Child unselectedAfter = saveChild("시작 후 미선택 학생", ChildStatus.ACTIVE);
        long allEventId = createEvent(createCommand(
                "대회",
                TODAY,
                LocalTime.of(10, 0),
                TargetScope.ALL
        ));
        long selectedEventId = createEvent(createCommand(
                "선택 행사",
                TODAY,
                LocalTime.of(10, 30),
                TargetScope.SELECTED,
                selectedAfter.getId()
        ));
        setChildCreatedAt(before.getId(), "2026-09-10 00:59:59.999999");
        setChildCreatedAt(exact.getId(), "2026-09-10 01:00:00.000000");
        setChildCreatedAt(selectedAfter.getId(), "2026-09-10 01:00:00.000001");
        setChildCreatedAt(unselectedAfter.getId(), "2026-09-10 01:00:00.000001");

        // when: 같은 KST 날짜 범위에서 각 학생에게 보일 일정을 조회
        assertThat(eventRepository.findAllInRange(
                TODAY.atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant(),
                TODAY.plusDays(1).atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant(),
                ScheduleEvent.Status.ACTIVE
        )).extracting(ScheduleEvent::getId)
                .containsExactly(allEventId, selectedEventId);
        List<Long> beforeIds = eventIdsFor(before);
        List<Long> exactIds = eventIdsFor(exact);
        List<Long> selectedAfterIds = eventIdsFor(selectedAfter);
        List<Long> unselectedAfterIds = eventIdsFor(unselectedAfter);
        ChildScheduleOption beforeOption = childSelectionService.findChildById(before.getId());
        ChildScheduleOption exactOption = childSelectionService.findChildById(exact.getId());
        ChildScheduleOption selectedAfterOption = childSelectionService.findChildById(
                selectedAfter.getId()
        );

        // then: UTC created_at 경계를 정확히 해석하고 선택한 ACTIVE 학생만 별도로 포함
        assertThat(beforeOption.createdAt())
                .isEqualTo(Instant.parse("2026-09-10T00:59:59.999999Z"));
        assertThat(exactOption.createdAt())
                .isEqualTo(Instant.parse("2026-09-10T01:00:00Z"));
        assertThat(selectedAfterOption.createdAt())
                .isEqualTo(Instant.parse("2026-09-10T01:00:00.000001Z"));
        assertThat(beforeIds).containsExactly(allEventId);
        assertThat(exactIds).containsExactly(allEventId);
        assertThat(selectedAfterIds).containsExactly(selectedEventId);
        assertThat(unselectedAfterIds).isEmpty();
    }

    @Test
    void allEventExcludesInactiveChildWhileFutureButKeepsPastHistory() {
        // given: 일정 시작 전에 등록했지만 현재 INACTIVE인 학생과 미래 ALL 일정
        Child child = saveChild("미래 제외 후 이력 보존 학생", ChildStatus.ACTIVE);
        long eventId = createEvent(createCommand(
                "전체 공지",
                TODAY,
                LocalTime.of(10, 0),
                TargetScope.ALL
        ));
        setChildCreatedAt(child.getId(), "2026-09-09 23:00:00.000000");
        setChildStatus(child.getId(), ChildStatus.INACTIVE);

        // when: 같은 일정을 미래인 상태에서 조회한 뒤 시작 시각을 과거로 옮겨 다시 조회
        List<Long> futureIds = eventIdsFor(child);
        setEventStartAt(eventId, "2026-09-09 23:30:00.000000");
        List<Long> pastIds = eventIdsFor(child);

        // then: 미래 조회에서는 제외하지만 시작 후에는 등록 당시 대상 이력을 유지
        assertThat(futureIds).isEmpty();
        assertThat(pastIds).containsExactly(eventId);
    }

    @Test
    void selectedEventKeepsExplicitTargetRegardlessOfCurrentChildStatus() {
        // given: 선택 일정의 대상으로 저장된 뒤 INACTIVE가 된 학생과 미래 일정
        Child child = saveChild("선택 이력 보존 학생", ChildStatus.ACTIVE);
        long eventId = createEvent(createCommand(
                "선택 공지",
                TODAY,
                LocalTime.of(10, 0),
                TargetScope.SELECTED,
                child.getId()
        ));
        setChildStatus(child.getId(), ChildStatus.INACTIVE);

        // when: 미래 상태에서 조회한 뒤 일정 시작 시각을 과거로 옮겨 다시 조회
        List<Long> futureIds = eventIdsFor(child);
        setEventStartAt(eventId, "2026-09-09 23:30:00.000000");
        List<Long> pastIds = eventIdsFor(child);

        // then: SELECTED 명시 관계는 미래·과거 모두 현재 학생 상태로 다시 계산하지 않음
        assertThat(futureIds).containsExactly(eventId);
        assertThat(pastIds).containsExactly(eventId);
    }

    private void assertInvalidEvent(CreateCommand command) {
        assertThatThrownBy(() -> eventService.create(command))
                .isInstanceOfSatisfying(
                        ScheduleValidationException.class,
                        exception -> assertThat(exception.getReason()).isEqualTo(INVALID_EVENT)
                );
    }

    private void assertInvalidTargets(CreateCommand command) {
        assertThatThrownBy(() -> eventService.create(command))
                .isInstanceOfSatisfying(
                        ScheduleValidationException.class,
                        exception -> assertThat(exception.getReason())
                                .isEqualTo(INVALID_EVENT_TARGETS)
                );
    }

    private void assertInvalidUpdateTargets(long eventId, ScheduleEventCommand command) {
        assertThatThrownBy(() -> eventService.update(eventId, command))
                .isInstanceOfSatisfying(
                        ScheduleValidationException.class,
                        exception -> assertThat(exception.getReason())
                                .isEqualTo(INVALID_EVENT_TARGETS)
                );
    }

    private void assertClosureConfirmationRequired(
            org.assertj.core.api.ThrowableAssert.ThrowingCallable action,
            LocalDate closureDate
    ) {
        assertThatThrownBy(action)
                .isInstanceOfSatisfying(
                        ScheduleValidationException.class,
                        exception -> {
                            assertThat(exception.getReason())
                                    .isEqualTo(CLOSURE_CONFIRMATION_REQUIRED);
                            assertThat(exception.getConflictDate()).isEqualTo(closureDate);
                        }
                );
    }

    private static List<AdminScheduleCalendarService.CalendarEntry> calendarEntriesOn(
            AdminScheduleCalendarService.CalendarMonth month,
            LocalDate date
    ) {
        return month.weeks().stream()
                .flatMap(week -> week.days().stream())
                .filter(day -> day.date().equals(date))
                .flatMap(day -> day.entries().stream())
                .toList();
    }

    private long createEvent(CreateCommand command) {
        assertThat(eventService.create(command)).isEqualTo(1);
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM schedule_event", Long.class);
    }

    private CreateCommand createCommand(
            String title,
            LocalDate eventDate,
            LocalTime startTime,
            TargetScope targetScope,
            Long... selectedChildIds
    ) {
        return new CreateCommand(
                title,
                List.of(eventDate),
                startTime,
                targetScope,
                List.of(selectedChildIds),
                List.of()
        );
    }

    private ScheduleEventCommand command(
            String title,
            LocalDate eventDate,
            LocalTime startTime,
            TargetScope targetScope,
            Long... selectedChildIds
    ) {
        return new ScheduleEventCommand(
                title,
                eventDate,
                startTime,
                targetScope,
                List.of(selectedChildIds)
        );
    }

    private CreateCommand createCommand(List<LocalDate> dates, List<LocalDate> confirmedDates) {
        return new CreateCommand("외부 대회", dates, LocalTime.of(18, 30),
                TargetScope.ALL, List.of(), confirmedDates);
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

    private List<Long> eventIdsFor(Child child) {
        return eventService.findForChild(child.getId(), TODAY, TODAY)
                .stream()
                .map(EventSummary::id)
                .toList();
    }

    private List<Long> targetIds(long eventId) {
        return jdbcTemplate.queryForList(
                "SELECT child_id FROM schedule_event_target WHERE event_id = ? ORDER BY child_id",
                Long.class,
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

    private void setChildStatus(long childId, ChildStatus status) {
        jdbcTemplate.update(
                "UPDATE child SET status = ? WHERE id = ?",
                status.name(),
                childId
        );
    }

    private void setChildCreatedAt(long childId, String utcDateTime) {
        jdbcTemplate.update(
                "UPDATE child SET created_at = CAST(? AS DATETIME(6)) WHERE id = ?",
                utcDateTime,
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

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedEventClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
