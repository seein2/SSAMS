package com.ssams.schedule.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.application.RecurringLessonOccurrenceService.AdminLessonOccurrence;
import com.ssams.schedule.application.RecurringLessonOccurrenceService.LessonOccurrence;
import com.ssams.schedule.domain.FacilityClosure;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonAttendance;
import com.ssams.schedule.domain.RecurringLessonOccurrence;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonOccurrenceRepository;
import com.ssams.schedule.repository.RecurringLessonAttendanceRepository;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import com.ssams.schedule.repository.FacilityClosureRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static com.ssams.schedule.application.ScheduleValidationException.Reason.ENDED_RULE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.ATTENDANCE_EXISTS;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_OCCURRENCE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class RecurringLessonOccurrenceServiceIntegrationTest {

    @Autowired
    RecurringLessonOccurrenceService occurrenceService;

    @Autowired
    RecurringLessonRepository lessonRepository;

    @Autowired
    RecurringLessonParticipationRepository participationRepository;

    @Autowired
    RecurringLessonOccurrenceRepository occurrenceRepository;

    @Autowired
    RecurringLessonAttendanceRepository attendanceRepository;

    @Autowired
    FacilityClosureService closureService;

    @Autowired
    FacilityClosureRepository closureRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @AfterEach
    void cleanDatabase() {
        attendanceRepository.deleteAllInBatch();
        closureRepository.deleteAllInBatch();
        occurrenceRepository.deleteAllInBatch();
        participationRepository.deleteAllInBatch();
        jdbcTemplate.update("DELETE FROM recurring_lesson_weekday");
        lessonRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @Test
    void attendanceBlocksCancellationAndMakesRestoreKeepANormalOccurrence() {
        // given: 학생 출석이 연결된 오늘 정규수업 회차를 시간 변경한 상태
        Child child = saveChild("출석 연결 학생");
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        RecurringLesson lesson = lessonRepository.findByIdWithWeekdays(lessonId).orElseThrow();
        LocalDate lessonDate = LocalDate.of(2026, 9, 10);
        RecurringLessonOccurrence occurrence = occurrenceRepository.saveAndFlush(
                RecurringLessonOccurrence.create(lesson, lessonDate)
        );
        attendanceRepository.saveAndFlush(RecurringLessonAttendance.create(
                occurrence,
                child.getId(),
                RecurringLessonAttendance.Status.PRESENT
        ));
        occurrenceService.changeTime(lessonId, lessonDate, LocalTime.of(18, 0));

        // when: 출석이 있는 회차를 휴강한 뒤 원래 규칙 복원을 각각 요청
        // then: 휴강은 거부하고 복원은 회차를 삭제하지 않은 채 NORMAL로 유지
        assertThatThrownBy(() -> occurrenceService.cancel(lessonId, lessonDate))
                .isInstanceOfSatisfying(
                        ScheduleValidationException.class,
                        exception -> assertThat(exception.getReason())
                                .isEqualTo(ATTENDANCE_EXISTS)
                );
        occurrenceService.restore(lessonId, lessonDate);
        assertThat(occurrenceRepository.findAll())
                .singleElement()
                .satisfies(restored -> {
                    assertThat(restored.getStatus())
                            .isEqualTo(RecurringLessonOccurrence.Status.NORMAL);
                    assertThat(restored.getChangedStartTime()).isNull();
                });
        assertThat(attendanceRepository.count()).isEqualTo(1);
    }

    @Test
    void restoreKeepsOccurrenceWithAttendanceRevisionAfterRowsAreCleared() {
        // given: 출석 행은 모두 지웠지만 revision 1 이력을 보존한 시간 변경 회차
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        RecurringLesson lesson = lessonRepository.findByIdWithWeekdays(lessonId).orElseThrow();
        LocalDate lessonDate = LocalDate.of(2026, 9, 10);
        RecurringLessonOccurrence occurrence = RecurringLessonOccurrence.create(lesson, lessonDate);
        occurrence.changeStartTime(LocalTime.of(18, 0));
        occurrence.advanceAttendanceRevision();
        occurrenceRepository.saveAndFlush(occurrence);

        // when: 출석 이력이 있는 회차를 원래 반복 규칙으로 복원
        occurrenceService.restore(lessonId, lessonDate);

        // then: ABA 방지 revision을 잃지 않도록 NORMAL tombstone으로 보존
        assertThat(occurrenceRepository.findAll())
                .singleElement()
                .satisfies(restored -> {
                    assertThat(restored.getStatus())
                            .isEqualTo(RecurringLessonOccurrence.Status.NORMAL);
                    assertThat(restored.getChangedStartTime()).isNull();
                    assertThat(restored.getAttendanceRevision()).isEqualTo(1);
                });
    }

    @Test
    void adminOccurrencesKeepCancellationAndApplyChangedTimeToEffectiveLessons() {
        // given: 세 번 열리는 월요일 수업의 첫 회차는 취소하고 둘째 회차는 시간 변경
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 7),
                null
        );
        occurrenceService.cancel(lessonId, LocalDate.of(2026, 9, 7));
        occurrenceService.changeTime(
                lessonId,
                LocalDate.of(2026, 9, 14),
                LocalTime.of(18, 30)
        );

        // when: 관리자용 전체 회차와 실제 유효 회차를 각각 조회
        List<AdminLessonOccurrence> adminOccurrences = occurrenceService
                .findAllIncludingExceptions(
                        LocalDate.of(2026, 9, 7),
                        LocalDate.of(2026, 9, 21)
                );
        List<LessonOccurrence> effectiveOccurrences = occurrenceService.findAll(
                LocalDate.of(2026, 9, 7),
                LocalDate.of(2026, 9, 21)
        );

        // then: 관리자는 세 상태를 모두 보고 실제 수업에는 취소를 빼고 변경 시각을 반영
        assertThat(adminOccurrences)
                .extracting(
                        AdminLessonOccurrence::lessonDate,
                        AdminLessonOccurrence::originalStartTime,
                        AdminLessonOccurrence::effectiveStartTime,
                        AdminLessonOccurrence::status
                )
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                LocalDate.of(2026, 9, 7),
                                LocalTime.of(17, 0),
                                null,
                                RecurringLessonOccurrence.Status.CANCELLED
                        ),
                        org.assertj.core.groups.Tuple.tuple(
                                LocalDate.of(2026, 9, 14),
                                LocalTime.of(17, 0),
                                LocalTime.of(18, 30),
                                RecurringLessonOccurrence.Status.TIME_CHANGED
                        ),
                        org.assertj.core.groups.Tuple.tuple(
                                LocalDate.of(2026, 9, 21),
                                LocalTime.of(17, 0),
                                LocalTime.of(17, 0),
                                RecurringLessonOccurrence.Status.NORMAL
                        )
                );
        assertThat(effectiveOccurrences)
                .extracting(LessonOccurrence::lessonDate, LessonOccurrence::startTime)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                LocalDate.of(2026, 9, 14),
                                LocalTime.of(18, 30)
                        ),
                        org.assertj.core.groups.Tuple.tuple(
                                LocalDate.of(2026, 9, 21),
                                LocalTime.of(17, 0)
                        )
                );
    }

    @Test
    void childOccurrencesExcludeCancellationAndUseChangedTime() {
        // given: 목요일 수업에 참여 중인 학생과 취소 회차 및 시간 변경 회차
        Child child = saveChild("예외 조회 학생");
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        RecurringLesson lesson = lessonRepository.findById(lessonId).orElseThrow();
        participationRepository.save(RecurringLessonParticipation.create(
                lesson,
                child.getId(),
                LocalDate.of(2026, 9, 1),
                null
        ));
        occurrenceService.cancel(lessonId, LocalDate.of(2026, 9, 10));
        occurrenceService.changeTime(
                lessonId,
                LocalDate.of(2026, 9, 17),
                LocalTime.of(19, 0)
        );

        // when: 취소일에서 시간 변경일까지 해당 학생의 실제 수업을 조회
        List<LessonOccurrence> occurrences = occurrenceService.findForChild(
                child.getId(),
                LocalDate.of(2026, 9, 10),
                LocalDate.of(2026, 9, 17)
        );

        // then: 취소 회차는 빠지고 남은 회차는 변경된 19시로 반환
        assertThat(occurrences)
                .singleElement()
                .extracting(LessonOccurrence::lessonDate, LessonOccurrence::startTime)
                .containsExactly(LocalDate.of(2026, 9, 17), LocalTime.of(19, 0));
    }

    @Test
    void restoreDeletesStoredOccurrenceWithoutAttendanceHistory() {
        // given: 정상 월요일 회차를 취소하여 저장한 예외 행
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        LocalDate lessonDate = LocalDate.of(2026, 9, 14);
        occurrenceService.cancel(lessonId, lessonDate);

        // when: 출석 이력이 없는 취소 회차를 원래 규칙으로 복원
        occurrenceService.restore(lessonId, lessonDate);

        // then: NORMAL 예외 행을 남기지 않고 계산된 원래 회차만 다시 노출
        assertThat(occurrenceRepository.count()).isZero();
        assertThat(occurrenceService.findAll(lessonDate, lessonDate))
                .singleElement()
                .extracting(LessonOccurrence::startTime)
                .isEqualTo(LocalTime.of(17, 0));
    }

    @Test
    void changingToOriginalStartTimeRestoresOccurrence() {
        // given: 18시로 시간이 변경된 원래 17시 월요일 회차
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        LocalDate lessonDate = LocalDate.of(2026, 9, 14);
        occurrenceService.changeTime(lessonId, lessonDate, LocalTime.of(18, 0));

        // when: 같은 회차의 변경 시각으로 원래 17시를 입력
        occurrenceService.changeTime(lessonId, lessonDate, LocalTime.of(17, 0));

        // then: 별도 restore 요청 없이 저장 예외를 삭제하고 원래 시각을 사용
        assertThat(occurrenceRepository.count()).isZero();
        assertThat(occurrenceService.findAll(lessonDate, lessonDate))
                .singleElement()
                .extracting(LessonOccurrence::startTime)
                .isEqualTo(LocalTime.of(17, 0));
    }

    @Test
    void occurrenceChangeRejectsDateOutsideRuleWeekdays() {
        // given: 월요일에만 열리는 반복수업과 범위 안의 화요일 날짜
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );

        // when: 실제 회차가 아닌 화요일을 취소하려고 요청
        // then: INVALID_OCCURRENCE로 거부하고 예외 행을 만들지 않음
        assertThatThrownBy(() -> occurrenceService.cancel(
                lessonId,
                LocalDate.of(2026, 9, 8)
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(INVALID_OCCURRENCE)
        );
        assertThat(occurrenceRepository.count()).isZero();
    }

    @Test
    void occurrenceTimeChangeRejectsSubMinutePrecision() {
        // given: 변경 가능한 월요일 회차와 초 단위가 포함된 시각
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );

        // when: 18시 00분 01초로 회차 시간을 변경하려고 요청
        // then: 분 단위 계약 위반으로 거부하고 예외 행을 만들지 않음
        assertThatThrownBy(() -> occurrenceService.changeTime(
                lessonId,
                LocalDate.of(2026, 9, 14),
                LocalTime.of(18, 0, 1)
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(INVALID_OCCURRENCE)
        );
        assertThat(occurrenceRepository.count()).isZero();
    }

    @Test
    void occurrenceTimeChangeAcceptsMinutePrecision() {
        // given: 변경 가능한 17시 월요일 회차
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        LocalDate lessonDate = LocalDate.of(2026, 9, 14);

        // when: 해당 회차 시간을 18시 15분으로 변경
        occurrenceService.changeTime(
                lessonId,
                lessonDate,
                LocalTime.of(18, 15)
        );

        // then: 1분 단위 변경 시각을 예외 회차에 그대로 저장하고 노출
        assertThat(occurrenceService.findAllIncludingExceptions(lessonDate, lessonDate))
                .singleElement()
                .satisfies(occurrence -> {
                    assertThat(occurrence.status())
                            .isEqualTo(RecurringLessonOccurrence.Status.TIME_CHANGED);
                    assertThat(occurrence.effectiveStartTime()).isEqualTo(LocalTime.of(18, 15));
                });
        assertThat(occurrenceRepository.count()).isOne();
    }

    @Test
    void endedLessonRejectsAllOccurrenceMutations() {
        // given: 9월 14일 회차까지 운영하고 종료된 월요일 수업과 저장된 시간 변경 예외
        LocalDate lessonDate = LocalDate.of(2026, 9, 14);
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                lessonDate
        );
        RecurringLesson lesson = lessonRepository.findByIdWithWeekdays(lessonId).orElseThrow();
        RecurringLessonOccurrence occurrence = RecurringLessonOccurrence.create(
                lesson,
                lessonDate
        );
        occurrence.changeStartTime(LocalTime.of(18, 0));
        occurrenceRepository.save(occurrence);

        // when: 종료된 수업의 회차를 휴강·시간 변경·원래 규칙 복원하려고 요청
        // then: 세 변경을 모두 ENDED_RULE로 거부하고 기존 예외 회차를 그대로 유지
        assertEndedRule(() -> occurrenceService.cancel(lessonId, lessonDate));
        assertEndedRule(() -> occurrenceService.changeTime(
                lessonId,
                lessonDate,
                LocalTime.of(19, 0)
        ));
        assertEndedRule(() -> occurrenceService.restore(lessonId, lessonDate));
        assertThat(occurrenceRepository.findAll())
                .singleElement()
                .satisfies(stored -> {
                    assertThat(stored.getStatus())
                            .isEqualTo(RecurringLessonOccurrence.Status.TIME_CHANGED);
                    assertThat(stored.getChangedStartTime()).isEqualTo(LocalTime.of(18, 0));
                });
    }

    @Test
    void concurrentOccurrenceChangesKeepOneRowPerLessonDate() throws Exception {
        // given: 같은 월요일 회차를 취소·시간변경하려는 두 동시 요청
        long lessonId = createLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 1),
                null
        );
        LocalDate lessonDate = LocalDate.of(2026, 9, 14);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        // when: 두 트랜잭션이 같은 수업·날짜 예외를 거의 동시에 변경
        Future<?> cancelRequest = executor.submit(() -> {
            start.await();
            occurrenceService.cancel(lessonId, lessonDate);
            return null;
        });
        Future<?> timeChangeRequest = executor.submit(() -> {
            start.await();
            occurrenceService.changeTime(lessonId, lessonDate, LocalTime.of(18, 0));
            return null;
        });
        start.countDown();
        try {
            cancelRequest.get();
            timeChangeRequest.get();
        } finally {
            executor.shutdownNow();
        }

        // then: 수업 잠금으로 요청이 직렬화되어 유일 제약에 맞는 행 하나만 유지
        assertThat(occurrenceRepository.findAll())
                .singleElement()
                .satisfies(occurrence -> {
                    assertThat(occurrence.getLessonDate()).isEqualTo(lessonDate);
                    assertThat(occurrence.getStatus()).isIn(
                            RecurringLessonOccurrence.Status.CANCELLED,
                            RecurringLessonOccurrence.Status.TIME_CHANGED
                    );
                });
    }

    @Test
    void closureExcludesActualLessonsButKeepsUnderlyingOccurrenceExceptions() {
        // given: 세 목요일 회차 중 첫날은 휴관, 둘째 날은 시간변경 후 휴관, 셋째 날은 휴강
        Child child = saveChild("휴관 조회 학생");
        long lessonId = createLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                LocalDate.of(2026, 9, 10),
                null
        );
        RecurringLesson lesson = lessonRepository.findById(lessonId).orElseThrow();
        participationRepository.save(RecurringLessonParticipation.create(
                lesson,
                child.getId(),
                LocalDate.of(2026, 9, 10),
                null
        ));
        LocalDate normalClosureDate = LocalDate.of(2026, 9, 10);
        LocalDate changedClosureDate = LocalDate.of(2026, 9, 17);
        LocalDate cancelledDate = LocalDate.of(2026, 9, 24);
        long normalClosureId = createCustomClosure(
                normalClosureDate,
                "정기 점검"
        );
        long changedClosureId = createCustomClosure(
                changedClosureDate,
                "수질 점검"
        );
        occurrenceService.changeTime(
                lessonId,
                changedClosureDate,
                LocalTime.of(18, 30)
        );
        occurrenceService.cancel(lessonId, cancelledDate);

        // when: 실제 전체·학생 수업과 관리자 원본을 조회하고 두 휴관일을 해제
        List<LessonOccurrence> closedAll = occurrenceService.findAll(
                normalClosureDate,
                cancelledDate
        );
        List<LessonOccurrence> closedForChild = occurrenceService.findForChild(
                child.getId(),
                normalClosureDate,
                cancelledDate
        );
        List<AdminLessonOccurrence> adminOccurrences = occurrenceService
                .findAllIncludingExceptions(normalClosureDate, cancelledDate);
        closureService.deactivateCustom(normalClosureId);
        closureService.deactivateCustom(changedClosureId);
        List<LessonOccurrence> reopened = occurrenceService.findForChild(
                child.getId(),
                normalClosureDate,
                cancelledDate
        );

        // then: 휴관 중 실제 수업은 없고 해제 후 정상·변경 시각만 복원하며 휴강은 유지
        assertThat(closedAll).isEmpty();
        assertThat(closedForChild).isEmpty();
        assertThat(adminOccurrences)
                .extracting(
                        AdminLessonOccurrence::lessonDate,
                        AdminLessonOccurrence::status,
                        AdminLessonOccurrence::effectiveStartTime
                )
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                normalClosureDate,
                                RecurringLessonOccurrence.Status.NORMAL,
                                LocalTime.of(17, 0)
                        ),
                        org.assertj.core.groups.Tuple.tuple(
                                changedClosureDate,
                                RecurringLessonOccurrence.Status.TIME_CHANGED,
                                LocalTime.of(18, 30)
                        ),
                        org.assertj.core.groups.Tuple.tuple(
                                cancelledDate,
                                RecurringLessonOccurrence.Status.CANCELLED,
                                null
                        )
                );
        assertThat(reopened)
                .extracting(LessonOccurrence::lessonDate, LessonOccurrence::startTime)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                normalClosureDate,
                                LocalTime.of(17, 0)
                        ),
                        org.assertj.core.groups.Tuple.tuple(
                                changedClosureDate,
                                LocalTime.of(18, 30)
                        )
                );
        assertThat(occurrenceRepository.count()).isEqualTo(2);
    }

    @Test
    void sundayLessonRemainsVisibleWithoutAnExplicitClosure() {
        // given: 과거부터 일요일에 열리며 해당 날짜에 공식·자체 휴관이 없는 반복수업
        LocalDate sunday = LocalDate.of(2026, 9, 13);
        long lessonId = createLesson(
                Set.of(DayOfWeek.SUNDAY),
                LocalTime.of(10, 0),
                LocalDate.of(2026, 9, 1),
                null
        );

        // when: 일요일 하루의 실제 수업을 조회
        List<LessonOccurrence> occurrences = occurrenceService.findAll(sunday, sunday);

        // then: 일요일이라는 이유만으로 제외하지 않고 계산된 수업을 그대로 반환
        assertThat(occurrences)
                .singleElement()
                .satisfies(occurrence -> {
                    assertThat(occurrence.lessonId()).isEqualTo(lessonId);
                    assertThat(occurrence.lessonDate()).isEqualTo(sunday);
                    assertThat(occurrence.startTime()).isEqualTo(LocalTime.of(10, 0));
                });
    }

    private long createCustomClosure(LocalDate date, String name) {
        closureService.createCustom(List.of(date), name);
        return closureService.findActiveOn(date).stream()
                .filter(closure -> closure.source() == FacilityClosure.Source.CUSTOM)
                .findFirst()
                .orElseThrow()
                .id();
    }

    private long createLesson(
            Set<DayOfWeek> weekdays,
            LocalTime startTime,
            LocalDate startDate,
            LocalDate endDate
    ) {
        RecurringLesson lesson = RecurringLesson.create(startDate, startTime, weekdays);
        if (endDate != null) {
            lesson.closeOn(endDate);
        }
        return lessonRepository.save(lesson).getId();
    }

    private void assertEndedRule(Runnable mutation) {
        assertThatThrownBy(mutation::run)
                .isInstanceOfSatisfying(
                        ScheduleValidationException.class,
                        exception -> assertThat(exception.getReason()).isEqualTo(ENDED_RULE)
                );
    }

    private Child saveChild(String name) {
        AppUser parent = appUserRepository.save(
                AppUser.createInvitedParent(name + " 학부모", null, null)
        );
        return childRepository.save(Child.create(parent, name));
    }
}
