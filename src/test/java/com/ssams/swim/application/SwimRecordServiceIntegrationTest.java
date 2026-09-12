package com.ssams.swim.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import com.ssams.swim.application.SwimRecordService.BatchCommand;
import com.ssams.swim.application.SwimRecordService.Entry;
import com.ssams.swim.application.SwimRecordService.RecordDetail;
import com.ssams.swim.application.SwimRecordService.UpdateCommand;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import com.ssams.swim.repository.SwimRecordRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.ssams.swim.application.SwimRecordValidationException.Reason.FUTURE_DATE;
import static com.ssams.swim.application.SwimRecordValidationException.Reason.INACTIVE_CHILD;
import static com.ssams.swim.application.SwimRecordValidationException.Reason.INVALID_INPUT;
import static com.ssams.swim.application.SwimRecordValidationException.Reason.STALE_RECORD;
import static com.ssams.swim.domain.SwimStroke.BACKSTROKE;
import static com.ssams.swim.domain.SwimStroke.FREESTYLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({TestcontainersConfiguration.class, SwimRecordServiceIntegrationTest.FixedClockConfiguration.class})
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "ssams.schedule.official-holiday.service-key="
})
class SwimRecordServiceIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 3);

    @Autowired
    SwimRecordService recordService;

    @Autowired
    SwimRecordRepository recordRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AppUserRepository userRepository;

    @Autowired
    RecurringLessonRepository lessonRepository;

    @Autowired
    RecurringLessonParticipationRepository participationRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    TransactionTemplate transactionTemplate;

    private AppUser admin;
    private AppUser coach;
    private AppUser parent;

    @BeforeEach
    void cleanDatabase() {
        participationRepository.deleteAllInBatch();
        jdbcTemplate.update("DELETE FROM recurring_lesson_weekday");
        lessonRepository.deleteAllInBatch();
        jdbcTemplate.update("DELETE FROM swim_record");
        jdbcTemplate.update("DELETE FROM account_invitation");
        childRepository.deleteAllInBatch();
        userRepository.deleteAllInBatch();
        admin = userRepository.save(AppUser.createAdmin("record-admin", "{noop}password", "관리자"));
        coach = userRepository.save(AppUser.createCoach("record-coach", "{noop}password", "강사"));
        parent = userRepository.save(AppUser.createInvitedParent("학부모", null, null));
    }

    @Test
    void todayUsesKoreanDateWhenUtcIsStillPreviousDay() {
        // given: UTC 9월 2일 16시로 고정되어 KST는 9월 3일인 업무 시계

        // when: 기록 화면의 기본 측정일을 조회
        LocalDate today = recordService.today();

        // then: UTC 날짜가 아닌 한국 기준 9월 3일을 반환
        assertThat(today).isEqualTo(TODAY);
    }

    @Test
    void batchCreatesEnteredStudentsAndSkipsNewBlankRows() {
        // given: 같은 날 자유형 50m를 측정한 두 학생과 빈 입력 한 학생
        Child first = child("첫 학생", ChildStatus.ACTIVE);
        Child second = child("둘째 학생", ChildStatus.ACTIVE);
        Child blank = child("빈 학생", ChildStatus.ACTIVE);

        // when: 공통 종목·측정일과 각 학생의 결과를 한 번에 저장
        recordService.saveBatch(admin.getId(), batch(TODAY, FREESTYLE, 50,
                entry(first, 80_120), entry(second, 75_340), entry(blank, null)));

        // then: 입력한 두 행만 같은 날짜·종목으로 저장하고 작성자는 인증 관리자
        assertThat(recordRepository.findAll()).hasSize(2).allSatisfy(record -> {
            assertThat(record.getMeasuredOn()).isEqualTo(TODAY);
            assertThat(record.getStroke()).isEqualTo(FREESTYLE);
            assertThat(record.getDistanceM()).isEqualTo(50);
            assertThat(record.getCreatedBy()).isEqualTo(admin.getId());
        });
        assertThat(recordService.findRegister(TODAY, FREESTYLE, 50).students())
                .filteredOn(row -> row.childId() == blank.getId())
                .singleElement().satisfies(row -> assertThat(row.recordId()).isNull());
    }

    @Test
    void allSupportedStrokeAndDistanceCombinationsCanBeStoredOnSameDate() {
        // given: IM을 포함한 다섯 영법·네 거리를 각각 측정한 한 ACTIVE 학생
        Child child = child("모든 종목 학생", ChildStatus.ACTIVE);

        // when: 각 영법·거리 조합의 메인 기록을 같은 날에 등록
        for (SwimStroke stroke : SwimStroke.values()) {
            for (int distance : List.of(25, 50, 100, 200)) {
                recordService.saveBatch(coach.getId(), batch(TODAY, stroke, distance,
                        entry(child, 60_010)));
            }
        }

        // then: 같은 학생·날짜라도 서로 다른 20개 종목 조합은 별개의 기록
        assertThat(recordRepository.count()).isEqualTo(20);
    }

    @Test
    void registerPrefillsCurrentRecordsAndIncludesOnlyExistingInactiveRows() {
        // given: 기존 기록 후 비활성화된 학생, 새 활성 학생, 기록 없는 비활성 학생
        Child former = child("기존 비활성", ChildStatus.ACTIVE);
        Child active = child("활성", ChildStatus.ACTIVE);
        Child excluded = child("미등록 비활성", ChildStatus.INACTIVE);
        SwimRecord stored = stored(former, TODAY, FREESTYLE, 50, 80_120);
        setStatus(former, ChildStatus.INACTIVE);

        // when: 해당 날짜·영법·거리의 일괄 입력 명단을 조회
        var register = recordService.findRegister(TODAY, FREESTYLE, 50);

        // then: 활성 학생과 기존 비활성 기록만 표시하고 값·식별자·버전을 미리 채움
        assertThat(register.students()).extracting(SwimRecordService.StudentRow::childId)
                .containsExactlyInAnyOrder(former.getId(), active.getId())
                .doesNotContain(excluded.getId());
        assertThat(register.students()).filteredOn(row -> row.childId() == former.getId())
                .singleElement().satisfies(row -> {
                    assertThat(row.recordId()).isEqualTo(stored.getId());
                    assertThat(row.version()).isEqualTo(stored.getVersion());
                    assertThat(row.elapsedMs()).isEqualTo(80_120);
                    assertThat(row.childStatus()).isEqualTo(ChildStatus.INACTIVE);
                });
    }

    @Test
    void registerPlacesLessonStudentsFirstWithStableNamesAndIdsAndKeepsInactiveRecordsLast() {
        // given: 수업 없는 활성 학생, 동명이인 수강생, 중복 수강생과 기록이 있는 비활성 수강생
        Child withoutLesson = child("가수영", ChildStatus.ACTIVE);
        Child first = child("나수영", ChildStatus.ACTIVE);
        Child sameName = child("나수영", ChildStatus.ACTIVE);
        Child multipleLessons = child("다수영", ChildStatus.ACTIVE);
        Child inactiveWithoutLesson = child("가비활성", ChildStatus.INACTIVE);
        Child inactive = child("나비활성", ChildStatus.INACTIVE);
        stored(inactiveWithoutLesson, TODAY, FREESTYLE, 50, 81_120);
        stored(inactive, TODAY, FREESTYLE, 50, 80_120);
        enrollOn(TODAY, first, sameName, multipleLessons, inactive);
        enrollOn(TODAY, multipleLessons);

        // when: 수업일의 메인 기록 입력 명단을 조회
        var students = recordService.findRegister(TODAY, FREESTYLE, 50).students();

        // then: 수강생은 이름·ID 순으로 중복 없이 먼저 표시하고 나머지 활성·기존 비활성 기록을 유지
        assertThat(students).extracting(SwimRecordService.StudentRow::childId)
                .containsExactly(first.getId(), sameName.getId(), multipleLessons.getId(),
                        withoutLesson.getId(), inactiveWithoutLesson.getId(), inactive.getId());
    }

    @Test
    void registerUsesSelectedMeasurementDateForLessonPriority() {
        // given: 오늘 수업 학생과 어제 수업 학생이 서로 다른 요일의 수업에 참여
        Child todayStudent = child("가오늘", ChildStatus.ACTIVE);
        Child yesterdayStudent = child("나어제", ChildStatus.ACTIVE);
        enrollOn(TODAY, todayStudent);
        enrollOn(TODAY.minusDays(1), yesterdayStudent);

        // when: 측정일을 오늘에서 어제로 바꾸어 입력 명단을 다시 조회
        var todayStudents = recordService.findRegister(TODAY, FREESTYLE, 50).students();
        var yesterdayStudents = recordService.findRegister(TODAY.minusDays(1), FREESTYLE, 50).students();

        // then: 각 측정일의 수강생이 먼저 표시되며 수업 없는 학생도 남아 있음
        assertThat(todayStudents).extracting(SwimRecordService.StudentRow::childId)
                .containsExactly(todayStudent.getId(), yesterdayStudent.getId());
        assertThat(yesterdayStudents).extracting(SwimRecordService.StudentRow::childId)
                .containsExactly(yesterdayStudent.getId(), todayStudent.getId());
    }

    @Test
    void coachUpdatesAdministratorRecordWithoutChangingItsCreator() {
        // given: 관리자가 입력한 기존 메인 기록
        Child child = child("작성자 무관 수정", ChildStatus.ACTIVE);
        SwimRecord stored = stored(child, TODAY, FREESTYLE, 50, 80_120);

        // when: 강사가 같은 배치 행의 시간을 수정
        recordService.saveBatch(coach.getId(), batch(TODAY, FREESTYLE, 50,
                existing(stored, 79_990)));

        // then: 작성자에 따른 권한 차이 없이 수정하되 최초 작성자는 유지
        SwimRecord updated = recordRepository.findById(stored.getId()).orElseThrow();
        assertThat(updated.getElapsedMs()).isEqualTo(79_990);
        assertThat(updated.getCreatedBy()).isEqualTo(admin.getId());
        assertThat(updated.getVersion()).isGreaterThan(stored.getVersion());
    }

    @Test
    void clearingExistingValuePreservesRecordInsteadOfDeletingIt() {
        // given: 일괄 입력에서 값만 지워진 기존 기록과 새 입력 학생
        Child existing = child("빈값 기존", ChildStatus.ACTIVE);
        Child newChild = child("새 기록", ChildStatus.ACTIVE);
        SwimRecord stored = stored(existing, TODAY, FREESTYLE, 50, 80_120);

        // when: 기존 행은 빈값으로 제출하고 새 학생 기록은 정상 입력
        recordService.saveBatch(admin.getId(), batch(TODAY, FREESTYLE, 50,
                existing(stored, null), entry(newChild, 79_000)));

        // then: 기존 값과 버전은 보존하며 별도 삭제 동작 없이 기록이 사라지지 않음
        assertThat(recordService.find(stored.getId()).elapsedMs()).isEqualTo(80_120);
        assertThat(recordService.find(stored.getId()).version()).isEqualTo(stored.getVersion());
        assertThat(recordRepository.count()).isEqualTo(2);
    }

    @Test
    void submittingUnchangedPrefilledValueDoesNotAdvanceVersion() {
        // given: 기존 값이 그대로 미리 채워진 일괄 입력 행
        Child child = child("미변경 행", ChildStatus.ACTIVE);
        SwimRecord stored = stored(child, TODAY, FREESTYLE, 50, 80_120);

        // when: 입력된 값을 변경하지 않고 저장
        recordService.saveBatch(coach.getId(), batch(TODAY, FREESTYLE, 50,
                existing(stored, 80_120)));

        // then: 의미 없는 수정·버전 증가 없이 기존 행을 유지
        assertThat(recordService.find(stored.getId()).version()).isEqualTo(stored.getVersion());
    }

    @Test
    void untouchedNewBlankRowDoesNotConflictWithAnotherUsersNewRecord() {
        // given: 두 학생 모두 빈 화면을 본 뒤 다른 사용자가 첫 학생 기록을 먼저 등록
        Child untouched = child("다른 사용자가 입력", ChildStatus.ACTIVE);
        Child edited = child("내가 입력", ChildStatus.ACTIVE);
        SwimRecord otherRecord = stored(untouched, TODAY, FREESTYLE, 50, 80_120);

        // when: 나는 첫 학생을 빈 신규 행 그대로 두고 둘째 학생만 입력해 저장
        recordService.saveBatch(coach.getId(), batch(TODAY, FREESTYLE, 50,
                entry(untouched, null), entry(edited, 79_000)));

        // then: 건드리지 않은 빈 행이 충돌을 만들지 않고 두 사용자의 결과가 모두 보존
        assertThat(recordRepository.count()).isEqualTo(2);
        assertThat(recordService.find(otherRecord.getId()).elapsedMs()).isEqualTo(80_120);
        assertThat(recordService.findPersonalBest(edited.getId(), FREESTYLE, 50)).isEqualTo(79_000);
    }

    @Test
    void inactiveStudentsCannotReceiveBackfilledNewRecords() {
        // given: 기존 기록을 새로 보충할 수 없는 INACTIVE 학생
        Child inactive = child("비활성 신규 거부", ChildStatus.INACTIVE);

        // when: 과거 날짜로 누락 기록을 신규 등록
        // then: INACTIVE 계약으로 요청을 거부하고 기록을 만들지 않음
        assertThatThrownBy(() -> recordService.saveBatch(admin.getId(),
                batch(TODAY.minusMonths(6), FREESTYLE, 50, entry(inactive, 80_000))))
                .isInstanceOfSatisfying(SwimRecordValidationException.class,
                        error -> assertThat(error.getReason()).isEqualTo(INACTIVE_CHILD));
        assertThat(recordRepository.count()).isZero();
    }

    @ParameterizedTest
    @CsvSource({"BACKSTROKE, 100", "IM, 25", "IM, 50", "IM, 100", "IM, 200"})
    void inactiveExistingRecordCanBeEditedByCoach(SwimStroke stroke, int distance) {
        // given: ACTIVE 때 등록한 기록을 가진 현재 INACTIVE 학생
        Child child = child("비활성 기존 수정", ChildStatus.ACTIVE);
        SwimRecord stored = stored(child, TODAY, FREESTYLE, 50, 80_120);
        setStatus(child, ChildStatus.INACTIVE);

        // when: 강사가 기존 기록의 날짜·영법·거리·시간을 배영 또는 IM 측정값으로 정정
        long returnedVersion = recordService.update(coach.getId(), stored.getId(), new UpdateCommand(
                child.getId(), stored.getVersion(), TODAY.minusDays(1), stroke, distance, 79_990));

        // then: 학생 상태와 작성자에 관계없이 기존 기록은 같은 ID로 정정하고 저장된 새 버전을 반환
        RecordDetail detail = recordService.find(stored.getId());
        assertThat(detail.measuredOn()).isEqualTo(TODAY.minusDays(1));
        assertThat(detail.stroke()).isEqualTo(stroke);
        assertThat(detail.distanceM()).isEqualTo(distance);
        assertThat(detail.elapsedMs()).isEqualTo(79_990);
        assertThat(returnedVersion).isEqualTo(detail.version()).isGreaterThan(stored.getVersion());
    }

    @Test
    void unchangedIndividualUpdateReturnsExistingVersionWithoutAdvancingIt() {
        // given: 화면에 표시된 값과 버전이 그대로인 기존 기록
        Child child = child("개별 미변경", ChildStatus.ACTIVE);
        SwimRecord stored = stored(child, TODAY, FREESTYLE, 50, 80_120);

        // when: 같은 날짜·영법·거리·시간으로 개별 수정을 요청
        long returnedVersion = recordService.update(coach.getId(), stored.getId(), new UpdateCommand(
                child.getId(), stored.getVersion(), TODAY, FREESTYLE, 50, 80_120));

        // then: 의미 없는 버전 증가 없이 화면이 제출한 기존 버전을 그대로 반환
        RecordDetail detail = recordService.find(stored.getId());
        assertThat(returnedVersion).isEqualTo(stored.getVersion());
        assertThat(detail.version()).isEqualTo(stored.getVersion());
        assertThat(detail.elapsedMs()).isEqualTo(80_120);
    }

    @Test
    void inactiveExistingRecordCanBePhysicallyDeletedByAdmin() {
        // given: 관리자가 입력한 후 학생이 INACTIVE가 된 기존 기록
        Child child = child("비활성 기존 삭제", ChildStatus.ACTIVE);
        SwimRecord stored = stored(child, TODAY, FREESTYLE, 50, 80_120);
        setStatus(child, ChildStatus.INACTIVE);

        // when: 관리자가 버전을 확인한 별도 삭제 동작을 실행
        recordService.delete(admin.getId(), stored.getId(), child.getId(), stored.getVersion());

        // then: soft-delete 이력 없이 실제 기록 행을 제거
        assertThat(recordRepository.existsById(stored.getId())).isFalse();
    }

    @Test
    void activeCoachCannotDeleteRecordThroughApplicationService() {
        // given: 활성 강사가 직접 입력한 기존 수영 기록
        Child child = child("강사 삭제 거부", ChildStatus.ACTIVE);
        recordService.saveBatch(coach.getId(), batch(TODAY, FREESTYLE, 50, entry(child, 80_120)));
        SwimRecord stored = recordRepository.findAll().getFirst();

        // when: 해당 강사가 서비스에 직접 삭제를 요청
        // then: 작성자여도 삭제 권한을 거부하고 기존 기록과 버전을 보존
        assertThatThrownBy(() -> recordService.delete(coach.getId(), stored.getId(),
                child.getId(), stored.getVersion())).isInstanceOf(AccessDeniedException.class);
        RecordDetail detail = recordService.find(stored.getId());
        assertThat(detail.elapsedMs()).isEqualTo(80_120);
        assertThat(detail.version()).isEqualTo(stored.getVersion());
    }

    @Test
    void suspendedAdminCannotDeleteRecordThroughApplicationService() {
        // given: 기존 수영 기록을 가진 후 이용이 중지된 관리자
        Child child = child("중지 관리자 삭제 거부", ChildStatus.ACTIVE);
        SwimRecord stored = stored(child, TODAY, FREESTYLE, 50, 80_120);
        admin.suspend();
        userRepository.saveAndFlush(admin);

        // when: 중지된 관리자가 서비스에 직접 삭제를 요청
        // then: 현재 계정 상태를 확인해 거부하고 기록을 보존
        assertThatThrownBy(() -> recordService.delete(admin.getId(), stored.getId(),
                child.getId(), stored.getVersion())).isInstanceOf(AccessDeniedException.class);
        assertThat(recordRepository.existsById(stored.getId())).isTrue();
    }

    @Test
    void invalidLaterBatchRowRollsBackEarlierValidEditAndInsert() {
        // given: 수정할 기존 기록과 정상 신규 학생 및 신규 입력 금지 비활성 학생
        Child original = child("기존", ChildStatus.ACTIVE);
        Child valid = child("정상 신규", ChildStatus.ACTIVE);
        Child invalid = child("거부 신규", ChildStatus.INACTIVE);
        SwimRecord stored = stored(original, TODAY, FREESTYLE, 50, 80_120);

        // when: 정상 수정·신규 입력 뒤에 비활성 학생 입력을 함께 요청
        // then: 배치 전체가 실패해 앞선 정상 행도 변경되지 않음
        assertThatThrownBy(() -> recordService.saveBatch(admin.getId(),
                batch(TODAY, FREESTYLE, 50, existing(stored, 79_000),
                        entry(valid, 82_000), entry(invalid, 83_000))))
                .isInstanceOf(SwimRecordValidationException.class);
        assertThat(recordRepository.count()).isEqualTo(1);
        assertThat(recordRepository.findById(stored.getId()).orElseThrow().getElapsedMs())
                .isEqualTo(80_120);
    }

    @Test
    void duplicateStudentRowsAreRejectedWithoutPartialWrites() {
        // given: 한 학생이 동일 배치에 두 번 포함된 입력
        Child child = child("중복 행", ChildStatus.ACTIVE);

        // when: 같은 학생의 서로 다른 시간을 한 번의 배치로 요청
        // then: 둘 중 하나를 임의 선택하지 않고 배치 전체를 거부
        assertThatThrownBy(() -> recordService.saveBatch(admin.getId(),
                batch(TODAY, FREESTYLE, 50, entry(child, 80_000), entry(child, 81_000))))
                .isInstanceOf(SwimRecordValidationException.class);
        assertThat(recordRepository.count()).isZero();
    }

    @Test
    void foreignStudentRecordIdCannotBeUsedInBatchRow() {
        // given: 한 학생의 기존 기록 ID와 다른 ACTIVE 학생
        Child owner = child("실제 학생", ChildStatus.ACTIVE);
        Child other = child("바꿔치기 학생", ChildStatus.ACTIVE);
        SwimRecord stored = stored(owner, TODAY, FREESTYLE, 50, 80_120);

        // when: 다른 학생 행에 기존 기록의 ID와 버전을 제출
        // then: 식별자·학생 불일치를 거부하고 실제 기록을 보존
        assertThatThrownBy(() -> recordService.saveBatch(admin.getId(), batch(TODAY, FREESTYLE, 50,
                new Entry(other.getId(), stored.getId(), stored.getVersion(), 79_000))))
                .isInstanceOf(SwimRecordValidationException.class);
        assertThat(recordRepository.findById(stored.getId()).orElseThrow().getElapsedMs())
                .isEqualTo(80_120);
    }

    @Test
    void recordFromDifferentDisciplineCannotBeUsedInBatchRow() {
        // given: 자유형 50m 기존 기록 ID
        Child child = child("종목 바꿔치기", ChildStatus.ACTIVE);
        SwimRecord stored = stored(child, TODAY, FREESTYLE, 50, 80_120);

        // when: 배영 100m 일괄 입력에 자유형 기록 ID를 제출
        // then: 배치 공통 키와 기존 기록 키의 불일치를 거부
        assertThatThrownBy(() -> recordService.saveBatch(admin.getId(),
                batch(TODAY, BACKSTROKE, 100, existing(stored, 79_000))))
                .isInstanceOf(SwimRecordValidationException.class);
        assertThat(recordService.find(stored.getId()).stroke()).isEqualTo(FREESTYLE);
    }

    @Test
    void updatingRecordIntoExistingUniqueCombinationIsRejected() {
        // given: 같은 학생의 자유형 50m 기록이 이틀에 각각 존재
        Child child = child("키 충돌", ChildStatus.ACTIVE);
        SwimRecord first = stored(child, TODAY.minusDays(1), FREESTYLE, 50, 80_000);
        stored(child, TODAY, FREESTYLE, 50, 81_000);

        // when: 첫 기록 날짜를 이미 기록이 있는 오늘로 변경
        // then: 기존 두 행을 합치거나 덮어쓰지 않고 정정을 거부
        assertThatThrownBy(() -> recordService.update(admin.getId(), first.getId(),
                new UpdateCommand(child.getId(), first.getVersion(), TODAY, FREESTYLE, 50, 79_000)))
                .isInstanceOf(SwimRecordValidationException.class);
        assertThat(recordRepository.count()).isEqualTo(2);
        assertThat(recordService.find(first.getId()).measuredOn()).isEqualTo(TODAY.minusDays(1));
    }

    @Test
    void staleEditDoesNotOverwriteNewerTime() {
        // given: 동일 버전을 읽은 두 사용자 중 강사가 먼저 기록을 수정
        Child child = child("오래된 수정", ChildStatus.ACTIVE);
        SwimRecord stored = stored(child, TODAY, FREESTYLE, 50, 80_120);
        recordService.saveBatch(coach.getId(), batch(TODAY, FREESTYLE, 50,
                existing(stored, 79_000)));

        // when: 관리자가 이전 버전으로 다시 수정
        // then: 충돌을 알리고 강사의 최신 기록을 그대로 보존
        assertThatThrownBy(() -> recordService.saveBatch(admin.getId(),
                batch(TODAY, FREESTYLE, 50, existing(stored, 78_000))))
                .isInstanceOfSatisfying(SwimRecordValidationException.class,
                        error -> assertThat(error.getReason()).isEqualTo(STALE_RECORD));
        assertThat(recordService.find(stored.getId()).elapsedMs()).isEqualTo(79_000);
    }

    @Test
    void staleDeleteDoesNotRemoveNewerRecord() {
        // given: 삭제 화면을 연 뒤 다른 사용자가 기록을 수정
        Child child = child("오래된 삭제", ChildStatus.ACTIVE);
        SwimRecord stored = stored(child, TODAY, FREESTYLE, 50, 80_120);
        recordService.saveBatch(coach.getId(), batch(TODAY, FREESTYLE, 50,
                existing(stored, 79_000)));

        // when: 수정 전 버전으로 삭제 요청
        // then: 오래된 삭제를 거부하고 최신 기록을 보존
        assertThatThrownBy(() -> recordService.delete(admin.getId(), stored.getId(),
                child.getId(), stored.getVersion()))
                .isInstanceOfSatisfying(SwimRecordValidationException.class,
                        error -> assertThat(error.getReason()).isEqualTo(STALE_RECORD));
        assertThat(recordRepository.existsById(stored.getId())).isTrue();
    }

    @Test
    void staleScreenCannotOverwriteRecordRecreatedWithSameBusinessKey() {
        // given: 기존 기록을 삭제한 뒤 같은 학생·날짜·종목으로 새 기록이 생성됨
        Child child = child("삭제 후 재생성", ChildStatus.ACTIVE);
        SwimRecord old = stored(child, TODAY, FREESTYLE, 50, 80_120);
        recordService.delete(admin.getId(), old.getId(), child.getId(), old.getVersion());
        SwimRecord replacement = stored(child, TODAY, FREESTYLE, 50, 79_000);

        // when: 삭제 전 화면이 예전 기록 ID와 초기 버전으로 저장을 시도
        // then: 버전이 같아도 다른 기록 ID임을 구분해 새 기록을 덮어쓰지 않음
        assertThatThrownBy(() -> recordService.saveBatch(coach.getId(),
                batch(TODAY, FREESTYLE, 50, existing(old, 78_000))))
                .isInstanceOfSatisfying(SwimRecordValidationException.class,
                        error -> assertThat(error.getReason()).isEqualTo(STALE_RECORD));
        assertThat(recordService.find(replacement.getId()).elapsedMs()).isEqualTo(79_000);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -10, 1, 80_001, 80_123})
    void nonPositiveOrSubHundredthTimesAreRejected(int elapsedMs) {
        // given: 0 이하 또는 소수 둘째 자리보다 정밀한 밀리초 입력
        Child child = child("잘못된 시간", ChildStatus.ACTIVE);

        // when: 잘못된 시간을 메인 기록으로 저장
        // then: 정수 10ms 단위의 양수 계약을 지켜 DB 변경 없이 거부
        assertThatThrownBy(() -> recordService.saveBatch(admin.getId(),
                batch(TODAY, FREESTYLE, 50, entry(child, elapsedMs))))
                .isInstanceOf(SwimRecordValidationException.class);
        assertThat(recordRepository.count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 30, 75, 400})
    void unsupportedDistancesAreRejected(int distance) {
        // given: 25·50·100·200m에 해당하지 않는 거리
        Child child = child("미지원 거리", ChildStatus.ACTIVE);

        // when: 미지원 거리로 배치 저장
        // then: 메인 기록을 생성하지 않고 입력 오류를 반환
        assertThatThrownBy(() -> recordService.saveBatch(admin.getId(),
                batch(TODAY, FREESTYLE, distance, entry(child, 80_000))))
                .isInstanceOf(SwimRecordValidationException.class);
        assertThat(recordRepository.count()).isZero();
    }

    @Test
    void futureMeasurementDateIsRejectedAgainstKoreanToday() {
        // given: 한국 기준 내일 날짜의 측정 입력
        Child child = child("미래 기록", ChildStatus.ACTIVE);

        // when: 아직 발생하지 않은 메인 기록을 저장
        // then: FUTURE_DATE 오류를 내고 아무 기록도 생성하지 않음
        assertThatThrownBy(() -> recordService.saveBatch(admin.getId(),
                batch(TODAY.plusDays(1), FREESTYLE, 50, entry(child, 80_000))))
                .isInstanceOfSatisfying(SwimRecordValidationException.class,
                        error -> assertThat(error.getReason()).isEqualTo(FUTURE_DATE));
        assertThat(recordRepository.count()).isZero();
    }

    @Test
    void parentCannotMutateRecordsThroughApplicationService() {
        // given: ACTIVE로 전환한 학부모 계정과 기존 학생 기록
        parent.completeInvitation("record-parent", "{noop}password");
        userRepository.saveAndFlush(parent);
        Child child = child("학부모 수정 거부", ChildStatus.ACTIVE);
        SwimRecord stored = stored(child, TODAY, FREESTYLE, 50, 80_120);

        // when: 학부모 ID로 강사용 기록 수정을 직접 호출
        // then: 웹 경계를 우회해도 역할 검증으로 거부
        assertThatThrownBy(() -> recordService.update(parent.getId(), stored.getId(),
                new UpdateCommand(child.getId(), stored.getVersion(), TODAY, FREESTYLE, 50, 79_000)))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(recordService.find(stored.getId()).elapsedMs()).isEqualTo(80_120);
    }

    @Test
    void suspendedCoachCannotCreateRecordsThroughApplicationService() {
        // given: 로그인 이후 계정이 정지된 강사
        coach.suspend();
        userRepository.saveAndFlush(coach);
        Child child = child("정지 강사 거부", ChildStatus.ACTIVE);

        // when: 정지된 강사 ID로 신규 기록을 저장
        // then: 세션 역할만 믿지 않고 현재 DB 상태로 거부
        assertThatThrownBy(() -> recordService.saveBatch(coach.getId(),
                batch(TODAY, FREESTYLE, 50, entry(child, 80_000))))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(recordRepository.count()).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = SwimStroke.class, names = {"FREESTYLE", "IM"})
    void personalBestIncludesOldRecordsAndIgnoresOtherStudentsOrDisciplines(SwimStroke stroke) {
        // given: 6개월 전 PB와 최근 기록 및 다른 학생·영법·거리의 더 빠른 기록
        Child child = child("전체 PB", ChildStatus.ACTIVE);
        Child other = child("다른 학생", ChildStatus.ACTIVE);
        stored(child, TODAY.minusMonths(6), stroke, 50, 70_120);
        stored(child, TODAY, stroke, 50, 80_000);
        stored(child, TODAY, BACKSTROKE, 50, 60_000);
        stored(child, TODAY, stroke, 25, 30_000);
        stored(other, TODAY, stroke, 50, 50_000);

        // when: 대상 학생의 선택 영법 50m PB를 조회
        Integer personalBest = recordService.findPersonalBest(child.getId(), stroke, 50);

        // then: 최근 3개월 제한 없이 정확한 학생·영법·거리의 전체 최솟값
        assertThat(personalBest).isEqualTo(70_120);
    }

    @Test
    void deletingPersonalBestImmediatelyPromotesNextFastestRecord() {
        // given: 서로 다른 날짜에 저장된 PB와 두 번째로 빠른 기록
        Child child = child("PB 삭제", ChildStatus.ACTIVE);
        SwimRecord best = stored(child, TODAY.minusDays(1), FREESTYLE, 50, 70_000);
        stored(child, TODAY, FREESTYLE, 50, 80_000);

        // when: PB 기록을 물리 삭제
        recordService.delete(admin.getId(), best.getId(), child.getId(), best.getVersion());

        // then: 다음 기록이 지연이나 별도 통계 재생성 없이 즉시 PB
        assertThat(recordService.findPersonalBest(child.getId(), FREESTYLE, 50)).isEqualTo(80_000);
    }

    @Test
    void deletingLastRecordLeavesNoPersonalBest() {
        // given: 한 학생·종목 조합에 하나뿐인 기록
        Child child = child("마지막 PB", ChildStatus.ACTIVE);
        SwimRecord only = stored(child, TODAY, FREESTYLE, 50, 80_000);

        // when: 마지막 기록을 삭제
        recordService.delete(admin.getId(), only.getId(), child.getId(), only.getVersion());

        // then: 삭제된 시간을 PB로 남기지 않고 빈 값을 반환
        assertThat(recordService.findPersonalBest(child.getId(), FREESTYLE, 50)).isNull();
    }

    @Test
    void managementHistoryIncludesOlderThanThreeMonthsAndOrdersNewestFirst() {
        // given: 6개월 전 기록과 오늘 기록
        Child child = child("전체 이력", ChildStatus.ACTIVE);
        SwimRecord old = stored(child, TODAY.minusMonths(6), FREESTYLE, 50, 80_000);
        SwimRecord recent = stored(child, TODAY, FREESTYLE, 50, 79_000);

        // when: 관리 화면의 첫 이력 페이지를 조회
        var history = recordService.findHistory(0);

        // then: 기간 제한 없이 과거 기록까지 최신 날짜부터 표시
        assertThat(history.getContent()).extracting(RecordDetail::id)
                .containsExactly(recent.getId(), old.getId());
    }

    @Test
    void historyPaginatesAcrossAllDatesWithoutRepeatingRecords() {
        // given: 단일 페이지 크기를 넘는 26일의 메인 기록
        Child child = child("이력 페이지", ChildStatus.ACTIVE);
        for (int day = 0; day < 26; day++) {
            stored(child, TODAY.minusDays(day), FREESTYLE, 50, 80_000 + day * 10);
        }

        // when: 첫 페이지와 다음 페이지를 조회
        var first = recordService.findHistory(0);
        var second = recordService.findHistory(1);

        // then: 최신 25건과 남은 1건이 중복 없이 나뉘고 전체 건수는 유지
        assertThat(first.getContent()).hasSize(25);
        assertThat(second.getContent()).singleElement()
                .satisfies(record -> assertThat(record.measuredOn()).isEqualTo(TODAY.minusDays(25)));
        assertThat(first.getTotalElements()).isEqualTo(26);
        assertThat(first.getContent()).extracting(RecordDetail::id)
                .doesNotContain(second.getContent().getFirst().id());
    }

    @Test
    void historyDateFilterMatchesOnlyTheSelectedMeasurementDay() {
        // given: 선택일 전날·당일·다음 날에 각각 저장된 기록
        Child child = child("날짜 검색", ChildStatus.ACTIVE);
        LocalDate selectedDate = TODAY.minusDays(1);
        stored(child, selectedDate.minusDays(1), FREESTYLE, 50, 80_000);
        SwimRecord selected = stored(child, selectedDate, FREESTYLE, 50, 79_000);
        stored(child, selectedDate.plusDays(1), FREESTYLE, 50, 78_000);

        // when: 측정일만 지정해 이력을 검색
        var history = recordService.findHistory(0, selectedDate, null, null, null);

        // then: 날짜 범위를 넓히지 않고 정확히 해당 날짜의 기록만 반환
        assertThat(history.getContent()).extracting(RecordDetail::id).containsExactly(selected.getId());
        assertThat(history.getTotalElements()).isEqualTo(1);
    }

    @Test
    void historyNameFilterTrimsWhitespaceAndIncludesOldInactiveStudentRecords() {
        // given: 이름 일부가 같은 활성·비활성 학생과 일치하지 않는 다른 학생
        Child active = child("김수영", ChildStatus.ACTIVE);
        Child inactive = child("이수영", ChildStatus.INACTIVE);
        Child other = child("박수진", ChildStatus.ACTIVE);
        SwimRecord old = stored(inactive, TODAY.minusMonths(6), FREESTYLE, 50, 80_000);
        SwimRecord recent = stored(active, TODAY, FREESTYLE, 50, 79_000);
        stored(other, TODAY, FREESTYLE, 50, 78_000);

        // when: 이름 일부 앞뒤에 공백과 탭을 넣어 검색
        var history = recordService.findHistory(0, null, "  수영\t", null, null);

        // then: 부분 이름으로 전기간을 검색하고 비활성 학생의 과거 기록도 포함
        assertThat(history.getContent()).extracting(RecordDetail::id)
                .containsExactly(recent.getId(), old.getId());
        assertThat(history.getContent().getLast().childStatus()).isEqualTo(ChildStatus.INACTIVE);
    }

    @Test
    void historyDistanceFilterDoesNotRestrictMeasurementDayOrStroke() {
        // given: 같은 거리의 서로 다른 날짜·영법 기록과 다른 거리 기록
        Child child = child("거리 검색", ChildStatus.ACTIVE);
        SwimRecord old = stored(child, TODAY.minusMonths(6), BACKSTROKE, 100, 80_000);
        SwimRecord recent = stored(child, TODAY, FREESTYLE, 100, 79_000);
        stored(child, TODAY, FREESTYLE, 50, 40_000);

        // when: 거리 100m만 지정해 이력을 검색
        var history = recordService.findHistory(0, null, null, 100, null);

        // then: 선택한 거리의 모든 날짜·영법 기록만 반환
        assertThat(history.getContent()).extracting(RecordDetail::id)
                .containsExactly(recent.getId(), old.getId());
    }

    @Test
    void historyStrokeFilterDoesNotRestrictMeasurementDayOrDistance() {
        // given: 같은 영법의 서로 다른 날짜·거리 기록과 다른 영법 기록
        Child child = child("영법 검색", ChildStatus.ACTIVE);
        SwimRecord old = stored(child, TODAY.minusMonths(6), BACKSTROKE, 100, 80_000);
        SwimRecord recent = stored(child, TODAY, BACKSTROKE, 50, 40_000);
        stored(child, TODAY, FREESTYLE, 50, 39_000);

        // when: 배영만 지정해 이력을 검색
        var history = recordService.findHistory(0, null, null, null, BACKSTROKE);

        // then: 선택한 영법의 모든 날짜·거리 기록만 반환
        assertThat(history.getContent()).extracting(RecordDetail::id)
                .containsExactly(recent.getId(), old.getId());
    }

    @Test
    void historyCombinesAllFourFiltersWithAnd() {
        // given: 네 조건에 모두 맞는 기록과 조건 하나씩이 다른 네 기록
        Child target = child("김수영", ChildStatus.ACTIVE);
        Child other = child("이수진", ChildStatus.ACTIVE);
        SwimRecord match = stored(target, TODAY, BACKSTROKE, 100, 80_000);
        stored(target, TODAY.minusDays(1), BACKSTROKE, 100, 80_000);
        stored(other, TODAY, BACKSTROKE, 100, 80_000);
        stored(target, TODAY, BACKSTROKE, 50, 40_000);
        stored(target, TODAY, FREESTYLE, 100, 79_000);

        // when: 측정일·부분 이름·거리·영법을 함께 지정
        var history = recordService.findHistory(0, TODAY, " 수영 ", 100, BACKSTROKE);

        // then: 어느 한 조건만 맞는 기록을 섞지 않고 모든 조건의 교집합만 반환
        assertThat(history.getContent()).extracting(RecordDetail::id).containsExactly(match.getId());
        assertThat(history.getTotalElements()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"%", "_", "!", "!%_", "\\", "'"})
    void historyNameSearchTreatsPatternCharactersAsLiteralText(String text) {
        // given: 특수 문자가 실제로 포함된 이름과 포함되지 않은 이름의 기록
        Child literal = child("이름" + text + "포함", ChildStatus.ACTIVE);
        Child other = child("이름일반포함", ChildStatus.ACTIVE);
        SwimRecord match = stored(literal, TODAY, FREESTYLE, 50, 80_000);
        stored(other, TODAY, FREESTYLE, 50, 79_000);

        // when: LIKE 와일드카드·이스케이프·따옴표 문자를 이름 조건으로 검색
        var history = recordService.findHistory(0, null, text, null, null);

        // then: 와일드카드 확장이나 SQL 구문 해석 없이 실제 문자가 있는 이름만 일치
        assertThat(history.getContent()).extracting(RecordDetail::id).containsExactly(match.getId());
    }

    @Test
    void blankHistoryNameFilterReturnsAllRecords() {
        // given: 서로 다른 학생의 날짜·영법·거리가 다른 두 기록
        Child first = child("첫 검색 학생", ChildStatus.ACTIVE);
        Child second = child("둘째 검색 학생", ChildStatus.INACTIVE);
        SwimRecord old = stored(first, TODAY.minusMonths(6), FREESTYLE, 25, 40_000);
        SwimRecord recent = stored(second, TODAY, BACKSTROKE, 100, 80_000);

        // when: 다른 조건 없이 공백뿐인 이름을 검색
        var history = recordService.findHistory(0, null, " \t ", null, null);

        // then: 빈 이름은 검색 미지정으로 처리하여 전체 기록을 반환
        assertThat(history.getContent()).extracting(RecordDetail::id)
                .containsExactly(recent.getId(), old.getId());
    }

    @Test
    void filteredHistoryPaginatesWithMatchingTotalAndStableNewestOrdering() {
        // given: 검색에 맞는 27건과 이름·거리·영법이 다른 제외 대상 기록
        Child firstChild = child("검색 대상 가", ChildStatus.ACTIVE);
        Child secondChild = child("검색 대상 나", ChildStatus.INACTIVE);
        Child otherChild = child("제외 학생", ChildStatus.ACTIVE);
        List<Long> datedIds = new ArrayList<>();
        for (int day = 0; day < 26; day++) {
            datedIds.add(stored(firstChild, TODAY.minusDays(day), FREESTYLE, 50, 80_000).getId());
        }
        SwimRecord sameDayLaterId = stored(secondChild, TODAY, FREESTYLE, 50, 81_000);
        stored(otherChild, TODAY, FREESTYLE, 50, 80_000);
        stored(firstChild, TODAY, FREESTYLE, 25, 40_000);
        stored(firstChild, TODAY, BACKSTROKE, 50, 80_000);

        // when: 같은 검색 조건으로 첫 페이지·둘째 페이지·범위 밖 페이지를 조회
        var first = recordService.findHistory(0, null, "검색 대상", 50, FREESTYLE);
        var second = recordService.findHistory(1, null, "검색 대상", 50, FREESTYLE);
        var beyond = recordService.findHistory(2, null, "검색 대상", 50, FREESTYLE);

        // then: 필터된 27건만 세고 날짜·ID 내림차순 25건씩 중복 없이 구분
        List<Long> expectedFirst = new ArrayList<>(List.of(sameDayLaterId.getId()));
        expectedFirst.addAll(datedIds.subList(0, 24));
        assertThat(first.getContent()).extracting(RecordDetail::id).containsExactlyElementsOf(expectedFirst);
        assertThat(second.getContent()).extracting(RecordDetail::id)
                .containsExactly(datedIds.get(24), datedIds.get(25));
        assertThat(beyond.getContent()).isEmpty();
        assertThat(List.of(first, second, beyond)).allSatisfy(page -> {
            assertThat(page.getTotalElements()).isEqualTo(27);
            assertThat(page.getTotalPages()).isEqualTo(2);
        });
    }

    @Test
    void futureHistoryDateIsAValidEmptySearchRatherThanAWriteValidationError() {
        // given: 오늘 측정한 기존 기록과 아직 기록이 없는 내일 날짜
        Child child = child("미래 날짜 검색", ChildStatus.ACTIVE);
        stored(child, TODAY, FREESTYLE, 50, 80_000);

        // when: 검색 조건으로 내일을 지정
        var history = recordService.findHistory(0, TODAY.plusDays(1), null, null, null);

        // then: 저장용 미래 날짜 제한을 적용하지 않고 빈 검색 결과를 반환
        assertThat(history.getContent()).isEmpty();
        assertThat(history.getTotalElements()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0999-12-31", "+10000-01-01"})
    void historyRejectsDatesOutsideDatabaseRange(String date) {
        // given: MySQL DATE가 지원하는 1000~9999년 범위를 벗어난 검색 날짜
        LocalDate measuredOn = LocalDate.parse(date);

        // when: 지원하지 않는 날짜로 이력을 검색
        // then: DB 바인딩 오류 대신 일관된 입력 검증 오류를 반환
        assertThatThrownBy(() -> recordService.findHistory(0, measuredOn, null, null, null))
                .isInstanceOfSatisfying(SwimRecordValidationException.class,
                        error -> assertThat(error.getReason()).isEqualTo(INVALID_INPUT));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 30, 400})
    void historyRejectsUnsupportedDistanceFilters(int distanceM) {
        // given: 기록 기능에서 지원하지 않는 거리 검색 조건

        // when: 미지원 거리로 이력을 검색
        // then: 빈 목록으로 숨기지 않고 입력 검증 오류를 반환
        assertThatThrownBy(() -> recordService.findHistory(0, null, null, distanceM, null))
                .isInstanceOfSatisfying(SwimRecordValidationException.class,
                        error -> assertThat(error.getReason()).isEqualTo(INVALID_INPUT));
    }

    @Test
    void historyRejectsNamesLongerThanOneHundredCharacters() {
        // given: 학생 이름의 저장 길이를 초과한 101자 검색어
        String childName = "가".repeat(101);

        // when: 너무 긴 이름으로 이력을 검색
        // then: 학생 이름 원문을 예외에 포함하지 않고 입력 오류를 반환
        assertThatThrownBy(() -> recordService.findHistory(0, null, childName, null, null))
                .isInstanceOfSatisfying(SwimRecordValidationException.class, error -> {
                    assertThat(error.getReason()).isEqualTo(INVALID_INPUT);
                    assertThat(error.getMessage()).doesNotContain(childName);
                });
    }

    @Test
    void historyAllowsMaximumLengthStudentNameAfterTrimming() {
        // given: 저장 가능한 최대 길이인 100자 이름을 가진 학생의 기록
        String childName = "가".repeat(100);
        Child child = child(childName, ChildStatus.ACTIVE);
        SwimRecord match = stored(child, TODAY, FREESTYLE, 50, 80_000);

        // when: 100자 이름의 앞뒤에 공백을 붙여 이력을 검색
        var history = recordService.findHistory(0, null, " " + childName + " ", null, null);

        // then: 검색어 공백을 제거한 길이를 검증하여 정상 기록을 반환
        assertThat(history.getContent()).extracting(RecordDetail::id).containsExactly(match.getId());
    }

    @Test
    void historyRejectsNegativePageNumbers() {
        // given: 페이지 번호는 0부터 시작하는 이력 검색

        // when: 음수 페이지 번호로 검색
        // then: 페이징 객체 생성 전에 일관된 입력 검증 오류를 반환
        assertThatThrownBy(() -> recordService.findHistory(-1, null, null, null, null))
                .isInstanceOfSatisfying(SwimRecordValidationException.class,
                        error -> assertThat(error.getReason()).isEqualTo(INVALID_INPUT));
    }

    @Test
    void concurrentFirstBatchesCreateOnlyOneRecordAndRejectStaleRequest() throws Exception {
        // given: 같은 학생·날짜·종목의 빈 화면을 저장하려는 관리자와 강사
        Child child = child("동시 신규", ChildStatus.ACTIVE);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        // when: 서로 다른 시간을 같은 새 조합으로 동시에 저장
        Future<Boolean> first = executor.submit(() -> saveAfterSignal(start, admin.getId(),
                batch(TODAY, FREESTYLE, 50, entry(child, 80_000))));
        Future<Boolean> second = executor.submit(() -> saveAfterSignal(start, coach.getId(),
                batch(TODAY, FREESTYLE, 50, entry(child, 81_000))));
        start.countDown();
        List<Boolean> outcomes;
        try {
            outcomes = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        // then: 한 요청만 성공하고 후속 요청은 임의 덮어쓰기 없이 충돌 처리
        assertThat(outcomes).containsExactlyInAnyOrder(true, false);
        assertThat(recordRepository.count()).isEqualTo(1);
    }

    @Test
    void concurrentEditsFromSameVersionKeepOneWinnerWithoutLostUpdate() throws Exception {
        // given: 같은 기존 기록 버전을 읽은 두 사용자
        Child child = child("동시 수정", ChildStatus.ACTIVE);
        SwimRecord stored = stored(child, TODAY, FREESTYLE, 50, 80_120);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        // when: 같은 버전으로 서로 다른 시간을 동시에 저장
        Future<Boolean> first = executor.submit(() -> saveAfterSignal(start, admin.getId(),
                batch(TODAY, FREESTYLE, 50, existing(stored, 79_000))));
        Future<Boolean> second = executor.submit(() -> saveAfterSignal(start, coach.getId(),
                batch(TODAY, FREESTYLE, 50, existing(stored, 78_000))));
        start.countDown();
        List<Boolean> outcomes;
        try {
            outcomes = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        // then: 한 수정만 반영하며 다른 요청은 최신 값을 덮어쓰지 못함
        assertThat(outcomes).containsExactlyInAnyOrder(true, false);
        assertThat(recordService.find(stored.getId()).elapsedMs()).isIn(79_000, 78_000);
        assertThat(recordService.find(stored.getId()).version()).isEqualTo(stored.getVersion() + 1);
    }

    @Test
    void creationWaitsForChildStatusLockAndRejectsCommittedInactiveState() throws Exception {
        // given: 학생 상태 변경 트랜잭션이 먼저 학생 행 잠금을 획득
        Child child = child("상태 전환 경합", ChildStatus.ACTIVE);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch saveStarted = new CountDownLatch(1);
        CountDownLatch commitStatus = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        // when: 비활성 전환 잠금 중 신규 저장을 시작한 뒤 상태 변경을 커밋
        Future<?> statusChange = executor.submit(() -> transactionTemplate.executeWithoutResult(status -> {
            Child lockedChild = childRepository.findByIdForUpdate(child.getId()).orElseThrow();
            lockedChild.changeBasicInformation(lockedChild.getName(), ChildStatus.INACTIVE,
                    lockedChild.getSwimLevel());
            locked.countDown();
            await(commitStatus);
        }));
        assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
        Future<?> save = executor.submit(() -> {
            saveStarted.countDown();
            assertThatThrownBy(() -> recordService.saveBatch(admin.getId(),
                    batch(TODAY, FREESTYLE, 50, entry(child, 80_000))))
                    .isInstanceOfSatisfying(SwimRecordValidationException.class,
                            error -> assertThat(error.getReason()).isEqualTo(INACTIVE_CHILD));
        });
        try {
            assertThat(saveStarted.await(5, TimeUnit.SECONDS)).isTrue();
            commitStatus.countDown();
            statusChange.get(10, TimeUnit.SECONDS);
            save.get(10, TimeUnit.SECONDS);
        } finally {
            commitStatus.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        // then: 조회 당시 ACTIVE였더라도 커밋된 INACTIVE를 재검증해 신규 기록 없음
        assertThat(recordRepository.count()).isZero();
        assertThat(childRepository.findById(child.getId()).orElseThrow().getStatus())
                .isEqualTo(ChildStatus.INACTIVE);
    }

    private void enrollOn(LocalDate date, Child... children) {
        RecurringLesson lesson = lessonRepository.saveAndFlush(RecurringLesson.create(
                TODAY.minusMonths(1), LocalTime.of(17, 0), Set.of(date.getDayOfWeek())));
        for (Child child : children) {
            participationRepository.saveAndFlush(RecurringLessonParticipation.create(
                    lesson, child.getId(), TODAY.minusMonths(1), null));
        }
    }

    private Child child(String name, ChildStatus status) {
        return childRepository.saveAndFlush(Child.create(parent, name, status, SwimLevel.UNASSESSED));
    }

    private SwimRecord stored(Child child, LocalDate date, SwimStroke stroke, int distance, int time) {
        return recordRepository.saveAndFlush(SwimRecord.create(child.getId(), date, stroke,
                distance, time, admin.getId()));
    }

    private void setStatus(Child child, ChildStatus status) {
        transactionTemplate.executeWithoutResult(transaction -> {
            Child locked = childRepository.findByIdForUpdate(child.getId()).orElseThrow();
            locked.changeBasicInformation(locked.getName(), status, locked.getSwimLevel());
        });
    }

    private static BatchCommand batch(LocalDate date, SwimStroke stroke, int distance, Entry... entries) {
        return new BatchCommand(date, stroke, distance, List.of(entries));
    }

    private static Entry entry(Child child, Integer elapsedMs) {
        return new Entry(child.getId(), null, null, elapsedMs);
    }

    private static Entry existing(SwimRecord record, Integer elapsedMs) {
        return new Entry(record.getChildId(), record.getId(), record.getVersion(), elapsedMs);
    }

    private boolean saveAfterSignal(CountDownLatch start, long actorId, BatchCommand command)
            throws InterruptedException {
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("concurrent record test did not start in time");
        }
        try {
            recordService.saveBatch(actorId, command);
            return true;
        } catch (SwimRecordValidationException error) {
            assertThat(error.getReason()).isEqualTo(STALE_RECORD);
            return false;
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("child status test did not release the transaction");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean
        @Primary
        Clock recordTestClock() {
            return Clock.fixed(Instant.parse("2026-09-02T16:00:00Z"), ZoneOffset.UTC);
        }
    }
}
