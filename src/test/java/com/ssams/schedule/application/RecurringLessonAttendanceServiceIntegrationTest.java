package com.ssams.schedule.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonAttendance;
import com.ssams.schedule.domain.RecurringLessonOccurrence;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.FacilityClosureRepository;
import com.ssams.schedule.repository.RecurringLessonAttendanceRepository;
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
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.ssams.schedule.application.AttendanceState.ABSENT;
import static com.ssams.schedule.application.AttendanceState.PRESENT;
import static com.ssams.schedule.application.AttendanceState.UNRECORDED;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.ATTENDANCE_FUTURE_DATE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.ATTENDANCE_NOT_AVAILABLE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.ATTENDANCE_ROSTER_MISMATCH;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.ATTENDANCE_STALE;
import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_ATTENDANCE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({
        TestcontainersConfiguration.class,
        RecurringLessonAttendanceServiceIntegrationTest.FixedClockConfiguration.class
})
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class RecurringLessonAttendanceServiceIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 10);

    @Autowired
    RecurringLessonAttendanceService attendanceService;

    @Autowired
    RecurringLessonOccurrenceService occurrenceService;

    @Autowired
    FacilityClosureService closureService;

    @Autowired
    RecurringLessonRepository lessonRepository;

    @Autowired
    RecurringLessonParticipationRepository participationRepository;

    @Autowired
    RecurringLessonOccurrenceRepository occurrenceRepository;

    @Autowired
    RecurringLessonAttendanceRepository attendanceRepository;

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
    void openingThirtyStudentRegisterKeepsEveryStudentUnrecordedWithoutDatabaseWrites() {
        // given: 오늘 열리는 수업과 오늘 참여기간에 포함된 학생 30명
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        for (int index = 1; index <= 30; index++) {
            Child child = saveChild("학생 " + String.format("%02d", index));
            enroll(lesson, child, TODAY.minusDays(7), null);
        }

        // when: 첫 출석 저장 전 오늘 수업의 출석부를 조회
        RecurringLessonAttendanceService.AttendanceRegister register = attendanceService
                .findRegister(lesson.getId(), TODAY);

        // then: 30명 모두 미입력으로 보이며 실제 회차와 출석 행은 만들지 않음
        assertThat(register.attendanceRevision()).isZero();
        assertThat(register.students()).hasSize(30)
                .allMatch(student -> student.state() == UNRECORDED);
        assertThat(occurrenceRepository.count()).isZero();
        assertThat(attendanceRepository.count()).isZero();
    }

    @Test
    void savingAnEmptyRosterAsUnrecordedDoesNotCreateSparseRows() {
        // given: 오늘 열리지만 참여 학생이 한 명도 없는 계산 수업과 빈 전체 명단
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));

        // when: revision 0에서 빈 출석부를 그대로 저장
        attendanceService.save(
                lesson.getId(),
                TODAY,
                0L,
                new RecurringLessonAttendanceCommand(List.of())
        );

        // then: 유효한 빈 전체 명단을 허용하되 NORMAL 회차와 출석 행은 생성하지 않음
        assertThat(occurrenceRepository.count()).isZero();
        assertThat(attendanceRepository.count()).isZero();
    }

    @Test
    void firstBatchSaveCreatesOneNormalOccurrenceAndOnlyStoredAttendanceStates() {
        // given: 오늘 참여하는 두 학생이 모두 미입력인 계산 수업
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        Child presentChild = saveChild("출석 학생");
        Child absentChild = saveChild("결석 학생");
        enroll(lesson, presentChild, TODAY, null);
        enroll(lesson, absentChild, TODAY.minusDays(1), TODAY);

        // when: 한 학생은 출석, 다른 학생은 결석으로 첫 일괄 저장
        attendanceService.save(
                lesson.getId(),
                TODAY,
                0L,
                command(entry(presentChild, PRESENT), entry(absentChild, ABSENT))
        );

        // then: NORMAL 실제 회차 하나와 자녀별 PRESENT·ABSENT 한 행만 저장하고 revision을 증가
        RecurringLessonOccurrence occurrence = occurrenceRepository.findAll().getFirst();
        assertThat(occurrence.getStatus()).isEqualTo(RecurringLessonOccurrence.Status.NORMAL);
        assertThat(occurrence.getAttendanceRevision()).isEqualTo(1);
        assertThat(attendanceRepository.findAll())
                .extracting(
                        RecurringLessonAttendance::getChildId,
                        RecurringLessonAttendance::getStatus
                )
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(
                                presentChild.getId(),
                                RecurringLessonAttendance.Status.PRESENT
                        ),
                        org.assertj.core.groups.Tuple.tuple(
                                absentChild.getId(),
                                RecurringLessonAttendance.Status.ABSENT
                        )
                );
    }

    @Test
    void staleFullRosterSaveIsRejectedWithoutOverwritingNewerAttendance() {
        // given: revision 1에서 출석으로 저장된 학생과 revision 0인 오래된 화면
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        Child child = saveChild("동시 수정 학생");
        enroll(lesson, child, TODAY, null);
        attendanceService.save(lesson.getId(), TODAY, 0L, command(entry(child, PRESENT)));

        // when: 오래된 화면이 같은 학생을 결석으로 일괄 저장
        // then: stale revision으로 거부하고 최신 출석과 revision을 그대로 보존
        assertThatThrownBy(() -> attendanceService.save(
                lesson.getId(),
                TODAY,
                0L,
                command(entry(child, ABSENT))
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(ATTENDANCE_STALE)
        );
        assertThat(attendanceRepository.findAll())
                .singleElement()
                .extracting(RecurringLessonAttendance::getStatus)
                .isEqualTo(RecurringLessonAttendance.Status.PRESENT);
        assertThat(occurrenceRepository.findAll().getFirst().getAttendanceRevision()).isEqualTo(1);
    }

    @Test
    void clearingAllAttendanceKeepsRevisionTombstoneAndRejectsInitialFormReplay() {
        // given: revision 0 화면을 연 뒤 NORMAL 회차에 출석과 결석으로 저장된 두 학생
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        Child first = saveChild("첫 학생");
        Child second = saveChild("둘째 학생");
        enroll(lesson, first, TODAY, null);
        enroll(lesson, second, TODAY, null);
        attendanceService.save(
                lesson.getId(),
                TODAY,
                0L,
                command(entry(first, PRESENT), entry(second, ABSENT))
        );

        // when: 일부 상태를 수정한 뒤 최신 revision에서 모두 미입력으로 되돌림
        attendanceService.save(
                lesson.getId(),
                TODAY,
                1L,
                command(entry(first, ABSENT), entry(second, UNRECORDED))
        );
        attendanceService.save(
                lesson.getId(),
                TODAY,
                2L,
                command(entry(first, UNRECORDED), entry(second, UNRECORDED))
        );

        // then: 출석 행은 제거하되 revision 3 tombstone을 보존하고 최초 revision 0 재제출을 거부
        assertThat(attendanceRepository.count()).isZero();
        assertThat(occurrenceRepository.findAll())
                .singleElement()
                .satisfies(occurrence -> {
                    assertThat(occurrence.getStatus())
                            .isEqualTo(RecurringLessonOccurrence.Status.NORMAL);
                    assertThat(occurrence.getAttendanceRevision()).isEqualTo(3);
                });
        assertThatThrownBy(() -> attendanceService.save(
                lesson.getId(),
                TODAY,
                0L,
                command(entry(first, PRESENT), entry(second, UNRECORDED))
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(ATTENDANCE_STALE)
        );
        assertThat(attendanceRepository.count()).isZero();
        assertThat(occurrenceRepository.findAll().getFirst().getAttendanceRevision()).isEqualTo(3);
    }

    @Test
    void todaySummaryCountsStoredAndUnrecordedStudentsWithoutExtraRows() {
        // given: 오늘 한 수업에 출석·결석·미입력 학생이 각각 한 명씩 있는 명단
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        Child present = saveChild("요약 출석 학생");
        Child absent = saveChild("요약 결석 학생");
        Child unrecorded = saveChild("요약 미입력 학생");
        enroll(lesson, present, TODAY, null);
        enroll(lesson, absent, TODAY, null);
        enroll(lesson, unrecorded, TODAY, null);
        attendanceService.save(
                lesson.getId(),
                TODAY,
                0L,
                command(
                        entry(present, PRESENT),
                        entry(absent, ABSENT),
                        entry(unrecorded, UNRECORDED)
                )
        );

        // when: KST 오늘의 출석 요약을 조회
        RecurringLessonAttendanceService.AttendanceDay today = attendanceService.findToday();

        // then: 세 화면 상태를 정확히 집계하고 미입력 학생의 DB 행은 생성하지 않음
        assertThat(today.date()).isEqualTo(TODAY);
        assertThat(today.lessons())
                .singleElement()
                .satisfies(summary -> {
                    assertThat(summary.lessonId()).isEqualTo(lesson.getId());
                    assertThat(summary.totalCount()).isEqualTo(3);
                    assertThat(summary.presentCount()).isEqualTo(1);
                    assertThat(summary.absentCount()).isEqualTo(1);
                    assertThat(summary.unrecordedCount()).isEqualTo(1);
                });
        assertThat(attendanceRepository.count()).isEqualTo(2);
    }

    @Test
    void clearingAttendanceKeepsTimeChangedOccurrenceAndItsEffectiveTime() {
        // given: 시작 시각이 변경된 오늘 회차에 학생 한 명의 출석을 저장
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        Child child = saveChild("시간 변경 학생");
        enroll(lesson, child, TODAY, null);
        occurrenceService.changeTime(lesson.getId(), TODAY, LocalTime.of(18, 30));
        attendanceService.save(lesson.getId(), TODAY, 0L, command(entry(child, PRESENT)));

        // when: 출석을 최신 revision에서 미입력으로 되돌림
        attendanceService.save(
                lesson.getId(),
                TODAY,
                1L,
                command(entry(child, UNRECORDED))
        );

        // then: 출석 행은 지우되 TIME_CHANGED 회차와 실제 18시 30분은 보존
        assertThat(attendanceRepository.count()).isZero();
        assertThat(occurrenceRepository.findAll())
                .singleElement()
                .satisfies(occurrence -> {
                    assertThat(occurrence.getStatus())
                            .isEqualTo(RecurringLessonOccurrence.Status.TIME_CHANGED);
                    assertThat(occurrence.getAttendanceRevision()).isEqualTo(2);
                });
        assertThat(attendanceService.findRegister(lesson.getId(), TODAY))
                .satisfies(register -> {
                    assertThat(register.effectiveStartTime()).isEqualTo(LocalTime.of(18, 30));
                    assertThat(register.students().getFirst().state()).isEqualTo(UNRECORDED);
                });
    }

    @Test
    void registerUsesInclusiveParticipationPeriodEvenForInactiveChild() {
        // given: 오늘이 수강 종료일이며 현재 INACTIVE인 학생과 어제 종료·내일 시작 학생
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        Child included = saveChild("포함 학생");
        included.changeBasicInformation(
                included.getName(),
                ChildStatus.INACTIVE,
                SwimLevel.UNASSESSED
        );
        childRepository.save(included);
        Child ended = saveChild("종료 학생");
        Child planned = saveChild("예정 학생");
        enroll(lesson, included, TODAY.minusDays(7), TODAY);
        enroll(lesson, ended, TODAY.minusDays(7), TODAY.minusDays(1));
        enroll(lesson, planned, TODAY.plusDays(1), null);

        // when: 오늘 회차의 출석 명단을 조회
        RecurringLessonAttendanceService.AttendanceRegister register = attendanceService
                .findRegister(lesson.getId(), TODAY);

        // then: 상태와 무관하게 오늘 참여기간에 포함된 학생만 명단에 표시
        assertThat(register.students())
                .singleElement()
                .satisfies(student -> {
                    assertThat(student.childId()).isEqualTo(included.getId());
                    assertThat(student.childName()).isEqualTo("포함 학생");
                });
    }

    @Test
    void saveRejectsAnyRosterOmissionAndLeavesTheWholeBatchUnstored() {
        // given: 오늘 출석 대상인 두 학생과 둘 중 한 명만 포함한 요청
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        Child included = saveChild("포함 요청 학생");
        Child omitted = saveChild("누락 요청 학생");
        enroll(lesson, included, TODAY, null);
        enroll(lesson, omitted, TODAY, null);

        // when: 전체 명단에서 한 학생을 누락한 일괄 저장을 요청
        // then: roster mismatch로 전건 거부하고 회차와 출석 행을 만들지 않음
        assertThatThrownBy(() -> attendanceService.save(
                lesson.getId(),
                TODAY,
                0L,
                command(entry(included, PRESENT))
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason())
                        .isEqualTo(ATTENDANCE_ROSTER_MISMATCH)
        );
        assertThat(occurrenceRepository.count()).isZero();
        assertThat(attendanceRepository.count()).isZero();
    }

    @Test
    void saveRejectsDuplicateStudentEntriesBeforeCreatingAnOccurrence() {
        // given: 오늘 출석 대상 학생을 두 번 넣은 변조된 전체 명단 요청
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        Child child = saveChild("중복 요청 학생");
        enroll(lesson, child, TODAY, null);

        // when: 같은 학생의 출석과 결석을 동시에 저장하도록 요청
        // then: 잘못된 입력으로 거부하고 희소 회차나 출석 행을 만들지 않음
        assertThatThrownBy(() -> attendanceService.save(
                lesson.getId(),
                TODAY,
                0L,
                command(entry(child, PRESENT), entry(child, ABSENT))
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(INVALID_ATTENDANCE)
        );
        assertThat(occurrenceRepository.count()).isZero();
        assertThat(attendanceRepository.count()).isZero();
    }

    @Test
    void futureAttendanceIsRejectedUsingKoreanBusinessDate() {
        // given: KST 오늘 다음 날에도 반복되는 수업과 참여 학생
        RecurringLesson lesson = saveLesson(
                Set.of(DayOfWeek.THURSDAY, DayOfWeek.FRIDAY),
                LocalTime.of(17, 0)
        );
        Child child = saveChild("미래 출석 학생");
        enroll(lesson, child, TODAY, null);

        // when: 내일 회차의 출석을 저장
        // then: 미래 날짜로 거부하고 실제 회차와 출석 행을 생성하지 않음
        assertThatThrownBy(() -> attendanceService.save(
                lesson.getId(),
                TODAY.plusDays(1),
                0L,
                command(entry(child, PRESENT))
        )).isInstanceOfSatisfying(
                ScheduleValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(ATTENDANCE_FUTURE_DATE)
        );
        assertThat(occurrenceRepository.count()).isZero();
        assertThat(attendanceRepository.count()).isZero();
    }

    @Test
    void cancelledAndClosureDatesCannotStoreAttendance() {
        // given: 동일 수업의 지난 휴강일과 오늘 휴관일에 포함되는 참여 학생
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        Child child = saveChild("비운영일 학생");
        enroll(lesson, child, TODAY.minusWeeks(1), null);
        LocalDate cancelledDate = TODAY.minusWeeks(1);
        occurrenceService.cancel(lesson.getId(), cancelledDate);
        closureService.createCustom(TODAY, "시설 점검");

        // when: 휴강 회차와 휴관일 회차에 각각 출석 저장을 요청
        // then: 두 요청 모두 출석 불가로 거부하고 출석 행을 만들지 않음
        assertUnavailable(() -> attendanceService.save(
                lesson.getId(),
                cancelledDate,
                0L,
                command(entry(child, PRESENT))
        ));
        assertUnavailable(() -> attendanceService.save(
                lesson.getId(),
                TODAY,
                0L,
                command(entry(child, PRESENT))
        ));
        assertThat(attendanceRepository.count()).isZero();
    }

    @Test
    void childRangeLookupReturnsOnlyThatChildsStoredAttendance() {
        // given: 같은 오늘 회차에서 서로 다른 상태로 저장된 두 학생
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        Child selected = saveChild("조회 학생");
        Child other = saveChild("다른 학생");
        enroll(lesson, selected, TODAY, null);
        enroll(lesson, other, TODAY, null);
        attendanceService.save(
                lesson.getId(),
                TODAY,
                0L,
                command(entry(selected, PRESENT), entry(other, ABSENT))
        );

        // when: 선택 학생의 오늘 날짜 범위 출석만 조회
        Map<RecurringLessonAttendanceService.LessonDateKey, AttendanceState> result =
                attendanceService.findForChild(selected.getId(), TODAY, TODAY);

        // then: 선택 학생의 PRESENT 한 건만 수업 자연키에 연결해 반환
        assertThat(result).containsExactly(Map.entry(
                new RecurringLessonAttendanceService.LessonDateKey(lesson.getId(), TODAY),
                PRESENT
        ));
    }

    @Test
    void concurrentFirstSavesCreateOneOccurrenceAndRejectOneStaleRoster() throws Exception {
        // given: 동일한 최초 출석부 revision 0을 서로 다르게 저장하려는 두 요청
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        Child child = saveChild("동시 출석 학생");
        enroll(lesson, child, TODAY, null);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        // when: 출석 요청과 결석 요청을 동시에 실행
        Future<Integer> first = executor.submit(
                () -> saveAfterSignal(start, lesson.getId(), child, PRESENT)
        );
        Future<Integer> second = executor.submit(
                () -> saveAfterSignal(start, lesson.getId(), child, ABSENT)
        );
        start.countDown();
        List<Integer> results;
        try {
            results = List.of(
                    first.get(10, TimeUnit.SECONDS),
                    second.get(10, TimeUnit.SECONDS)
            );
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        // then: 수업 잠금과 revision 검증으로 하나만 성공하며 회차·출석도 하나만 저장
        assertThat(results).containsExactlyInAnyOrder(1, 0);
        assertThat(occurrenceRepository.count()).isEqualTo(1);
        assertThat(attendanceRepository.count()).isEqualTo(1);
        assertThat(occurrenceRepository.findAll().getFirst().getAttendanceRevision()).isEqualTo(1);
    }

    @Test
    void concurrentCancellationAndFirstAttendanceNeverLeaveCancelledAttendance() throws Exception {
        // given: 오늘 계산 수업에 출석 저장과 휴강 변경을 동시에 요청할 참여 학생
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        Child child = saveChild("휴강 경쟁 학생");
        enroll(lesson, child, TODAY, null);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        // when: 첫 PRESENT 저장과 같은 회차 CANCELLED 변경을 동시에 실행
        Future<Boolean> saveRequest = executor.submit(() -> {
            start.await();
            try {
                attendanceService.save(
                        lesson.getId(),
                        TODAY,
                        0L,
                        command(entry(child, PRESENT))
                );
                return true;
            } catch (ScheduleValidationException exception) {
                assertThat(exception.getReason()).isEqualTo(ATTENDANCE_NOT_AVAILABLE);
                return false;
            }
        });
        Future<Boolean> cancelRequest = executor.submit(() -> {
            start.await();
            try {
                occurrenceService.cancel(lesson.getId(), TODAY);
                return true;
            } catch (ScheduleValidationException exception) {
                assertThat(exception.getReason())
                        .isEqualTo(ScheduleValidationException.Reason.ATTENDANCE_EXISTS);
                return false;
            }
        });
        start.countDown();
        List<Boolean> results;
        try {
            results = List.of(
                    saveRequest.get(10, TimeUnit.SECONDS),
                    cancelRequest.get(10, TimeUnit.SECONDS)
            );
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        // then: 수업 잠금으로 하나만 성공하고 CANCELLED 회차와 출석 행은 절대 공존하지 않음
        assertThat(results).containsExactlyInAnyOrder(true, false);
        RecurringLessonOccurrence occurrence = occurrenceRepository.findAll().getFirst();
        boolean cancelled = occurrence.getStatus() == RecurringLessonOccurrence.Status.CANCELLED;
        assertThat(cancelled && attendanceRepository.count() > 0).isFalse();
        assertThat(attendanceRepository.count()).isIn(0L, 1L);
    }

    private int saveAfterSignal(
            CountDownLatch start,
            long lessonId,
            Child child,
            AttendanceState state
    ) throws InterruptedException {
        start.await();
        try {
            attendanceService.save(lessonId, TODAY, 0L, command(entry(child, state)));
            return 1;
        } catch (ScheduleValidationException exception) {
            assertThat(exception.getReason()).isEqualTo(ATTENDANCE_STALE);
            return 0;
        }
    }

    private void assertUnavailable(Runnable request) {
        assertThatThrownBy(request::run)
                .isInstanceOfSatisfying(
                        ScheduleValidationException.class,
                        exception -> assertThat(exception.getReason())
                                .isEqualTo(ATTENDANCE_NOT_AVAILABLE)
                );
    }

    private RecurringLesson saveLesson(DayOfWeek weekday, LocalTime startTime) {
        return saveLesson(Set.of(weekday), startTime);
    }

    private RecurringLesson saveLesson(Set<DayOfWeek> weekdays, LocalTime startTime) {
        return lessonRepository.save(RecurringLesson.create(
                TODAY.minusMonths(1),
                startTime,
                weekdays
        ));
    }

    private Child saveChild(String name) {
        AppUser parent = appUserRepository.save(
                AppUser.createInvitedParent(name + " 학부모", null, null)
        );
        return childRepository.save(Child.create(parent, name));
    }

    private void enroll(
            RecurringLesson lesson,
            Child child,
            LocalDate startDate,
            LocalDate endDate
    ) {
        participationRepository.save(RecurringLessonParticipation.create(
                lesson,
                child.getId(),
                startDate,
                endDate
        ));
    }

    private static RecurringLessonAttendanceCommand command(
            RecurringLessonAttendanceCommand.Entry... entries
    ) {
        return new RecurringLessonAttendanceCommand(List.of(entries));
    }

    private static RecurringLessonAttendanceCommand.Entry entry(
            Child child,
            AttendanceState state
    ) {
        return new RecurringLessonAttendanceCommand.Entry(child.getId(), state);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedAttendanceClock() {
            return Clock.fixed(Instant.parse("2026-09-09T15:30:00Z"), ZoneOffset.UTC);
        }
    }
}
