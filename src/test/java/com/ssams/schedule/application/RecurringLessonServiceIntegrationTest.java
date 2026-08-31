package com.ssams.schedule.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.application.RecurringLessonOccurrenceService.AdminLessonOccurrence;
import com.ssams.schedule.application.RecurringLessonOccurrenceService.LessonOccurrence;
import com.ssams.schedule.application.RecurringLessonService.RecurringLessonDetail;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonOccurrence;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonOccurrenceRepository;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.ssams.schedule.application.ScheduleValidationException.Reason.CHILD_NOT_ACTIVE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.DUPLICATE_LESSON_SLOT;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.ENDED_RULE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_LESSON_END_DATE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.OCCURRENCE_CONFLICTS_WITH_LESSON_END;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.OCCURRENCE_CONFLICTS_WITH_CHANGED_RULE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_CONFLICTS_WITH_CHANGED_RULE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_CONFLICTS_WITH_LESSON_END;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_NOT_PLANNED;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_OVERLAP;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.TODAY_LESSON_ALREADY_STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({
        TestcontainersConfiguration.class,
        RecurringLessonServiceIntegrationTest.FixedClockConfiguration.class
})
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class RecurringLessonServiceIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 10);
    private static final String CONTINUATION_FAILURE_CONSTRAINT =
            "schedule_test_reject_continuation";

    @Autowired
    RecurringLessonService lessonService;

    @Autowired
    RecurringLessonOccurrenceService occurrenceService;

    @Autowired
    RecurringLessonRepository lessonRepository;

    @Autowired
    RecurringLessonParticipationRepository participationRepository;

    @Autowired
    RecurringLessonOccurrenceRepository occurrenceRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    AccountInvitationRepository invitationRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @AfterEach
    void cleanDatabase() {
        dropContinuationFailureConstraint();
        occurrenceRepository.deleteAllInBatch();
        participationRepository.deleteAllInBatch();
        jdbcTemplate.update("DELETE FROM recurring_lesson_weekday");
        lessonRepository.deleteAllInBatch();
        invitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @Test
    void createAcceptsMinutePrecisionStartTime() {
        // given: 17시 15분에 시작하는 월요일 반복수업 규칙
        RecurringLessonCommand command = new RecurringLessonCommand(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 15),
                LocalDate.of(2026, 9, 14),
                null
        );

        // when: 1분 단위 시각으로 수업 생성을 요청
        long lessonId = lessonService.create(command);

        // then: 입력한 17시 15분을 그대로 수업 시작 시간으로 저장
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getStartTime())
                .isEqualTo(LocalTime.of(17, 15));
    }

    @Test
    void createRejectsInclusivePeriodBoundaryWithSameTimeAndCommonWeekday() {
        // given: 9월 30일을 포함해 월·수 17시에 운영하는 기존 반복수업
        long existingLessonId = createLesson(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30)
        );

        // when: 같은 9월 30일부터 수·금 17시에 시작하는 수업을 등록
        // then: 포함 기간 경계와 수요일 슬롯이 겹치므로 전용 사유로 거부하고 기존 수업만 유지
        assertThatThrownBy(() -> createLesson(
                Set.of(DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 30),
                LocalDate.of(2026, 10, 31)
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(DUPLICATE_LESSON_SLOT)
        );
        assertThat(lessonRepository.findAll())
                .singleElement()
                .extracting(RecurringLesson::getId)
                .isEqualTo(existingLessonId);
    }

    @Test
    void createAllowsNonOverlappingPeriodDisjointWeekdaysOrDifferentTime() {
        // given: 9월 동안 월·수 17시에 운영하는 기존 반복수업
        createLesson(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30)
        );

        // when: 기간, 요일 교집합, 시작 시각 중 하나씩 겹치지 않는 세 수업을 등록
        long nonOverlappingPeriodId = createLesson(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 10, 1),
                LocalDate.of(2026, 10, 31)
        );
        long disjointWeekdaysId = createLesson(
                Set.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30)
        );
        long differentTimeId = createLesson(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                LocalTime.of(17, 1),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 30)
        );

        // then: 세 충돌 조건이 모두 성립하지 않는 수업은 각각 저장
        assertThat(lessonRepository.findAll())
                .extracting(RecurringLesson::getId)
                .contains(nonOverlappingPeriodId, disjointWeekdaysId, differentTimeId)
                .hasSize(4);
    }

    @Test
    void changeAcceptsMinutePrecisionStartTime() {
        // given: 17시 정각으로 저장된 진행 중인 월요일 반복수업
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );

        // when: 적용일부터 수업 시간을 17시 15분으로 변경
        long resultingLessonId = lessonService.changeRule(
                lessonId,
                new RecurringLessonChangeCommand(
                        Set.of(DayOfWeek.MONDAY),
                        LocalTime.of(17, 15),
                        null,
                        TODAY
                )
        );

        // then: 변경된 규칙은 17시 15분을 그대로 사용
        assertThat(lessonRepository.findById(resultingLessonId).orElseThrow().getStartTime())
                .isEqualTo(LocalTime.of(17, 15));
    }

    @Test
    void changeRejectsAnotherLessonSlotWithoutMutatingOriginalRule() {
        // given: 월요일 17시 원본 수업과 10월부터 목요일 18시에 운영하는 다른 수업
        long originalLessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 12, 31)
        );
        createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(18, 0),
                LocalDate.of(2026, 10, 1),
                null
        );

        // when: 원본을 10월 1일부터 화·목 18시 수업으로 변경
        // then: 다른 수업의 목요일 슬롯과 겹쳐 거부하고 원본 규칙과 이력을 전혀 변경하지 않음
        assertThatThrownBy(() -> lessonService.changeRule(
                originalLessonId,
                new RecurringLessonChangeCommand(
                        Set.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY),
                        LocalTime.of(18, 0),
                        LocalDate.of(2026, 12, 31),
                        LocalDate.of(2026, 10, 1)
                )
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(DUPLICATE_LESSON_SLOT)
        );
        RecurringLesson unchanged = lessonRepository.findByIdWithWeekdays(originalLessonId)
                .orElseThrow();
        assertThat(unchanged.getWeekdays()).containsExactly(DayOfWeek.MONDAY);
        assertThat(unchanged.getStartTime()).isEqualTo(LocalTime.of(17, 0));
        assertThat(unchanged.getStartDate()).isEqualTo(LocalDate.of(2026, 9, 1));
        assertThat(unchanged.getEndDate()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(unchanged.getSuccessorId()).isNull();
        assertThat(lessonRepository.count()).isEqualTo(2);
    }

    @Test
    void occurrencesIncludeBothRuleBoundariesAndOnlySelectedWeekdays() {
        // given: 시작일과 종료일이 모두 선택 요일인 화·목 반복수업
        long lessonId = createLesson(
                Set.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 10)
        );

        // when: 수업 전체 기간의 정상 반복 회차를 계산
        List<LessonOccurrence> occurrences = occurrenceService.findAll(
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 10)
        );

        // then: 양쪽 경계일을 포함한 화·목 날짜만 반환하고 별도 회차 행은 저장하지 않음
        assertThat(occurrences)
                .extracting(LessonOccurrence::lessonDate)
                .containsExactly(
                        LocalDate.of(2026, 9, 1),
                        LocalDate.of(2026, 9, 3),
                        LocalDate.of(2026, 9, 8),
                        LocalDate.of(2026, 9, 10)
                );
        assertThat(occurrences)
                .extracting(LessonOccurrence::lessonId)
                .containsOnly(lessonId);
        assertThat(participationRepository.count()).isZero();
    }

    @Test
    void childOccurrencesUseIntersectionOfRuleAndInclusiveParticipationPeriod() {
        // given: 화·목 수업에 9월 3일부터 9월 8일까지 참여한 ACTIVE 학생
        Child child = saveChild("조회 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 10)
        );
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 9, 3)
        );
        lessonService.endParticipation(
                lessonId,
                participationId,
                LocalDate.of(2026, 9, 8)
        );

        // when: 전체 수업 기간에서 해당 학생의 회차를 조회
        List<LessonOccurrence> occurrences = occurrenceService.findForChild(
                child.getId(),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 9, 10)
        );

        // then: 규칙과 참여기간의 교집합이며 참여 양쪽 경계 회차를 모두 포함
        assertThat(occurrences)
                .extracting(LessonOccurrence::lessonDate)
                .containsExactly(
                        LocalDate.of(2026, 9, 3),
                        LocalDate.of(2026, 9, 8)
                );
    }

    @Test
    void participationCanEndInclusivelyAndRejoinOnlyTheFollowingDay() {
        // given: ACTIVE 학생이 9월 1일부터 참여한 무기한 반복수업
        Child child = saveChild("재참여 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 9, 1)
        );
        lessonService.endParticipation(
                lessonId,
                participationId,
                LocalDate.of(2026, 9, 15)
        );

        // when: 마지막 수강일 당일과 다음 날에 각각 재참여를 시도
        assertThatThrownBy(() -> lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 9, 15)
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(PARTICIPATION_OVERLAP)
        );
        lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 9, 16)
        );

        // then: 9월 15일은 기존 참여에만 포함되고 9월 16일부터 새 참여 이력이 생성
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
                                LocalDate.of(2026, 9, 15)
                        ),
                        org.assertj.core.groups.Tuple.tuple(
                                LocalDate.of(2026, 9, 16),
                                null
                        )
                );
    }

    @Test
    void futurePlannedParticipationCancellationDeletesOpenAndFiniteRows() {
        // given: 미래 월요일부터 시작할 종료일 없는 참여와 종료일이 있는 참여 예정
        Child openChild = saveChild("예정 취소 학생", ChildStatus.ACTIVE);
        Child finiteChild = saveChild("유한 예정 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        LocalDate openStart = LocalDate.of(2026, 9, 14);
        LocalDate finiteStart = LocalDate.of(2026, 9, 21);
        LocalDate finiteEnd = LocalDate.of(2026, 9, 28);
        long openParticipationId = lessonService.enroll(
                lessonId,
                openChild.getId(),
                openStart
        );
        long finiteParticipationId = lessonService.enroll(
                lessonId,
                finiteChild.getId(),
                finiteStart
        );
        lessonService.endParticipation(lessonId, finiteParticipationId, finiteEnd);
        assertThat(occurrenceService.findForChild(openChild.getId(), openStart, openStart))
                .hasSize(1);
        assertThat(occurrenceService.findForChild(finiteChild.getId(), finiteStart, finiteEnd))
                .hasSize(2);

        // when: 시작일이 아직 오지 않은 두 참여 예정을 취소
        lessonService.cancelPlannedParticipation(lessonId, openParticipationId);
        lessonService.cancelPlannedParticipation(lessonId, finiteParticipationId);

        // then: 종료일 유무와 관계없이 참여 행과 회차를 삭제하고 두 학생을 후보로 다시 노출
        assertThat(participationRepository.findAll()).isEmpty();
        assertThat(occurrenceService.findForChild(openChild.getId(), openStart, openStart))
                .isEmpty();
        assertThat(occurrenceService.findForChild(finiteChild.getId(), finiteStart, finiteEnd))
                .isEmpty();
        assertThat(lessonService.findDetail(lessonId).candidates())
                .extracting(RecurringLessonService.ParticipationCandidate::childId)
                .containsExactlyInAnyOrder(openChild.getId(), finiteChild.getId());
    }

    @Test
    void plannedParticipationCancellationRejectsStartedEndedAndUnrelatedRows() {
        // given: 과거·오늘 시작한 열린 참여, 이미 종료된 참여와 다른 수업
        Child pastChild = saveChild("과거 시작 학생", ChildStatus.ACTIVE);
        Child startedChild = saveChild("시작한 학생", ChildStatus.ACTIVE);
        Child endedChild = saveChild("종료 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        long unrelatedLessonId = createLesson(
                Set.of(DayOfWeek.FRIDAY),
                LocalTime.of(18, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        long pastParticipationId = lessonService.enroll(
                lessonId,
                pastChild.getId(),
                LocalDate.of(2026, 9, 3)
        );
        long startedParticipationId = lessonService.enroll(
                lessonId,
                startedChild.getId(),
                TODAY
        );
        long endedParticipationId = lessonService.enroll(
                lessonId,
                endedChild.getId(),
                LocalDate.of(2026, 9, 3)
        );
        lessonService.endParticipation(
                lessonId,
                endedParticipationId,
                LocalDate.of(2026, 9, 3)
        );

        // when: 과거·오늘 시작 및 종료 참여와 다른 수업 ID로 참여 취소를 각각 요청
        // then: 취소 가능 상태가 아닌 세 요청은 안전한 사유로, 관계가 틀린 요청은 404로 거부
        assertThatThrownBy(() -> lessonService.cancelPlannedParticipation(
                lessonId,
                pastParticipationId
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(PARTICIPATION_NOT_PLANNED)
        );
        assertThatThrownBy(() -> lessonService.cancelPlannedParticipation(
                lessonId,
                startedParticipationId
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(PARTICIPATION_NOT_PLANNED)
        );
        assertThatThrownBy(() -> lessonService.cancelPlannedParticipation(
                lessonId,
                endedParticipationId
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(PARTICIPATION_NOT_PLANNED)
        );
        assertThatThrownBy(() -> lessonService.cancelPlannedParticipation(
                unrelatedLessonId,
                startedParticipationId
        )).isInstanceOf(ScheduleNotFoundException.class);
        assertThat(participationRepository.findAll()).hasSize(3);
    }

    @Test
    void inactiveStudentCannotStartOrRejoinLesson() {
        // given: INACTIVE 학생과 등록된 반복수업
        Child inactiveChild = saveChild("비활성 학생", ChildStatus.INACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );

        // when: 비활성 학생을 수업에 추가
        // then: ACTIVE 상태 검증으로 거부하고 참여 이력을 만들지 않음
        assertThatThrownBy(() -> lessonService.enroll(
                lessonId,
                inactiveChild.getId(),
                TODAY
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(CHILD_NOT_ACTIVE)
        );
        assertThat(participationRepository.count()).isZero();
    }

    @Test
    void endedLessonRejectsAllManagementChanges() {
        // given: 종료된 반복수업에 개별 종료일 없이 보존된 참여 이력과 새 ACTIVE 학생
        Child existingChild = saveChild("종료 수업 기존 학생", ChildStatus.ACTIVE);
        Child newChild = saveChild("종료 수업 새 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 8, 1),
                LocalDate.of(2026, 8, 31)
        );
        RecurringLesson lesson = lessonRepository.findById(lessonId).orElseThrow();
        long participationId = participationRepository.save(
                RecurringLessonParticipation.create(
                        lesson,
                        existingChild.getId(),
                        LocalDate.of(2026, 8, 1),
                        null
                )
        ).getId();

        // when: 종료된 수업에 학생 추가, 참여 종료, 수업 종료일 재지정을 각각 시도
        // then: 세 변경 모두 종료 규칙 검증으로 거부되고 보존된 수업과 참여 이력이 바뀌지 않음
        assertThatThrownBy(() -> lessonService.enroll(
                lessonId,
                newChild.getId(),
                LocalDate.of(2026, 8, 15)
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(ENDED_RULE)
        );
        assertThatThrownBy(() -> lessonService.endParticipation(
                lessonId,
                participationId,
                LocalDate.of(2026, 8, 20)
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(ENDED_RULE)
        );
        assertThatThrownBy(() -> lessonService.endLesson(
                lessonId,
                TODAY
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(ENDED_RULE)
        );
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate())
                .isEqualTo(LocalDate.of(2026, 8, 31));
        assertThat(participationRepository.findAll())
                .singleElement()
                .extracting(RecurringLessonParticipation::getEndDate)
                .isNull();
    }

    @Test
    void laterInactiveStatusDoesNotEndOrRemoveExistingParticipation() {
        // given: ACTIVE 상태에서 반복수업 참여를 시작한 학생
        Child child = saveChild("상태 변경 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        lessonService.enroll(lessonId, child.getId(), LocalDate.of(2026, 9, 1));

        // when: 참여 시작 뒤 학생 상태를 INACTIVE로 변경하고 학생 회차를 조회
        jdbcTemplate.update(
                "UPDATE child SET status = 'INACTIVE' WHERE id = ?",
                child.getId()
        );
        List<LessonOccurrence> occurrences = occurrenceService.findForChild(
                child.getId(),
                TODAY,
                TODAY
        );

        // then: 기존 참여는 자동 종료·삭제되지 않고 오늘 회차 이력도 그대로 계산
        assertThat(participationRepository.findAll())
                .singleElement()
                .extracting(RecurringLessonParticipation::getEndDate)
                .isNull();
        assertThat(occurrences)
                .singleElement()
                .extracting(LessonOccurrence::lessonDate)
                .isEqualTo(TODAY);
    }

    @Test
    void changeRuleSplitsHistoryAndMovesActiveAndFutureParticipations() {
        // given: 종료·진행·미래 참여 이력이 함께 있는 월·수·금 반복수업
        Child endedChild = saveChild("종료 학생", ChildStatus.ACTIVE);
        Child activeChild = saveChild("진행 학생", ChildStatus.ACTIVE);
        Child futureChild = saveChild("미래 학생", ChildStatus.ACTIVE);
        long originalLessonId = createLesson(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 12, 31)
        );
        long endedParticipationId = lessonService.enroll(
                originalLessonId,
                endedChild.getId(),
                LocalDate.of(2026, 9, 1)
        );
        lessonService.endParticipation(
                originalLessonId,
                endedParticipationId,
                LocalDate.of(2026, 9, 20)
        );
        lessonService.enroll(
                originalLessonId,
                activeChild.getId(),
                LocalDate.of(2026, 9, 1)
        );
        long futureParticipationId = lessonService.enroll(
                originalLessonId,
                futureChild.getId(),
                LocalDate.of(2026, 10, 10)
        );
        lessonService.endParticipation(
                originalLessonId,
                futureParticipationId,
                LocalDate.of(2026, 10, 20)
        );

        // when: 10월 1일부터 화·목 18시 규칙으로 변경
        long replacementLessonId = lessonService.changeRule(
                originalLessonId,
                new RecurringLessonChangeCommand(
                        Set.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY),
                        LocalTime.of(18, 0),
                        LocalDate.of(2026, 12, 31),
                        LocalDate.of(2026, 10, 1)
                )
        );

        // then: 기존 규칙과 완료 이력은 보존되고 진행·미래 참여만 새 규칙으로 이어짐
        assertThat(replacementLessonId).isNotEqualTo(originalLessonId);
        RecurringLesson original = lessonRepository.findById(originalLessonId).orElseThrow();
        RecurringLesson replacement = lessonRepository.findByIdWithWeekdays(replacementLessonId)
                .orElseThrow();
        assertThat(original.getEndDate()).isEqualTo(LocalDate.of(2026, 9, 30));
        assertThat(original.getSuccessorId()).isEqualTo(replacementLessonId);
        assertThat(replacement.getStartDate()).isEqualTo(LocalDate.of(2026, 10, 1));
        assertThat(replacement.getWeekdays())
                .containsExactlyInAnyOrder(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY);

        List<RecurringLessonParticipation> oldPeriods = participationRepository
                .findAllByRecurringLesson_IdOrderByStartDateAscIdAsc(originalLessonId);
        List<RecurringLessonParticipation> newPeriods = participationRepository
                .findAllByRecurringLesson_IdOrderByStartDateAscIdAsc(replacementLessonId);
        assertThat(oldPeriods).hasSize(2);
        assertThat(oldPeriods)
                .extracting(RecurringLessonParticipation::getEndDate)
                .containsExactlyInAnyOrder(
                        LocalDate.of(2026, 9, 20),
                        LocalDate.of(2026, 9, 30)
                );
        assertThat(newPeriods).hasSize(2);
        assertThat(newPeriods)
                .extracting(
                        RecurringLessonParticipation::getChildId,
                        RecurringLessonParticipation::getStartDate,
                        RecurringLessonParticipation::getEndDate
                )
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(
                                activeChild.getId(),
                                LocalDate.of(2026, 10, 1),
                                null
                        ),
                        org.assertj.core.groups.Tuple.tuple(
                                futureChild.getId(),
                                LocalDate.of(2026, 10, 10),
                                LocalDate.of(2026, 10, 20)
                        )
                );
    }

    @Test
    void changeBeforeFirstOccurrenceUpdatesRuleWithoutEmptyHistory() {
        // given: 미래에 시작하며 아직 계산 가능한 회차가 없는 반복수업
        Child child = saveChild("예정 학생", ChildStatus.ACTIVE);
        LocalDate futureStart = LocalDate.of(2026, 9, 20);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                futureStart,
                null
        );
        lessonService.enroll(lessonId, child.getId(), futureStart);

        // when: 첫 적용일에 화·목 18시로 규칙을 변경
        long resultingLessonId = lessonService.changeRule(
                lessonId,
                new RecurringLessonChangeCommand(
                        Set.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY),
                        LocalTime.of(18, 0),
                        null,
                        futureStart
                )
        );

        // then: 빈 과거 규칙을 만들지 않고 같은 수업과 참여 시작일을 직접 갱신
        assertThat(resultingLessonId).isEqualTo(lessonId);
        assertThat(lessonRepository.count()).isEqualTo(1);
        RecurringLessonDetail detail = lessonService.findDetail(lessonId);
        assertThat(detail.weekdays())
                .containsExactly(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY);
        assertThat(detail.participations())
                .singleElement()
                .extracting(RecurringLessonService.ParticipationPeriod::startDate)
                .isEqualTo(futureStart);
    }

    @Test
    void changeRuleRejectsStoredOccurrenceOnOrAfterEffectiveDate() {
        // given: 10월 1일 이후인 10월 5일 회차가 취소된 월요일 반복수업
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 12, 31)
        );
        LocalDate conflictDate = LocalDate.of(2026, 10, 5);
        occurrenceService.cancel(lessonId, conflictDate);

        // when: 취소 회차보다 앞선 10월 1일부터 장기 규칙을 변경
        // then: 충돌 회차 날짜를 포함해 거부하고 기존 규칙과 예외를 그대로 보존
        assertThatThrownBy(() -> lessonService.changeRule(
                lessonId,
                new RecurringLessonChangeCommand(
                        Set.of(DayOfWeek.TUESDAY),
                        LocalTime.of(18, 0),
                        LocalDate.of(2026, 12, 31),
                        LocalDate.of(2026, 10, 1)
                )
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> {
                    assertThat(exception.getReason())
                            .isEqualTo(OCCURRENCE_CONFLICTS_WITH_CHANGED_RULE);
                    assertThat(exception.getConflictDate()).isEqualTo(conflictDate);
                }
        );
        RecurringLesson unchanged = lessonRepository.findById(lessonId).orElseThrow();
        assertThat(unchanged.getEndDate()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(unchanged.getSuccessorId()).isNull();
        assertThat(occurrenceRepository.findAll())
                .singleElement()
                .extracting(RecurringLessonOccurrence::getLessonDate)
                .isEqualTo(conflictDate);
    }

    @Test
    void changeRuleRejectsStoredOccurrenceAfterShortenedEndDate() {
        // given: 10월 5일 취소 회차가 저장된 연말까지의 월요일 17시 반복수업
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 12, 31)
        );
        LocalDate conflictDate = LocalDate.of(2026, 10, 5);
        occurrenceService.cancel(lessonId, conflictDate);

        // when: 요일·시각은 그대로 두고 저장 회차 전인 9월 30일로 종료일만 단축
        // then: 동일 패턴 변경도 미래 회차 예외를 우회하지 못하고 원래 종료일과 예외를 보존
        assertThatThrownBy(() -> lessonService.changeRule(
                lessonId,
                new RecurringLessonChangeCommand(
                        Set.of(DayOfWeek.MONDAY),
                        LocalTime.of(17, 0),
                        LocalDate.of(2026, 9, 30),
                        TODAY
                )
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> {
                    assertThat(exception.getReason())
                            .isEqualTo(OCCURRENCE_CONFLICTS_WITH_CHANGED_RULE);
                    assertThat(exception.getConflictDate()).isEqualTo(conflictDate);
                }
        );
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate())
                .isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(occurrenceRepository.findAll())
                .singleElement()
                .extracting(RecurringLessonOccurrence::getLessonDate)
                .isEqualTo(conflictDate);
    }

    @Test
    void changeRulePreservesStoredOccurrenceBeforeEffectiveDate() {
        // given: 적용일 전인 9월 28일 회차만 취소된 월요일 반복수업
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 12, 31)
        );
        LocalDate cancelledDate = LocalDate.of(2026, 9, 28);
        occurrenceService.cancel(lessonId, cancelledDate);

        // when: 취소 회차 다음인 10월 1일부터 화요일 18시 규칙으로 변경
        long replacementId = lessonService.changeRule(
                lessonId,
                new RecurringLessonChangeCommand(
                        Set.of(DayOfWeek.TUESDAY),
                        LocalTime.of(18, 0),
                        LocalDate.of(2026, 12, 31),
                        LocalDate.of(2026, 10, 1)
                )
        );

        // then: 변경은 성공하고 이전 규칙에 속한 취소 이력도 그대로 조회
        assertThat(replacementId).isNotEqualTo(lessonId);
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate())
                .isEqualTo(LocalDate.of(2026, 9, 30));
        assertThat(occurrenceService.findAllIncludingExceptions(cancelledDate, cancelledDate))
                .singleElement()
                .extracting(
                        AdminLessonOccurrence::lessonId,
                        AdminLessonOccurrence::status
                )
                .containsExactly(
                        lessonId,
                        RecurringLessonOccurrence.Status.CANCELLED
                );
    }

    @Test
    void changeTodayIsRejectedAfterEitherOldOrNewOccurrenceHasStarted() {
        // given: KST 오늘 08시에 시작한 목요일 반복수업과 09시의 고정 현재 시각
        assertThat(TODAY.getDayOfWeek()).isEqualTo(DayOfWeek.THURSDAY);
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(8, 0),
                LocalDate.of(2026, 9, 1),
                null
        );

        // when: 오늘부터 금요일 10시로 장기 규칙 변경
        // then: 이미 시작한 기존 오늘 회차를 지우지 않도록 전체 변경을 거부
        assertThatThrownBy(() -> lessonService.changeRule(
                lessonId,
                new RecurringLessonChangeCommand(
                        Set.of(DayOfWeek.FRIDAY),
                        LocalTime.of(10, 0),
                        null,
                        TODAY
                )
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(TODAY_LESSON_ALREADY_STARTED)
        );
        assertThat(lessonRepository.count()).isEqualTo(1);
    }

    @Test
    void failedRuleSplitRollsBackBeforeChangingAnyHistory() {
        // given: 10월 20일까지 명시된 미래 참여가 있는 연말 종료 수업
        Child child = saveChild("충돌 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 12, 31)
        );
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 10, 10)
        );
        lessonService.endParticipation(
                lessonId,
                participationId,
                LocalDate.of(2026, 10, 20)
        );

        // when: 미래 참여보다 이른 10월 5일을 새 수업 종료일로 지정
        assertThatThrownBy(() -> lessonService.changeRule(
                lessonId,
                new RecurringLessonChangeCommand(
                        Set.of(DayOfWeek.TUESDAY),
                        LocalTime.of(18, 0),
                        LocalDate.of(2026, 10, 5),
                        LocalDate.of(2026, 10, 1)
                )
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(PARTICIPATION_CONFLICTS_WITH_CHANGED_RULE)
        );

        // then: 기존 규칙과 참여기간이 바뀌지 않고 후속 규칙도 생성되지 않음
        RecurringLesson original = lessonRepository.findById(lessonId).orElseThrow();
        assertThat(original.getEndDate()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(lessonRepository.count()).isEqualTo(1);
        assertThat(participationRepository.findById(participationId).orElseThrow().getEndDate())
                .isEqualTo(LocalDate.of(2026, 10, 20));
    }

    @Test
    void databaseFailureDuringContinuationInsertRollsBackEntireRuleSplit() {
        // given: 적용일에 새 참여행을 만들어야 하는 진행 중 참여와 INSERT 실패 트리거
        Child child = saveChild("롤백 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 12, 31)
        );
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 9, 1)
        );
        jdbcTemplate.execute("""
                ALTER TABLE recurring_lesson_participation
                ADD CONSTRAINT schedule_test_reject_continuation
                CHECK (start_date <> '2026-10-01')
                """);

        // when: 기존 규칙 종료와 후속 규칙 생성 뒤 참여 연속행 INSERT가 DB에서 실패
        try {
            assertThatThrownBy(() -> lessonService.changeRule(
                    lessonId,
                    new RecurringLessonChangeCommand(
                            Set.of(DayOfWeek.TUESDAY),
                            LocalTime.of(18, 0),
                            LocalDate.of(2026, 12, 31),
                            LocalDate.of(2026, 10, 1)
                    )
            )).isInstanceOf(RuntimeException.class);
        } finally {
            dropContinuationFailureConstraint();
        }

        // then: 기존 종료일·후속 연결·참여기간이 모두 원상태이고 새 규칙이 남지 않음
        RecurringLesson original = lessonRepository.findById(lessonId).orElseThrow();
        assertThat(original.getEndDate()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(original.getSuccessorId()).isNull();
        assertThat(lessonRepository.count()).isEqualTo(1);
        RecurringLessonParticipation participation = participationRepository
                .findById(participationId)
                .orElseThrow();
        assertThat(participation.getEndDate()).isNull();
        assertThat(participation.getRecurringLesson().getId()).isEqualTo(lessonId);
    }

    @Test
    void endLessonClipsEffectiveParticipationWithoutDeletingStoredHistory() {
        // given: 열린 참여기간과 종료일 당일의 시간 변경 회차가 있는 무기한 월요일 수업
        Child child = saveChild("종료 이력 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 9, 1)
        );
        LocalDate changedOccurrenceDate = LocalDate.of(2026, 9, 21);
        occurrenceService.changeTime(
                lessonId,
                changedOccurrenceDate,
                LocalTime.of(18, 0)
        );

        // when: 변경 회차 당일인 9월 21일을 포함 경계인 마지막 운영일로 지정
        lessonService.endLesson(lessonId, changedOccurrenceDate);

        // then: 수업 유효 종료만 잘리고 열린 참여행과 기존 회차 예외 행은 원형 그대로 보존
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate())
                .isEqualTo(changedOccurrenceDate);
        RecurringLessonParticipation participation = participationRepository
                .findById(participationId)
                .orElseThrow();
        assertThat(participation.getEndDate()).isNull();
        assertThat(participation.getRecurringLesson().getId()).isEqualTo(lessonId);
        assertThat(occurrenceRepository.findAll())
                .singleElement()
                .satisfies(occurrence -> {
                    assertThat(occurrence.getLessonDate()).isEqualTo(changedOccurrenceDate);
                    assertThat(occurrence.getStatus())
                            .isEqualTo(RecurringLessonOccurrence.Status.TIME_CHANGED);
                    assertThat(occurrence.getChangedStartTime()).isEqualTo(LocalTime.of(18, 0));
                });
        assertThat(lessonService.findDetail(lessonId).participations())
                .singleElement()
                .extracting(RecurringLessonService.ParticipationPeriod::effectiveEndDate)
                .isEqualTo(changedOccurrenceDate);
    }

    @Test
    void endLessonRejectsParticipationStartingAfterLastOperationDate() {
        // given: 10월 5일부터 시작할 열린 참여 예정이 있는 무기한 월요일 수업
        Child child = saveChild("미래 참여 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 10, 5)
        );

        // when: 참여 예정일보다 앞선 9월 30일에 수업을 종료
        // then: 참여 충돌 전용 사유로 전체 요청을 거부하고 수업과 참여 예정 모두 유지
        assertThatThrownBy(() -> lessonService.endLesson(
                lessonId,
                LocalDate.of(2026, 9, 30)
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(PARTICIPATION_CONFLICTS_WITH_LESSON_END)
        );
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate()).isNull();
        assertThat(participationRepository.findById(participationId))
                .get()
                .extracting(RecurringLessonParticipation::getEndDate)
                .isNull();
    }

    @Test
    void endLessonRejectsParticipationEndingAfterLastOperationDate() {
        // given: 9월 1일부터 10월 5일까지 참여하도록 명시된 학생이 있는 무기한 월요일 수업
        Child child = saveChild("종료일 초과 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 9, 1)
        );
        lessonService.endParticipation(
                lessonId,
                participationId,
                LocalDate.of(2026, 10, 5)
        );

        // when: 명시된 마지막 수강일보다 앞선 9월 30일에 수업을 종료
        // then: 참여 종료일 충돌로 전체 요청을 거부하고 수업과 참여기간을 그대로 유지
        assertThatThrownBy(() -> lessonService.endLesson(
                lessonId,
                LocalDate.of(2026, 9, 30)
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(PARTICIPATION_CONFLICTS_WITH_LESSON_END)
        );
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate()).isNull();
        assertThat(participationRepository.findById(participationId).orElseThrow().getEndDate())
                .isEqualTo(LocalDate.of(2026, 10, 5));
    }

    @Test
    void endLessonRejectsStoredOccurrenceAfterLastOperationDate() {
        // given: 종료 후보일 뒤인 10월 5일 회차가 취소된 무기한 월요일 수업
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        LocalDate conflictDate = LocalDate.of(2026, 10, 5);
        occurrenceService.cancel(lessonId, conflictDate);

        // when: 취소 회차보다 앞선 9월 30일을 마지막 운영일로 지정
        // then: 회차 충돌 전용 사유와 날짜로 거부하고 수업과 회차 예외를 그대로 유지
        assertThatThrownBy(() -> lessonService.endLesson(
                lessonId,
                LocalDate.of(2026, 9, 30)
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> {
                    assertThat(exception.getReason())
                            .isEqualTo(OCCURRENCE_CONFLICTS_WITH_LESSON_END);
                    assertThat(exception.getConflictDate()).isEqualTo(conflictDate);
                }
        );
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate()).isNull();
        assertThat(occurrenceRepository.findAll())
                .singleElement()
                .extracting(RecurringLessonOccurrence::getLessonDate)
                .isEqualTo(conflictDate);
    }

    @Test
    void endLessonAllowsSafeExtensionButRejectsPastDateAndSlotConflict() {
        // given: 10월 31일 종료 수업 두 개와 그중 화요일 슬롯을 11월 1일부터 이어 쓰는 다른 수업
        long extendableLessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 10, 31)
        );
        long conflictingLessonId = createLesson(
                Set.of(DayOfWeek.TUESDAY),
                LocalTime.of(18, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 10, 31)
        );
        createLesson(
                Set.of(DayOfWeek.TUESDAY),
                LocalTime.of(18, 0),
                LocalDate.of(2026, 11, 1),
                null
        );

        // when: KST 어제·오늘, 빈 슬롯의 연장일, 다른 수업과 겹치는 연장일을 각각 지정
        // then: 과거일과 슬롯 충돌만 거부하고 오늘 경계 및 충돌 없는 기존 종료일 연장은 저장
        assertThatThrownBy(() -> lessonService.endLesson(
                extendableLessonId,
                TODAY.minusDays(1)
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(INVALID_LESSON_END_DATE)
        );
        lessonService.endLesson(extendableLessonId, TODAY);
        lessonService.endLesson(
                extendableLessonId,
                LocalDate.of(2026, 11, 1)
        );
        assertThatThrownBy(() -> lessonService.endLesson(
                conflictingLessonId,
                LocalDate.of(2026, 11, 1)
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(DUPLICATE_LESSON_SLOT)
        );
        assertThat(lessonRepository.findById(extendableLessonId).orElseThrow().getEndDate())
                .isEqualTo(LocalDate.of(2026, 11, 1));
        assertThat(lessonRepository.findById(conflictingLessonId).orElseThrow().getEndDate())
                .isEqualTo(LocalDate.of(2026, 10, 31));
    }

    @Test
    void supersededRuleRejectsFurtherManagementChanges() {
        // given: 미래 적용일 분할로 후속 규칙이 연결된 이전 규칙
        Child child = saveChild("봉인 규칙 학생", ChildStatus.ACTIVE);
        long originalLessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 12, 31)
        );
        long replacementLessonId = lessonService.changeRule(
                originalLessonId,
                new RecurringLessonChangeCommand(
                        Set.of(DayOfWeek.TUESDAY),
                        LocalTime.of(18, 0),
                        LocalDate.of(2026, 12, 31),
                        LocalDate.of(2026, 10, 1)
                )
        );

        // when: 이전 규칙에 학생 추가, 규칙 변경, 수업 종료일 재지정을 각각 시도
        // then: 세 요청 모두 봉인된 규칙 검증으로 거부되어 후속 규칙과 겹치지 않음
        assertThatThrownBy(() -> lessonService.enroll(
                originalLessonId,
                child.getId(),
                TODAY
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(ScheduleValidationException.Reason.SUPERSEDED_RULE)
        );
        assertThatThrownBy(() -> lessonService.endLesson(
                originalLessonId,
                TODAY
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(ScheduleValidationException.Reason.SUPERSEDED_RULE)
        );
        assertThatThrownBy(() -> lessonService.changeRule(
                originalLessonId,
                new RecurringLessonChangeCommand(
                        Set.of(DayOfWeek.MONDAY),
                        LocalTime.of(17, 0),
                        null,
                        TODAY
                )
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(ScheduleValidationException.Reason.SUPERSEDED_RULE)
        );
        RecurringLesson original = lessonRepository.findById(originalLessonId).orElseThrow();
        assertThat(original.getSuccessorId()).isEqualTo(replacementLessonId);
        assertThat(original.getEndDate()).isEqualTo(LocalDate.of(2026, 9, 30));
        assertThat(participationRepository.count()).isZero();
    }

    @Test
    void unchangedPatternCannotUsePastEndOrInvalidEffectiveDate() {
        // given: 오늘 진행 중이며 연말까지인 월요일 17시 반복수업
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 12, 31)
        );

        // when: 요일·시각은 그대로 두고 과거 종료일과 적용일을 제출
        // then: 과거 회차를 없애지 못하게 거부하고 기존 종료일을 유지
        assertThatThrownBy(() -> lessonService.changeRule(
                lessonId,
                new RecurringLessonChangeCommand(
                        Set.of(DayOfWeek.MONDAY),
                        LocalTime.of(17, 0),
                        LocalDate.of(2026, 9, 5),
                        LocalDate.of(2026, 9, 5)
                )
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(ScheduleValidationException.Reason.INVALID_EFFECTIVE_DATE)
        );
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate())
                .isEqualTo(LocalDate.of(2026, 12, 31));
    }

    @Test
    void concurrentCreationOfSameSlotLeavesExactlyOneLesson() throws Exception {
        // given: 같은 기간의 월·수 17시 슬롯을 등록하려는 두 독립 트랜잭션
        RecurringLessonCommand command = new RecurringLessonCommand(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 14),
                null
        );
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        // when: 두 요청이 모두 준비된 뒤 같은 슬롯 생성을 동시에 시작
        Future<Integer> first = executor.submit(
                () -> createAfterSignal(ready, start, command)
        );
        Future<Integer> second = executor.submit(
                () -> createAfterSignal(ready, start, command)
        );
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        List<Integer> results;
        try {
            results = List.of(
                    first.get(10, TimeUnit.SECONDS),
                    second.get(10, TimeUnit.SECONDS)
            );
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        // then: DB 가드 잠금 뒤 한 요청만 성공하고 다른 요청은 중복 사유로 거부
        assertThat(results).containsExactlyInAnyOrder(1, 0);
        assertThat(lessonRepository.findAll())
                .singleElement()
                .satisfies(lesson -> {
                    assertThat(lesson.getStartTime()).isEqualTo(LocalTime.of(17, 0));
                    assertThat(lesson.getStartDate()).isEqualTo(LocalDate.of(2026, 9, 14));
                    assertThat(lesson.getEndDate()).isNull();
                });
    }

    @Test
    void concurrentChangesToSameSlotLeaveExactlyOneCurrentRule() throws Exception {
        // given: 서로 다른 슬롯의 두 수업과 둘 다 10월부터 금요일 19시로 바꾸는 요청
        long firstLessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 12, 31)
        );
        long secondLessonId = createLesson(
                Set.of(DayOfWeek.WEDNESDAY),
                LocalTime.of(18, 0),
                LocalDate.of(2026, 9, 1),
                LocalDate.of(2026, 12, 31)
        );
        RecurringLessonChangeCommand command = new RecurringLessonChangeCommand(
                Set.of(DayOfWeek.FRIDAY),
                LocalTime.of(19, 0),
                LocalDate.of(2026, 12, 31),
                LocalDate.of(2026, 10, 1)
        );
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        // when: 서로 다른 원본 행을 잠그는 두 규칙 변경을 같은 시점에 시작
        Future<Integer> first = executor.submit(
                () -> changeAfterSignal(ready, start, firstLessonId, command)
        );
        Future<Integer> second = executor.submit(
                () -> changeAfterSignal(ready, start, secondLessonId, command)
        );
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        start.countDown();
        List<Integer> results;
        try {
            results = List.of(
                    first.get(10, TimeUnit.SECONDS),
                    second.get(10, TimeUnit.SECONDS)
            );
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        // then: 전역 가드로 한 변경만 성공하고 금요일 19시의 현재 규칙도 하나만 남음
        assertThat(results).containsExactlyInAnyOrder(1, 0);
        assertThat(lessonRepository.findAllBySuccessorIdIsNullOrderByStartDateDescIdDesc())
                .filteredOn(lesson -> lesson.getStartTime().equals(LocalTime.of(19, 0)))
                .filteredOn(lesson -> lesson.getWeekdays().contains(DayOfWeek.FRIDAY))
                .singleElement();
        assertThat(lessonRepository.count()).isEqualTo(3);
    }

    @Test
    void concurrentEnrollmentCreatesOnlyOneOpenParticipation() throws Exception {
        // given: 같은 ACTIVE 학생과 수업에 대한 두 동시 참여 요청
        Child child = saveChild("동시 요청 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        // when: 두 트랜잭션이 같은 시작일로 거의 동시에 학생을 추가
        Future<Integer> first = executor.submit(
                () -> enrollAfterSignal(start, lessonId, child.getId())
        );
        Future<Integer> second = executor.submit(
                () -> enrollAfterSignal(start, lessonId, child.getId())
        );
        start.countDown();
        int successfulRequests;
        try {
            successfulRequests = first.get() + second.get();
        } finally {
            executor.shutdownNow();
        }

        // then: 수업 행 잠금으로 한 요청만 성공하고 열린 참여기간도 하나만 남음
        assertThat(successfulRequests).isEqualTo(1);
        assertThat(participationRepository
                .findAllByRecurringLesson_IdAndChildIdOrderByStartDateAscIdAsc(
                        lessonId,
                        child.getId()
                )).hasSize(1);
    }

    private int enrollAfterSignal(CountDownLatch start, long lessonId, long childId)
            throws InterruptedException {
        start.await();
        try {
            lessonService.enroll(lessonId, childId, TODAY);
            return 1;
        } catch (ScheduleValidationException exception) {
            assertThat(exception.getReason()).isEqualTo(PARTICIPATION_OVERLAP);
            return 0;
        }
    }

    private int createAfterSignal(
            CountDownLatch ready,
            CountDownLatch start,
            RecurringLessonCommand command
    ) throws InterruptedException {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("concurrent lesson creation did not start in time");
        }
        try {
            lessonService.create(command);
            return 1;
        } catch (ScheduleValidationException exception) {
            assertThat(exception.getReason()).isEqualTo(DUPLICATE_LESSON_SLOT);
            return 0;
        }
    }

    private int changeAfterSignal(
            CountDownLatch ready,
            CountDownLatch start,
            long lessonId,
            RecurringLessonChangeCommand command
    ) throws InterruptedException {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("concurrent lesson change did not start in time");
        }
        try {
            lessonService.changeRule(lessonId, command);
            return 1;
        } catch (ScheduleValidationException exception) {
            assertThat(exception.getReason()).isEqualTo(DUPLICATE_LESSON_SLOT);
            return 0;
        }
    }

    private long createLesson(
            Set<DayOfWeek> weekdays,
            LocalTime startTime,
            LocalDate startDate,
            LocalDate endDate
    ) {
        return lessonService.create(new RecurringLessonCommand(
                weekdays,
                startTime,
                startDate,
                endDate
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

    private void dropContinuationFailureConstraint() {
        Integer constraintCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM information_schema.table_constraints
                WHERE constraint_schema = DATABASE()
                  AND table_name = 'recurring_lesson_participation'
                  AND constraint_name = ?
                """, Integer.class, CONTINUATION_FAILURE_CONSTRAINT);
        if (constraintCount != null && constraintCount > 0) {
            jdbcTemplate.execute(
                    "ALTER TABLE recurring_lesson_participation DROP CHECK "
                            + CONTINUATION_FAILURE_CONSTRAINT
            );
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedScheduleClock() {
            return Clock.fixed(
                    Instant.parse("2026-09-10T00:00:00Z"),
                    ZoneOffset.UTC
            );
        }
    }
}
