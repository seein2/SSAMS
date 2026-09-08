package com.ssams.schedule.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.application.RecurringLessonOccurrenceService.LessonOccurrence;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonOccurrence;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonOccurrenceRepository;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.JdbcSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.hibernate.stat.Statistics;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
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
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_LESSON_START_DATE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.OCCURRENCE_CONFLICTS_WITH_LESSON_END;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_CONFLICTS_WITH_LESSON_END;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_NOT_PLANNED;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_NOT_STARTED;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.PARTICIPATION_OVERLAP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({
        TestcontainersConfiguration.class,
        RecurringLessonServiceIntegrationTest.FixedClockConfiguration.class
})
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
class RecurringLessonServiceIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 10);

    @Autowired
    RecurringLessonService lessonService;

    @Autowired
    RecurringLessonOccurrenceService occurrenceService;

    @Autowired
    OfficialHolidaySyncService holidaySyncService;

    @Autowired
    StatementCounter statementCounter;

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

    @Autowired
    EntityManagerFactory entityManagerFactory;

    @AfterEach
    void cleanDatabase() {
        occurrenceRepository.deleteAllInBatch();
        participationRepository.deleteAllInBatch();
        jdbcTemplate.update("DELETE FROM recurring_lesson_weekday");
        lessonRepository.deleteAllInBatch();
        invitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @Test
    void createStoresMinutePrecisionAndAlwaysStartsOpenEnded() {
        // given: KST 오늘 17시 15분에 시작하는 월요일 반복수업 규칙
        RecurringLessonCommand command = new RecurringLessonCommand(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 15),
                TODAY
        );

        // when: 1분 단위 시각과 시작일만으로 수업 생성을 요청
        long lessonId = lessonService.create(command);

        // then: 입력한 시각과 시작일을 저장하고 종료일은 비워 둠
        assertThat(lessonRepository.findById(lessonId))
                .get()
                .satisfies(lesson -> {
                    assertThat(lesson.getStartTime()).isEqualTo(LocalTime.of(17, 15));
                    assertThat(lesson.getStartDate()).isEqualTo(TODAY);
                    assertThat(lesson.getEndDate()).isNull();
                });
    }

    @Test
    void createRejectsFutureStartDateUsingKoreanBusinessDate() {
        // given: 고정 시각 기준 KST 오늘 다음 날에 시작하는 반복수업 입력

        // when: 미래 시작일로 수업 생성을 요청
        // then: KST 오늘 경계 검증으로 거부하고 수업을 저장하지 않음
        assertThatThrownBy(() -> lessonService.create(new RecurringLessonCommand(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                TODAY.plusDays(1)
        ))).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(INVALID_LESSON_START_DATE)
        );
        assertThat(lessonRepository.count()).isZero();
    }

    @Test
    void createRejectsInclusiveBoundaryWithSameTimeAndCommonWeekday() {
        // given: KST 오늘까지 월·수 17시에 운영하는 기존 반복수업
        long existingLessonId = createLesson(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        lessonService.endLesson(existingLessonId, TODAY);

        // when: 기존 마지막 운영일인 오늘부터 수·금 17시 수업을 등록
        // then: 포함 기간 경계와 수요일 슬롯이 겹치므로 거부하고 기존 수업만 유지
        assertThatThrownBy(() -> createLesson(
                Set.of(DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
                LocalTime.of(17, 0),
                TODAY
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(DUPLICATE_LESSON_SLOT)
        );
        assertThat(lessonRepository.findAll())
                .singleElement()
                .extracting(RecurringLesson::getId)
                .isEqualTo(existingLessonId);
    }

    @Test
    void createAllowsEndedSlotFromFollowingDay() {
        // given: 어제 종료된 월·수 17시 수업
        long endedLessonId = createLesson(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        lessonService.endLesson(endedLessonId, TODAY.minusDays(1));

        // when: 오늘부터 같은 요일·시각의 새 수업을 등록
        long followingDayId = createLesson(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                LocalTime.of(17, 0),
                TODAY
        );

        // then: 종료 다음 날부터 시작해 기간이 겹치지 않는 새 수업을 저장함
        assertThat(lessonRepository.findById(followingDayId)).isPresent();
        assertThat(lessonRepository.count()).isEqualTo(2);
    }

    @Test
    void createAllowsSameTimeWhenWeekdaysAreDisjoint() {
        // given: 오늘부터 월·수 17시에 운영하는 열린 수업
        createLesson(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                LocalTime.of(17, 0),
                TODAY
        );

        // when: 같은 시각에 요일이 겹치지 않는 화·목 수업을 등록
        long disjointWeekdaysId = createLesson(
                Set.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                TODAY
        );

        // then: 공통 요일이 없는 수업은 별도 슬롯으로 저장함
        assertThat(lessonRepository.findById(disjointWeekdaysId)).isPresent();
        assertThat(lessonRepository.count()).isEqualTo(2);
    }

    @Test
    void createAllowsSameWeekdaysAtDifferentTime() {
        // given: 오늘부터 월·수 17시에 운영하는 열린 수업
        createLesson(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                LocalTime.of(17, 0),
                TODAY
        );

        // when: 같은 요일에 시작 시각이 다른 수업을 등록
        long differentTimeId = createLesson(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                LocalTime.of(17, 1),
                TODAY
        );

        // then: 1분이라도 시각이 다른 수업은 별도 슬롯으로 저장함
        assertThat(lessonRepository.findById(differentTimeId)).isPresent();
        assertThat(lessonRepository.count()).isEqualTo(2);
    }

    @Test
    void occurrencesIncludeBothLessonBoundariesAndOnlySelectedWeekdays() {
        // given: 시작일과 오늘 종료일이 모두 선택 요일인 화·목 반복수업
        long lessonId = createLesson(
                Set.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        lessonService.endLesson(lessonId, TODAY);

        // when: 수업 전체 기간의 정상 반복 회차를 계산
        List<LessonOccurrence> occurrences = occurrenceService.findAll(
                LocalDate.of(2026, 9, 1),
                TODAY
        );

        // then: 시작일과 종료일을 포함한 화·목 날짜만 반환함
        assertThat(occurrences)
                .extracting(LessonOccurrence::lessonDate)
                .containsExactly(
                        LocalDate.of(2026, 9, 1),
                        LocalDate.of(2026, 9, 3),
                        LocalDate.of(2026, 9, 8),
                        TODAY
                );
        assertThat(occurrences).extracting(LessonOccurrence::lessonId).containsOnly(lessonId);
    }

    @Test
    void childOccurrencesUseIntersectionOfLessonAndInclusiveParticipationPeriod() {
        // given: 화·목 수업에 9월 3일부터 9월 8일까지 참여한 ACTIVE 학생
        Child child = saveChild("조회 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        RecurringLesson lesson = lessonRepository.findById(lessonId).orElseThrow();
        participationRepository.saveAndFlush(RecurringLessonParticipation.create(
                lesson,
                child.getId(),
                LocalDate.of(2026, 9, 3),
                LocalDate.of(2026, 9, 8)
        ));
        lessonService.endLesson(lessonId, TODAY);

        // when: 전체 수업 기간에서 해당 학생의 회차를 조회
        List<LessonOccurrence> occurrences = occurrenceService.findForChild(
                child.getId(),
                LocalDate.of(2026, 9, 1),
                TODAY
        );

        // then: 수업과 참여기간의 교집합이며 참여 양쪽 경계 회차를 모두 포함함
        assertThat(occurrences)
                .extracting(LessonOccurrence::lessonDate)
                .containsExactly(LocalDate.of(2026, 9, 3), LocalDate.of(2026, 9, 8));
    }

    @Test
    void childCanJoinMultipleLessonsFromNonLessonWeekdayWithoutDateShifting() {
        // given: 목요일인 오늘과 각각 월요일·화요일에 운영하는 서로 다른 두 수업
        Child child = saveChild("복수 수업 학생", ChildStatus.ACTIVE);
        long mondayLessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        long tuesdayLessonId = createLesson(
                Set.of(DayOfWeek.TUESDAY),
                LocalTime.of(18, 0),
                LocalDate.of(2026, 9, 1)
        );

        // when: 학생에게 두 수업 모두 오늘을 참여 시작일로 차례로 배정
        lessonService.enroll(mondayLessonId, child.getId(), TODAY);
        lessonService.enroll(tuesdayLessonId, child.getId(), TODAY);
        List<LessonOccurrence> occurrences = occurrenceService.findForChild(
                child.getId(),
                TODAY,
                LocalDate.of(2026, 9, 15)
        );

        // then: 두 참여 시작일은 목요일 그대로이며 실제 첫 회차는 다음 월요일·화요일에 계산됨
        assertThat(participationRepository.findAll())
                .hasSize(2)
                .allSatisfy(participation ->
                        assertThat(participation.getStartDate()).isEqualTo(TODAY)
                );
        assertThat(occurrences)
                .extracting(LessonOccurrence::lessonId, LessonOccurrence::lessonDate)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                mondayLessonId,
                                LocalDate.of(2026, 9, 14)
                        ),
                        org.assertj.core.groups.Tuple.tuple(
                                tuesdayLessonId,
                                LocalDate.of(2026, 9, 15)
                        )
                );
    }

    @Test
    void participationEndsOnKoreanTodayInclusivelyAndRejoinsOnlyTheFollowingDay() {
        // given: ACTIVE 학생이 9월 1일부터 참여한 열린 반복수업
        Child child = saveChild("재참여 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 9, 1)
        );
        lessonService.endParticipationForChild(
                child.getId(),
                lessonId,
                participationId
        );

        // when: KST 오늘인 마지막 수강일 당일과 다음 날에 각각 재참여를 시도
        assertThatThrownBy(() -> lessonService.enroll(
                lessonId,
                child.getId(),
                TODAY
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(PARTICIPATION_OVERLAP)
        );
        lessonService.enroll(lessonId, child.getId(), TODAY.plusDays(1));

        // then: 기존 마지막 날과 새 참여 시작일이 겹치지 않는 두 이력을 보존함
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
    void futurePlannedParticipationCancellationDeletesOpenRow() {
        // given: 미래에 시작할 종료일 없는 참여 예정
        Child child = saveChild("예정 취소 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 9, 14)
        );

        // when: 시작일이 아직 오지 않은 열린 참여 예정을 취소
        lessonService.cancelPlannedParticipation(lessonId, participationId);

        // then: 참여 행을 삭제하고 같은 학생을 후보로 다시 노출함
        assertThat(participationRepository.findAll()).isEmpty();
        assertThat(lessonService.findDetail(lessonId).candidates())
                .extracting(RecurringLessonService.ParticipationCandidate::childId)
                .contains(child.getId());
    }

    @Test
    void futurePlannedParticipationCancellationDeletesFiniteRow() {
        // given: 미래에 시작하고 종료일도 지정된 참여 예정
        Child child = saveChild("유한 예정 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        RecurringLesson lesson = lessonRepository.findById(lessonId).orElseThrow();
        long participationId = participationRepository.saveAndFlush(
                RecurringLessonParticipation.create(
                        lesson,
                        child.getId(),
                        LocalDate.of(2026, 9, 21),
                        LocalDate.of(2026, 9, 28)
                )
        ).getId();

        // when: 시작일이 아직 오지 않은 유한 참여 예정을 취소
        lessonService.cancelPlannedParticipation(lessonId, participationId);

        // then: 종료일이 있어도 참여 행을 삭제하고 학생을 후보로 다시 노출함
        assertThat(participationRepository.findById(participationId)).isEmpty();
        assertThat(lessonService.findDetail(lessonId).candidates())
                .extracting(RecurringLessonService.ParticipationCandidate::childId)
                .contains(child.getId());
    }

    @Test
    void futurePlannedParticipationCannotBeEndedFromEitherEntryPoint() {
        // given: KST 내일부터 시작하도록 배정된 종료일 없는 참여 예정
        Child child = saveChild("종료 불가 예정 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                TODAY.plusDays(1)
        );

        // when: 수업 상세와 학생 상세 진입점에서 각각 KST 오늘 즉시 종료를 요청
        // then: 두 요청 모두 아직 시작하지 않은 참여 사유로 거부하고 종료일을 저장하지 않음
        assertThatThrownBy(() -> lessonService.endParticipation(
                lessonId,
                participationId
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(PARTICIPATION_NOT_STARTED)
        );
        assertThatThrownBy(() -> lessonService.endParticipationForChild(
                child.getId(),
                lessonId,
                participationId
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(PARTICIPATION_NOT_STARTED)
        );
        assertThat(participationRepository.findById(participationId))
                .get()
                .extracting(RecurringLessonParticipation::getEndDate)
                .isNull();
    }

    @Test
    void plannedParticipationCancellationRejectsParticipationStartedBeforeToday() {
        // given: 오늘 전에 시작한 열린 참여
        Child child = saveChild("과거 시작 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 9, 3)
        );

        // when: 이미 시작한 참여를 예정 취소로 삭제
        // then: 예정 상태가 아니라는 사유로 거부하고 참여를 유지함
        assertThatThrownBy(() -> lessonService.cancelPlannedParticipation(
                lessonId,
                participationId
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(PARTICIPATION_NOT_PLANNED)
        );
        assertThat(participationRepository.findById(participationId)).isPresent();
    }

    @Test
    void plannedParticipationCancellationRejectsParticipationStartingToday() {
        // given: KST 오늘 시작한 열린 참여
        Child child = saveChild("오늘 시작 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        long participationId = lessonService.enroll(lessonId, child.getId(), TODAY);

        // when: 오늘 시작한 참여를 예정 취소로 삭제
        // then: 오늘은 이미 시작한 포함 경계이므로 거부하고 참여를 유지함
        assertThatThrownBy(() -> lessonService.cancelPlannedParticipation(
                lessonId,
                participationId
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(PARTICIPATION_NOT_PLANNED)
        );
        assertThat(participationRepository.findById(participationId)).isPresent();
    }

    @Test
    void plannedParticipationCancellationRejectsEndedParticipation() {
        // given: 과거에 시작하고 이미 종료된 참여
        Child child = saveChild("종료 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 3)
        );
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 9, 3)
        );
        lessonService.endParticipation(
                lessonId,
                participationId
        );

        // when: 종료 이력을 예정 취소로 물리 삭제
        // then: 예정 상태가 아니라는 사유로 거부하고 종료 이력을 유지함
        assertThatThrownBy(() -> lessonService.cancelPlannedParticipation(
                lessonId,
                participationId
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(PARTICIPATION_NOT_PLANNED)
        );
        assertThat(participationRepository.findById(participationId))
                .get()
                .extracting(RecurringLessonParticipation::getEndDate)
                .isEqualTo(TODAY);
    }

    @Test
    void plannedParticipationCancellationRejectsParticipationFromAnotherLesson() {
        // given: 미래 참여가 속한 원본 수업과 관계없는 다른 수업
        Child child = saveChild("다른 수업 학생", ChildStatus.ACTIVE);
        long originalLessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        long unrelatedLessonId = createLesson(
                Set.of(DayOfWeek.FRIDAY),
                LocalTime.of(18, 0),
                LocalDate.of(2026, 9, 1)
        );
        long participationId = lessonService.enroll(
                originalLessonId,
                child.getId(),
                TODAY.plusDays(1)
        );

        // when: 다른 수업 ID와 함께 참여 취소를 요청
        // then: 관계를 노출하지 않는 404로 거부하고 원본 참여를 유지함
        assertThatThrownBy(() -> lessonService.cancelPlannedParticipation(
                unrelatedLessonId,
                participationId
        )).isInstanceOf(ScheduleNotFoundException.class);
        assertThat(participationRepository.findById(participationId)).isPresent();
    }

    @Test
    void childScopedParticipationEndRejectsParticipationFromAnotherChild() {
        // given: 같은 수업에 참여 중인 원본 학생과 URL 문맥에 사용될 다른 학생
        Child originalChild = saveChild("종료 원본 학생", ChildStatus.ACTIVE);
        Child unrelatedChild = saveChild("종료 다른 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        long participationId = lessonService.enroll(
                lessonId,
                originalChild.getId(),
                LocalDate.of(2026, 9, 1)
        );

        // when: 다른 학생 ID와 원본 수업·참여 ID를 조합해 수강 종료를 요청
        // then: 세 식별자의 관계가 일치하지 않아 404 예외로 거부하고 원본 참여를 유지함
        assertThatThrownBy(() -> lessonService.endParticipationForChild(
                unrelatedChild.getId(),
                lessonId,
                participationId
        )).isInstanceOf(ScheduleNotFoundException.class);
        assertThat(participationRepository.findById(participationId))
                .get()
                .extracting(RecurringLessonParticipation::getEndDate)
                .isNull();
    }

    @Test
    void childScopedParticipationEndRejectsParticipationFromAnotherLesson() {
        // given: 학생의 현재 참여가 속한 원본 수업과 관계없는 다른 반복수업
        Child child = saveChild("종료 수업 검증 학생", ChildStatus.ACTIVE);
        long originalLessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        long unrelatedLessonId = createLesson(
                Set.of(DayOfWeek.FRIDAY),
                LocalTime.of(18, 0),
                LocalDate.of(2026, 9, 1)
        );
        long participationId = lessonService.enroll(
                originalLessonId,
                child.getId(),
                LocalDate.of(2026, 9, 1)
        );

        // when: 같은 학생 ID와 다른 수업 ID를 원본 참여 ID에 조합해 수강 종료를 요청
        // then: 수업·참여 관계가 일치하지 않아 404 예외로 거부하고 원본 참여를 유지함
        assertThatThrownBy(() -> lessonService.endParticipationForChild(
                child.getId(),
                unrelatedLessonId,
                participationId
        )).isInstanceOf(ScheduleNotFoundException.class);
        assertThat(participationRepository.findById(participationId))
                .get()
                .extracting(RecurringLessonParticipation::getEndDate)
                .isNull();
    }

    @Test
    void inactiveStudentCannotStartOrRejoinLesson() {
        // given: INACTIVE 학생과 등록된 반복수업
        Child inactiveChild = saveChild("비활성 학생", ChildStatus.INACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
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
    void endedLessonRejectsNewEnrollment() {
        // given: 오늘 종료된 반복수업과 새 ACTIVE 학생
        Child child = saveChild("종료 수업 새 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        lessonService.endLesson(lessonId, TODAY);

        // when: 종료 당일에 새 학생을 추가
        // then: 종료 상태로 거부하고 참여 이력을 만들지 않음
        assertThatThrownBy(() -> lessonService.enroll(
                lessonId,
                child.getId(),
                TODAY
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(ENDED_RULE)
        );
        assertThat(participationRepository.count()).isZero();
    }

    @Test
    void endedLessonRejectsParticipationEnd() {
        // given: 열린 참여 이력이 있는 수업을 오늘 종료한 상태
        Child child = saveChild("종료 수업 기존 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 9, 1)
        );
        lessonService.endLesson(lessonId, TODAY);

        // when: 종료 당일에 개별 참여를 다시 종료
        // then: 종료된 수업 변경을 거부하고 기존 열린 참여행을 그대로 보존함
        assertThatThrownBy(() -> lessonService.endParticipation(
                lessonId,
                participationId
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(ENDED_RULE)
        );
        assertThat(participationRepository.findById(participationId))
                .get()
                .extracting(RecurringLessonParticipation::getEndDate)
                .isNull();
    }

    @Test
    void endedLessonRejectsRepeatedEnd() {
        // given: 오늘을 마지막 운영일로 이미 종료한 반복수업
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        lessonService.endLesson(lessonId, TODAY);

        // when: 같은 수업에 종료를 다시 요청
        // then: 종료 상태로 거부하고 최초 종료일을 유지함
        assertThatThrownBy(() -> lessonService.endLesson(
                lessonId,
                TODAY
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(ENDED_RULE)
        );
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate())
                .isEqualTo(TODAY);
    }

    @Test
    void laterInactiveStatusDoesNotEndOrRemoveExistingParticipation() {
        // given: ACTIVE 상태에서 목요일 반복수업 참여를 시작한 학생
        Child child = saveChild("상태 변경 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        lessonService.enroll(lessonId, child.getId(), LocalDate.of(2026, 9, 1));

        // when: 참여 시작 뒤 학생 상태를 INACTIVE로 변경하고 오늘 회차를 조회
        jdbcTemplate.update("UPDATE child SET status = 'INACTIVE' WHERE id = ?", child.getId());
        List<LessonOccurrence> occurrences = occurrenceService.findForChild(
                child.getId(),
                TODAY,
                TODAY
        );

        // then: 기존 참여는 자동 종료·삭제되지 않고 오늘 회차도 그대로 계산함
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
    void endLessonMarksManagementEndedButIncludesLastOccurrenceAndParticipationBoundary() {
        // given: 오늘 회차만 18시로 변경했고 열린 참여가 있는 목요일 수업
        Child child = saveChild("종료 이력 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 9, 1)
        );
        occurrenceService.changeTime(lessonId, TODAY, LocalTime.of(18, 0));

        // when: 오늘을 포함 경계인 마지막 운영일로 지정
        lessonService.endLesson(lessonId, TODAY);

        // then: 관리는 종료되지만 오늘 회차·참여 경계와 저장 예외 이력은 모두 보존됨
        assertThat(lessonService.findDetail(lessonId).lifecycle())
                .isEqualTo(RecurringLessonService.LessonLifecycle.ENDED);
        assertThat(occurrenceService.findForChild(child.getId(), TODAY, TODAY))
                .singleElement()
                .extracting(LessonOccurrence::startTime)
                .isEqualTo(LocalTime.of(18, 0));
        assertThat(participationRepository.findById(participationId))
                .get()
                .extracting(RecurringLessonParticipation::getEndDate)
                .isNull();
        assertThat(occurrenceRepository.findAll())
                .singleElement()
                .satisfies(occurrence -> {
                    assertThat(occurrence.getLessonDate()).isEqualTo(TODAY);
                    assertThat(occurrence.getStatus())
                            .isEqualTo(RecurringLessonOccurrence.Status.TIME_CHANGED);
                });
    }

    @Test
    void endLessonRejectsParticipationStartingAfterLastOperationDate() {
        // given: 오늘 뒤에 시작할 열린 참여 예정이 있는 반복수업
        Child child = saveChild("미래 참여 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        long participationId = lessonService.enroll(
                lessonId,
                child.getId(),
                LocalDate.of(2026, 10, 5)
        );

        // when: 참여 시작 전인 오늘에 수업을 종료
        // then: 참여 충돌로 전체 요청을 거부하고 수업과 참여 예정을 유지함
        assertThatThrownBy(() -> lessonService.endLesson(
                lessonId,
                TODAY
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(PARTICIPATION_CONFLICTS_WITH_LESSON_END)
        );
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate()).isNull();
        assertThat(participationRepository.findById(participationId)).isPresent();
    }

    @Test
    void lessonDetailCountsOnlyItsFourQueriesWhenAnotherThreadReadsHolidaySyncStatus() throws Exception {
        // given: 같은 반복수업에 참여 중인 ACTIVE 학생 12명과 별도 스레드에서 공휴일 상태를 조회할 실행기
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        RecurringLesson lesson = lessonRepository.findById(lessonId).orElseThrow();
        for (int index = 0; index < 12; index++) {
            Child child = saveChild("명단 쿼리 학생 " + index, ChildStatus.ACTIVE);
            participationRepository.save(RecurringLessonParticipation.create(
                    lesson,
                    child.getId(),
                    LocalDate.of(2026, 9, 1),
                    null
            ));
        }
        participationRepository.flush();
        Statistics statistics = statistics();
        statistics.clear();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        RecurringLessonService.RecurringLessonDetail detail;
        int queryCount;
        long totalQueryCount;

        // when: 측정 구간 안에 다른 스레드의 실제 공휴일 조회를 완료한 뒤 현재 스레드에서 수업 상세를 조회
        statementCounter.start();
        try {
            Future<?> holidayLookup = executor.submit(() -> holidaySyncService.findStatus(2026));
            holidayLookup.get(10, TimeUnit.SECONDS);
            detail = lessonService.findDetail(lessonId);
            queryCount = statementCounter.count();
            totalQueryCount = statistics.getPrepareStatementCount();
        } finally {
            statementCounter.stop();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        // then: 전체 통계에는 공휴일 조회가 추가되지만 수업·참여·학생·후보 조회는 현재 스레드의 네 쿼리로 유지
        assertThat(detail.participations()).hasSize(12);
        assertThat(detail.candidates()).isEmpty();
        assertThat(queryCount).isEqualTo(4);
        assertThat(totalQueryCount).isGreaterThan(4);
    }

    @Test
    void endLessonRejectsParticipationEndingAfterLastOperationDate() {
        // given: 미래까지 종료일이 지정된 참여가 있는 반복수업
        Child child = saveChild("종료일 초과 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        RecurringLesson lesson = lessonRepository.findById(lessonId).orElseThrow();
        long participationId = participationRepository.saveAndFlush(
                RecurringLessonParticipation.create(
                        lesson,
                        child.getId(),
                        LocalDate.of(2026, 9, 1),
                        LocalDate.of(2026, 10, 5)
                )
        ).getId();

        // when: 참여 종료일보다 이른 오늘에 수업을 종료
        // then: 참여 충돌로 전체 요청을 거부하고 양쪽 기간을 그대로 유지함
        assertThatThrownBy(() -> lessonService.endLesson(
                lessonId,
                TODAY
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
        // given: 오늘 뒤 회차가 휴강 처리된 열린 월요일 수업
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );
        LocalDate conflictDate = LocalDate.of(2026, 10, 5);
        occurrenceService.cancel(lessonId, conflictDate);

        // when: 미래 예외 회차보다 이른 오늘에 수업을 종료
        // then: 회차 충돌 날짜와 전용 사유로 거부하고 원본을 유지함
        assertThatThrownBy(() -> lessonService.endLesson(
                lessonId,
                TODAY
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
    void endLessonAcceptsStartDateAsInclusiveLowerBound() {
        // given: 9월 1일 시작한 열린 수업
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );

        // when: 수업 시작일을 마지막 운영일로 지정
        lessonService.endLesson(lessonId, LocalDate.of(2026, 9, 1));

        // then: 시작일을 포함 경계로 종료일에 저장함
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate())
                .isEqualTo(LocalDate.of(2026, 9, 1));
    }

    @Test
    void endLessonRejectsDateBeforeLessonStart() {
        // given: 9월 1일 시작한 열린 수업
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );

        // when: 시작일 전 날짜로 수업 종료를 요청
        // then: 종료일 범위 오류로 거부하고 열린 상태를 유지함
        assertThatThrownBy(() -> lessonService.endLesson(
                lessonId,
                LocalDate.of(2026, 8, 31)
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(INVALID_LESSON_END_DATE)
        );
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate()).isNull();
    }

    @Test
    void endLessonRejectsDateAfterKoreanBusinessToday() {
        // given: KST 오늘까지 진행 중인 열린 수업
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );

        // when: KST 내일로 수업 종료를 요청
        // then: 미래 종료 예약을 거부하고 열린 상태를 유지함
        assertThatThrownBy(() -> lessonService.endLesson(
                lessonId,
                TODAY.plusDays(1)
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(INVALID_LESSON_END_DATE)
        );
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate()).isNull();
    }

    @Test
    void endLessonRejectsMissingLastOperationDate() {
        // given: 종료일이 없는 진행 중 수업
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
        );

        // when: 마지막 운영일 없이 수업 종료를 요청
        // then: 종료일 필수 검증으로 거부하고 열린 상태를 유지함
        assertThatThrownBy(() -> lessonService.endLesson(lessonId, null))
                .isInstanceOfSatisfying(
                        ScheduleValidationException.class,
                        exception -> assertThat(exception.getReason())
                                .isEqualTo(INVALID_LESSON_END_DATE)
                );
        assertThat(lessonRepository.findById(lessonId).orElseThrow().getEndDate()).isNull();
    }

    @Test
    void concurrentCreationOfSameSlotLeavesExactlyOneLesson() throws Exception {
        // given: KST 오늘부터 같은 월·수 17시 슬롯을 등록하려는 두 독립 트랜잭션
        RecurringLessonCommand command = new RecurringLessonCommand(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                LocalTime.of(17, 0),
                TODAY
        );
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        // when: 두 요청이 준비된 뒤 같은 슬롯 생성을 동시에 시작
        Future<Integer> first = executor.submit(() -> createAfterSignal(ready, start, command));
        Future<Integer> second = executor.submit(() -> createAfterSignal(ready, start, command));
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

        // then: 충돌 가드 잠금 뒤 한 요청만 성공하고 열린 수업도 하나만 남음
        assertThat(results).containsExactlyInAnyOrder(1, 0);
        assertThat(lessonRepository.findAll())
                .singleElement()
                .satisfies(lesson -> {
                    assertThat(lesson.getStartTime()).isEqualTo(LocalTime.of(17, 0));
                    assertThat(lesson.getStartDate()).isEqualTo(TODAY);
                    assertThat(lesson.getEndDate()).isNull();
                });
    }

    @Test
    void concurrentEnrollmentCreatesOnlyOneOpenParticipation() throws Exception {
        // given: 같은 ACTIVE 학생과 수업에 대한 두 동시 참여 요청
        Child child = saveChild("동시 요청 학생", ChildStatus.ACTIVE);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1)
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

    private long createLesson(
            Set<DayOfWeek> weekdays,
            LocalTime startTime,
            LocalDate startDate
    ) {
        return lessonService.create(new RecurringLessonCommand(
                weekdays,
                startTime,
                startDate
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

    private Statistics statistics() {
        return entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    }

    private static final class StatementCounter implements StatementInspector {

        private final ThreadLocal<Integer> statements = new ThreadLocal<>();

        @Override
        public String inspect(String sql) {
            Integer count = statements.get();
            if (count != null) {
                statements.set(count + 1);
            }
            return sql;
        }

        void start() {
            statements.set(0);
        }

        int count() {
            return statements.get();
        }

        void stop() {
            statements.remove();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        StatementCounter statementCounter() {
            return new StatementCounter();
        }

        @Bean
        HibernatePropertiesCustomizer statementCounterCustomizer(StatementCounter counter) {
            return properties -> properties.put(JdbcSettings.STATEMENT_INSPECTOR, counter);
        }

        @Bean
        @Primary
        Clock fixedScheduleClock() {
            return Clock.fixed(
                    Instant.parse("2026-09-09T15:30:00Z"),
                    ZoneOffset.UTC
            );
        }
    }
}
