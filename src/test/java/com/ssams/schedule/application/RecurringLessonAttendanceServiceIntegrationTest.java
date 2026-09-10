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
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.JdbcSettings;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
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
import java.util.ArrayList;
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
import static com.ssams.schedule.domain.HolidaySyncState.FailureCode.CONFIG_MISSING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({
        TestcontainersConfiguration.class,
        RecurringLessonAttendanceServiceIntegrationTest.FixedClockConfiguration.class
})
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        // 출석 검증은 개발 PC의 실제 API 키와 공휴일 시작 동기화에 의존하지 않는다.
        "ssams.schedule.official-holiday.service-key="
})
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

    @Autowired
    EntityManagerFactory entityManagerFactory;

    @Autowired
    OfficialHolidaySyncService holidaySyncService;

    @Autowired
    StatementCounter statementCounter;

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
        jdbcTemplate.update("DELETE FROM holiday_sync_state");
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
    void pastDayUsesHistoricalRosterAndAttendanceWithoutDatabaseWrites() {
        // given: 지난 수업일과 오늘의 참여 명단 및 출석 상태가 서로 다른 정규수업
        LocalDate selectedDate = TODAY.minusWeeks(1);
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        Child continuing = saveChild("계속 참여 학생");
        Child ended = saveChild("지난 수업일 종료 학생");
        Child unrecorded = saveChild("지난 수업 미입력 학생");
        Child newcomer = saveChild("오늘 시작 학생");
        enroll(lesson, continuing, selectedDate, null);
        enroll(lesson, ended, selectedDate, selectedDate);
        enroll(lesson, unrecorded, selectedDate, selectedDate);
        enroll(lesson, newcomer, TODAY, null);
        attendanceService.save(lesson.getId(), selectedDate, 0L, command(
                entry(continuing, PRESENT), entry(ended, ABSENT), entry(unrecorded, UNRECORDED)
        ));
        attendanceService.save(lesson.getId(), TODAY, 0L, command(
                entry(continuing, ABSENT), entry(newcomer, PRESENT)
        ));

        // when: 오늘과 다른 지난 수업일의 출석 요약을 조회
        RecurringLessonAttendanceService.AttendanceDay result;
        List<String> statements;
        statementCounter.start();
        try {
            result = attendanceService.findDay(selectedDate);
        } finally {
            statements = statementCounter.stop();
        }

        // then: 선택한 날짜의 참여기간과 저장 출석만 집계하고 DB를 변경하지 않음
        assertThat(result.date()).isEqualTo(selectedDate);
        assertThat(result.lessons()).containsExactly(
                new RecurringLessonAttendanceService.LessonSummary(
                        lesson.getId(), selectedDate, LocalTime.of(17, 0), 1, 3, 1, 1, 1)
        );
        assertThat(statements).isNotEmpty()
                .allSatisfy(sql -> assertThat(sql.stripLeading()).startsWithIgnoringCase("select "));
        assertThat(occurrenceRepository.count()).isEqualTo(2);
        assertThat(attendanceRepository.count()).isEqualTo(4);
    }

    @Test
    void pastDayIncludesEndedLessonsAtChangedTimeAndExcludesCancelledLessons() {
        // given: 지난 수업일에 시간이 변경된 종료 수업과 해당 날짜가 휴강인 수업
        LocalDate selectedDate = TODAY.minusWeeks(1);
        RecurringLesson ended = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        RecurringLesson cancelled = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(18, 0));
        occurrenceService.changeTime(ended.getId(), selectedDate, LocalTime.of(16, 0));
        occurrenceService.cancel(cancelled.getId(), selectedDate);
        ended.closeOn(selectedDate);
        lessonRepository.save(ended);

        // when: 오늘은 종료되었지만 선택한 날짜에는 운영했던 수업의 출석 요약을 조회
        RecurringLessonAttendanceService.AttendanceDay result = attendanceService.findDay(selectedDate);

        // then: 운영기간 마지막 날의 변경 시각을 표시하고 휴강 수업을 제외
        assertThat(result.date()).isEqualTo(selectedDate);
        assertThat(result.lessons()).containsExactly(
                new RecurringLessonAttendanceService.LessonSummary(
                        ended.getId(), selectedDate, LocalTime.of(16, 0), 0, 0, 0, 0, 0)
        );
        assertThat(attendanceRepository.count()).isZero();
    }

    @Test
    void pastFacilityClosureDayReturnsEmptySummaryWithoutCreatingAttendance() {
        // given: 지난 정규수업일에 참여 학생이 있지만 시설 휴관이 지정된 상태
        LocalDate selectedDate = TODAY.minusWeeks(1);
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        enroll(lesson, saveChild("지난 휴관일 학생"), selectedDate, null);
        closureService.createCustom(List.of(selectedDate), "시설 점검");

        // when: 오늘이 아닌 지난 시설 휴관일의 출석 요약을 조회
        RecurringLessonAttendanceService.AttendanceDay result = attendanceService.findDay(selectedDate);

        // then: 선택한 날짜의 빈 목록을 반환하고 회차나 출석 행을 생성하지 않음
        assertThat(result.date()).isEqualTo(selectedDate);
        assertThat(result.lessons()).isEmpty();
        assertThat(occurrenceRepository.count()).isZero();
        assertThat(attendanceRepository.count()).isZero();
    }

    @Test
    void futureDayShowsScheduledRosterWithoutCreatingAttendance() {
        // given: 다음 주 수업일부터 참여하는 학생이 있는 정규수업
        LocalDate selectedDate = TODAY.plusWeeks(1);
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        enroll(lesson, saveChild("다음 주 시작 학생"), selectedDate, null);

        // when: 미래 수업일의 출석 요약을 조회
        RecurringLessonAttendanceService.AttendanceDay result = attendanceService.findDay(selectedDate);

        // then: 예정된 명단을 미입력 상태로 조회할 수 있고 회차나 출석을 미리 생성하지 않음
        assertThat(result.date()).isEqualTo(selectedDate);
        assertThat(result.lessons()).containsExactly(
                new RecurringLessonAttendanceService.LessonSummary(
                        lesson.getId(), selectedDate, LocalTime.of(17, 0), 0, 1, 0, 0, 1)
        );
        assertThat(occurrenceRepository.count()).isZero();
        assertThat(attendanceRepository.count()).isZero();
    }

    @ParameterizedTest(name = "지원하지 않는 출석 날짜 {0}는 조회를 거부한다")
    @NullSource
    @ValueSource(strings = {"0999-12-31", "+10000-01-01"})
    void daySummaryRejectsMissingOrUnsupportedDate(LocalDate date) {
        // given: 날짜가 없거나 기존 출석부의 지원 연도인 1000~9999년 범위를 벗어난 값

        // when: 지원하지 않는 날짜로 일별 출석 요약 조회를 요청
        // then: 잘못된 출석 요청으로 거부하고 회차나 출석 행을 생성하지 않음
        assertThatThrownBy(() -> attendanceService.findDay(date))
                .isInstanceOfSatisfying(ScheduleValidationException.class,
                        exception -> assertThat(exception.getReason()).isEqualTo(INVALID_ATTENDANCE));
        assertThat(occurrenceRepository.count()).isZero();
        assertThat(attendanceRepository.count()).isZero();
    }

    @Test
    void todaySummaryQueryCountStaysBoundedAsLessonsAndStudentsGrow() {
        // given: 오늘 한 수업에 출석·결석·미입력 학생이 각각 한 명씩 등록된 상태
        saveSummaryLesson(0);

        // when: 각 출석 조회 호출의 SQL만 측정하며 수업과 학생을 각각 10배 늘려 다시 조회
        RecurringLessonAttendanceService.AttendanceDay single;
        List<String> singleStatements;
        statementCounter.start();
        try {
            single = attendanceService.findToday();
        } finally {
            singleStatements = statementCounter.stop();
        }
        for (int index = 1; index < 10; index++) {
            saveSummaryLesson(index);
        }
        RecurringLessonAttendanceService.AttendanceDay expanded;
        List<String> expandedStatements;
        statementCounter.start();
        try {
            expanded = attendanceService.findToday();
        } finally {
            expandedStatements = statementCounter.stop();
        }

        // then: 수업·명단·저장 출석이 늘어도 SQL은 같은 상한 안에 있고 집계 외 쓰기는 없음
        assertThat(single.lessons()).hasSize(1);
        assertThat(expanded.date()).isEqualTo(TODAY);
        assertThat(expanded.lessons()).hasSize(10).allSatisfy(summary -> {
            assertThat(summary.totalCount()).isEqualTo(3);
            assertThat(summary.presentCount()).isEqualTo(1);
            assertThat(summary.absentCount()).isEqualTo(1);
            assertThat(summary.unrecordedCount()).isEqualTo(1);
            assertThat(summary.attendanceRevision()).isEqualTo(1);
        });
        assertThat(singleStatements).hasSizeBetween(1, 7)
                .allSatisfy(sql -> assertThat(sql.stripLeading()).startsWithIgnoringCase("select "));
        assertThat(expandedStatements).hasSameSizeAs(singleStatements)
                .allSatisfy(sql -> assertThat(sql.stripLeading()).startsWithIgnoringCase("select "));
    }

    @Test
    void todaySummaryMeasurementExcludesBackgroundHolidayQueriesAndWrites() throws Exception {
        // given: 정상 출석 요약과 HTTP 호출 전에 설정 누락으로 실패할 공휴일 동기화
        saveSummaryLesson(0);
        RecurringLessonAttendanceService.AttendanceDay baseline;
        List<String> baselineStatements;
        statementCounter.start();
        try {
            baseline = attendanceService.findToday();
        } finally {
            baselineStatements = statementCounter.stop();
        }
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        RecurringLessonAttendanceService.AttendanceDay actual;
        OfficialHolidaySyncService.SyncResult holidayResult;
        List<String> attendanceStatements;
        long totalStatements;

        // when: 측정 구간 안에 다른 스레드의 실제 동기화 시도·실패 저장을 완료하고 출석을 조회
        statementCounter.start();
        try {
            holidayResult = executor.submit(() -> holidaySyncService.syncYear(TODAY.getYear()))
                    .get(10, TimeUnit.SECONDS);
            actual = attendanceService.findToday();
            totalStatements = statistics.getPrepareStatementCount();
        } finally {
            attendanceStatements = statementCounter.stop();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        // then: 전역 통계에는 공휴일 조회·INSERT·UPDATE가 섞이지만 출석 SQL·집계는 기준과 같고 읽기뿐임
        assertThat(holidayResult.successful()).isFalse();
        assertThat(holidayResult.failureCode()).isEqualTo(CONFIG_MISSING);
        assertThat(actual).isEqualTo(baseline);
        assertThat(baselineStatements).hasSizeBetween(1, 7);
        assertThat(attendanceStatements).hasSameSizeAs(baselineStatements)
                .allSatisfy(sql -> assertThat(sql.stripLeading()).startsWithIgnoringCase("select "));
        assertThat(totalStatements).isGreaterThan(attendanceStatements.size());
        assertThat(statistics.getEntityInsertCount()).isPositive();
        assertThat(statistics.getEntityUpdateCount()).isPositive();
    }

    @Test
    void todaySummaryPreservesEffectiveTimePeriodsAndEmptyRostersAcrossLessons() {
        // given: 빈 수업·계산 수업·시간 변경 후 출석을 비운 수업·휴강 수업과 참여 경계 학생
        RecurringLesson empty = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(9, 0));
        RecurringLesson calculated = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(10, 0));
        RecurringLesson changed = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(8, 0));
        RecurringLesson cancelled = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(12, 0));
        saveLesson(DayOfWeek.FRIDAY, LocalTime.of(13, 0));
        Child included = saveChild("오늘 종료 비활성 학생");
        included.changeBasicInformation(included.getName(), ChildStatus.INACTIVE, SwimLevel.UNASSESSED);
        childRepository.save(included);
        Child ended = saveChild("어제 종료 학생");
        Child planned = saveChild("내일 시작 학생");
        enroll(calculated, included, TODAY, TODAY);
        enroll(calculated, ended, TODAY.minusDays(7), TODAY.minusDays(1));
        enroll(calculated, planned, TODAY.plusDays(1), null);
        enroll(changed, included, TODAY.minusDays(7), null);
        occurrenceService.changeTime(changed.getId(), TODAY, LocalTime.of(11, 0));
        attendanceService.save(changed.getId(), TODAY, 0L, command(entry(included, PRESENT)));
        attendanceService.save(changed.getId(), TODAY, 1L, command(entry(included, UNRECORDED)));
        occurrenceService.cancel(cancelled.getId(), TODAY);

        // when: 실제 회차 유무와 서로 다른 참여기간이 섞인 오늘 출석 요약을 일괄 조회
        RecurringLessonAttendanceService.AttendanceDay result = attendanceService.findToday();

        // then: 실제 시작 시각 순서·기간 양끝·미입력 revision을 유지하고 휴강·다른 요일은 제외
        assertThat(result.lessons()).containsExactly(
                new RecurringLessonAttendanceService.LessonSummary(
                        empty.getId(), TODAY, LocalTime.of(9, 0), 0, 0, 0, 0, 0),
                new RecurringLessonAttendanceService.LessonSummary(
                        calculated.getId(), TODAY, LocalTime.of(10, 0), 0, 1, 0, 0, 1),
                new RecurringLessonAttendanceService.LessonSummary(
                        changed.getId(), TODAY, LocalTime.of(11, 0), 2, 1, 0, 0, 1)
        );
        assertThat(occurrenceRepository.count()).isEqualTo(2);
        assertThat(attendanceRepository.count()).isZero();
    }

    @Test
    void todaySummaryIsEmptyOnFacilityClosureWithoutCreatingAttendance() {
        // given: 오늘 참여 학생이 있는 계산 수업과 오늘 시설 휴관
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        enroll(lesson, saveChild("휴관 학생"), TODAY, null);
        closureService.createCustom(List.of(TODAY), "시설 점검");

        // when: 휴관일의 직원 홈 출석 요약을 조회
        RecurringLessonAttendanceService.AttendanceDay result = attendanceService.findToday();

        // then: 오늘 날짜와 빈 목록을 반환하고 회차·출석 행을 생성하지 않음
        assertThat(result.date()).isEqualTo(TODAY);
        assertThat(result.lessons()).isEmpty();
        assertThat(occurrenceRepository.count()).isZero();
        assertThat(attendanceRepository.count()).isZero();
    }

    @Test
    void todaySummaryKeepsTheSameChildsDifferentLessonStatesAndRevisionsSeparate() {
        // given: 한 학생이 오늘 두 수업에 참여하고 첫 수업은 출석, 두 번째는 정정 후 결석인 상태
        Child child = saveChild("하루 두 수업 학생");
        RecurringLesson first = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(16, 0));
        RecurringLesson second = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        enroll(first, child, TODAY, null);
        enroll(second, child, TODAY, null);
        attendanceService.save(first.getId(), TODAY, 0L, command(entry(child, PRESENT)));
        attendanceService.save(second.getId(), TODAY, 0L, command(entry(child, PRESENT)));
        attendanceService.save(second.getId(), TODAY, 1L, command(entry(child, ABSENT)));

        // when: 같은 학생의 서로 다른 회차 출석을 오늘 요약에서 일괄 조회
        RecurringLessonAttendanceService.AttendanceDay result = attendanceService.findToday();

        // then: 학생 ID가 같아도 수업별 상태와 revision을 섞지 않고 각각 유지
        assertThat(result.lessons()).containsExactly(
                new RecurringLessonAttendanceService.LessonSummary(
                        first.getId(), TODAY, LocalTime.of(16, 0), 1, 1, 1, 0, 0),
                new RecurringLessonAttendanceService.LessonSummary(
                        second.getId(), TODAY, LocalTime.of(17, 0), 2, 1, 0, 1, 0)
        );
    }

    @Test
    void todaySummaryRejectsOverlappingParticipationInsteadOfDoubleCounting() {
        // given: 같은 수업·학생의 오늘 참여기간이 잘못 중복 저장된 상태
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        Child child = saveChild("중복 참여 학생");
        enroll(lesson, child, TODAY.minusDays(7), null);
        enroll(lesson, child, TODAY, null);

        // when: 중복 명단이 있는 오늘 요약을 조회
        // then: 명단을 중복 집계하거나 조용히 합치지 않고 기존 정합성 검증으로 거부
        assertThatThrownBy(attendanceService::findToday)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("overlapping participation periods detected");
    }

    @Test
    void todaySummaryRejectsStoredAttendanceOutsideTheLessonRoster() {
        // given: 학생은 첫 수업에만 참여하지만 두 번째 수업에 출석이 잘못 저장된 상태
        RecurringLesson first = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(16, 0));
        RecurringLesson second = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(17, 0));
        Child child = saveChild("다른 수업 학생");
        enroll(first, child, TODAY, null);
        RecurringLessonOccurrence occurrence = occurrenceRepository.save(
                RecurringLessonOccurrence.create(second, TODAY));
        attendanceRepository.save(RecurringLessonAttendance.create(
                occurrence, child.getId(), RecurringLessonAttendance.Status.PRESENT));

        // when: 다른 수업의 학생 출석이 섞인 오늘 요약을 조회
        // then: 전체 학생 집합에 있어도 해당 수업 명단 밖의 출석은 기존 정합성 검증으로 거부
        assertThatThrownBy(attendanceService::findToday)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("stored attendance does not match the roster");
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
        closureService.createCustom(List.of(TODAY), "시설 점검");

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

    private void saveSummaryLesson(int index) {
        RecurringLesson lesson = saveLesson(DayOfWeek.THURSDAY, LocalTime.of(8 + index, 0));
        Child present = saveChild("출석 " + index);
        Child absent = saveChild("결석 " + index);
        Child unrecorded = saveChild("미입력 " + index);
        enroll(lesson, present, TODAY, null);
        enroll(lesson, absent, TODAY.minusDays(1), TODAY);
        enroll(lesson, unrecorded, TODAY, null);
        attendanceService.save(lesson.getId(), TODAY, 0L,
                command(entry(present, PRESENT), entry(absent, ABSENT), entry(unrecorded, UNRECORDED)));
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

    private static final class StatementCounter implements StatementInspector {

        private final ThreadLocal<List<String>> statements = new ThreadLocal<>();

        @Override
        public String inspect(String sql) {
            List<String> current = statements.get();
            if (current != null) current.add(sql);
            return sql;
        }

        void start() {
            statements.set(new ArrayList<>());
        }

        List<String> stop() {
            try {
                return List.copyOf(statements.get());
            } finally {
                statements.remove();
            }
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
        Clock fixedAttendanceClock() {
            return Clock.fixed(Instant.parse("2026-09-09T15:30:00Z"), ZoneOffset.UTC);
        }
    }
}
