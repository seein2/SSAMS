package com.ssams.swim.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.child.application.ChildRecordSelectionService.Option;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonRepository;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.swim.application.IntervalRecordService.BatchCommand;
import com.ssams.swim.application.IntervalRecordService.RecordDetail;
import com.ssams.swim.application.IntervalRecordService.UpdateCommand;
import com.ssams.swim.domain.IntervalStroke;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import com.ssams.swim.repository.IntervalRecordRepository;
import com.ssams.swim.repository.IntervalRecordSubmissionRepository;
import com.ssams.swim.repository.SwimRecordRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.ssams.swim.application.SwimRecordValidationException.Reason.*;
import static com.ssams.swim.domain.IntervalStroke.FREESTYLE_KICK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;

@Import({TestcontainersConfiguration.class, IntervalRecordServiceIntegrationTest.FixedClockConfiguration.class})
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "ssams.schedule.official-holiday.service-key="
})
class IntervalRecordServiceIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 3);

    @Autowired IntervalRecordService service;
    @MockitoSpyBean IntervalRecordRepository records;
    @MockitoSpyBean IntervalRecordSubmissionRepository submissions;
    @Autowired SwimRecordRepository mainRecords;
    @Autowired SwimRecordService mainService;
    @MockitoSpyBean ChildRepository children;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired RecurringLessonRepository lessons;
    @Autowired RecurringLessonParticipationRepository participations;

    private AppUser admin;
    private AppUser coach;
    private AppUser parent;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM interval_record");
        jdbc.update("DELETE FROM interval_record_submission");
        jdbc.update("DELETE FROM swim_record");
        jdbc.update("DELETE FROM account_invitation");
        children.deleteAllInBatch();
        users.deleteAllInBatch();
        admin = users.saveAndFlush(AppUser.createAdmin("interval-admin", "{noop}password", "관리자"));
        coach = users.saveAndFlush(AppUser.createCoach("interval-coach", "{noop}password", "강사"));
        parent = users.saveAndFlush(AppUser.createInvitedParent("학부모", null, null));
    }

    @Test
    void todayUsesKoreanDateAcrossUtcMidnightBoundary() {
        // given: UTC 9월 2일 16시여서 한국 날짜는 9월 3일인 시계

        // when: 인터벌 수행일 기본값을 조회
        LocalDate today = service.today();

        // then: UTC 날짜가 아닌 한국 업무 날짜를 반환
        assertThat(today).isEqualTo(TODAY);
    }

    @Test
    @Transactional
    void studentsWithLessonsComeFirstWhileNameAndIdOrderAndActiveEligibilityRemain() {
        // given: 이름순으로 앞선 비수강생과 동명이인 수강생 두 명, 비활성 수강생
        Child other = child("가학생", ChildStatus.ACTIVE);
        Child first = child("나학생", ChildStatus.ACTIVE);
        Child second = child("나학생", ChildStatus.ACTIVE);
        Child inactive = child("비활성", ChildStatus.INACTIVE);
        RecurringLesson lesson = lessons.saveAndFlush(RecurringLesson.create(TODAY.minusMonths(1),
                LocalTime.of(16, 0), Set.of(TODAY.getDayOfWeek())));
        for (Child student : List.of(second, first, inactive)) {
            participations.saveAndFlush(RecurringLessonParticipation.create(lesson, student.getId(), TODAY, null));
        }

        // when: 해당 수업일의 인터벌 입력 학생을 조회
        List<Option> students = service.findStudents(TODAY);

        // then: 수강생을 이름·ID 순으로 먼저 표시하고 비수강생도 유지하되 비활성 학생은 제외
        assertThat(students).extracting(Option::id).containsExactly(first.getId(), second.getId(), other.getId());
    }

    @Test
    @Transactional
    void changingToADateWithoutLessonsRestoresTheExistingNameOrder() {
        // given: 오늘만 수강 중인 이름순 두 번째 학생과 비수강생
        Child other = child("가학생", ChildStatus.ACTIVE);
        Child enrolled = child("나학생", ChildStatus.ACTIVE);
        RecurringLesson lesson = lessons.saveAndFlush(RecurringLesson.create(TODAY.minusMonths(1),
                LocalTime.of(16, 0), Set.of(TODAY.getDayOfWeek())));
        participations.saveAndFlush(RecurringLessonParticipation.create(lesson, enrolled.getId(), TODAY, null));

        // when: 수업일과 수업 없는 전날의 인터벌 입력 학생을 조회
        List<Option> onLessonDate = service.findStudents(TODAY);
        List<Option> withoutLessons = service.findStudents(TODAY.minusDays(1));

        // then: 요청 날짜에 맞춰 우선순위가 바뀌며 수업 없는 날에는 기존 이름순 명단을 반환
        assertThat(onLessonDate).extracting(Option::id).containsExactly(enrolled.getId(), other.getId());
        assertThat(withoutLessons).extracting(Option::id).containsExactly(other.getId(), enrolled.getId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0999-12-31", "+10000-01-01", "2026-09-04"})
    void studentLookupRejectsDatesOutsideTheRecordInputRange(String date) {
        // given: 저장 가능한 범위를 벗어나거나 오늘보다 미래인 수행일
        LocalDate performedOn = LocalDate.parse(date);

        // when: 잘못된 수행일의 학생 우선순위를 조회
        // then: 날짜 범위 또는 미래 날짜 오류로 조회를 거부
        assertReason(() -> service.findStudents(performedOn), performedOn.getYear() == 2026 ? FUTURE_DATE : INVALID_INPUT);
    }

    @Test
    void sharedTrainingCreatesIndependentRowsForEverySelectedActiveChild() {
        // given: 자유형 발차기 50m·1:20·5회를 수행한 ACTIVE 학생 두 명
        Child first = child("첫 학생", ChildStatus.ACTIVE);
        Child second = child("둘째 학생", ChildStatus.ACTIVE);

        // when: 강사가 공통 훈련 조건과 두 학생을 일괄 등록
        int created = service.saveBatch(coach.getId(), batch(token(), first.getId(), second.getId()));

        // then: 각 학생에게 독립 ID와 동일 조건을 저장하고 최초 입력자는 강사
        assertThat(created).isEqualTo(2);
        assertThat(records.findAll()).hasSize(2).allSatisfy(record -> {
            assertThat(record.getPerformedOn()).isEqualTo(TODAY);
            assertThat(record.getStroke()).isEqualTo(FREESTYLE_KICK);
            assertThat(record.getDistanceM()).isEqualTo(50);
            assertThat(record.getTargetIntervalMs()).isEqualTo(80_000);
            assertThat(record.getPlannedRepetitions()).isEqualTo(5);
            assertThat(record.getCreatedBy()).isEqualTo(coach.getId());
        });
        assertThat(service.findHistory(0, null, "", null, null).getContent())
                .extracting(RecordDetail::childId).containsExactlyInAnyOrder(first.getId(), second.getId());
    }

    @Test
    void everySupportedStrokeAndDistanceStoresWithoutCreatingMainRecords() {
        // given: 여덟 인터벌 종목과 네 거리를 수행한 ACTIVE 학생
        Child student = child("모든 훈련", ChildStatus.ACTIVE);

        // when: 32개 지원 조합을 서로 다른 제출로 등록
        for (IntervalStroke stroke : IntervalStroke.values()) {
            for (int distance : List.of(25, 50, 100, 200)) {
                service.saveBatch(admin.getId(), new BatchCommand(token(), TODAY, stroke,
                        distance, 1_000, 1, List.of(student.getId())));
            }
        }

        // then: 여덟 인터벌 종목의 모든 조합은 저장되고 메인 기록은 생성되지 않음
        assertThat(IntervalStroke.values()).hasSize(8);
        assertThat(records.count()).isEqualTo(32);
        assertThat(mainRecords.count()).isZero();
    }

    @Test
    void sameSubmissionReplayDoesNotAddRowsEvenAfterStudentBecomesInactive() {
        // given: 성공한 제출 이후 대상 학생이 INACTIVE로 바뀐 상태
        Child student = child("재전송 학생", ChildStatus.ACTIVE);
        BatchCommand command = batch(token(), student.getId());
        service.saveBatch(admin.getId(), command);
        setStatus(student, ChildStatus.INACTIVE);

        // when: 같은 인증 사용자와 같은 제출을 다시 전송
        int created = service.saveBatch(admin.getId(), command);

        // then: 이미 완료된 요청을 정상 no-op로 처리하며 기록과 제출 표식은 한 건
        assertThat(created).isZero();
        assertThat(records.count()).isEqualTo(1);
        assertThat(receiptCount()).isEqualTo(1);
    }

    @Test
    void newSubmissionWithIdenticalTrainingAddsAnotherIndependentRecord() {
        // given: 같은 학생·수행일·종목·거리·주기·횟수가 이미 등록된 상태
        Child student = child("복수 훈련", ChildStatus.ACTIVE);
        service.saveBatch(admin.getId(), batch(token(), student.getId()));

        // when: 새로운 제출로 동일한 조건의 별개 훈련을 등록
        int created = service.saveBatch(admin.getId(), batch(token(), student.getId()));

        // then: 업무 값이 같아도 병합하지 않고 두 독립 기록을 보존
        assertThat(created).isEqualTo(1);
        assertThat(records.count()).isEqualTo(2);
        assertThat(service.findHistory(0, TODAY, "복수", 50, FREESTYLE_KICK).getContent())
                .extracting(RecordDetail::id).doesNotHaveDuplicates().hasSize(2);
    }

    @Test
    void reorderedStudentsAreTheSameSubmissionRatherThanAnotherTraining() {
        // given: 두 학생의 집합을 저장한 성공 제출
        Child first = child("순서 첫 학생", ChildStatus.ACTIVE);
        Child second = child("순서 둘째 학생", ChildStatus.ACTIVE);
        String token = token();
        service.saveBatch(admin.getId(), batch(token, first.getId(), second.getId()));

        // when: 동일 토큰과 같은 학생 집합의 순서만 뒤집어 전송
        int created = service.saveBatch(admin.getId(), batch(token, second.getId(), first.getId()));

        // then: 정규화된 집합으로 같은 요청을 판별해 추가 저장 없음
        assertThat(created).isZero();
        assertThat(records.count()).isEqualTo(2);
    }

    @Test
    void changedStudentSetConflictsWithCompletedSubmission() {
        // given: 첫 학생을 대상으로 이미 완료된 제출
        Child first = child("원래 선택", ChildStatus.ACTIVE);
        Child other = child("변경한 선택", ChildStatus.ACTIVE);
        String token = token();
        service.saveBatch(admin.getId(), batch(token, first.getId()));

        // when: 같은 토큰의 대상 학생을 다른 학생으로 바꿔 제출
        // then: 다른 요청임을 알리고 새 대상에게 기록을 저장하지 않음
        assertReason(() -> service.saveBatch(admin.getId(), batch(token, other.getId())), SUBMISSION_CONFLICT);
        assertThat(records.findAll()).singleElement()
                .satisfies(record -> assertThat(record.getChildId()).isEqualTo(first.getId()));
    }

    @Test
    void completedSubmissionWithChangedPayloadIsRejectedWithoutAddingTraining() {
        // given: 5회 훈련을 저장한 성공 제출 토큰
        Child student = child("변조 제출", ChildStatus.ACTIVE);
        String token = token();
        service.saveBatch(admin.getId(), batch(token, student.getId()));

        // when: 같은 토큰으로 계획 횟수만 6회로 바꿔 재전송
        // then: 다른 내용 재사용은 충돌이며 원본 5회 기록만 유지
        assertReason(() -> service.saveBatch(admin.getId(), new BatchCommand(token, TODAY,
                FREESTYLE_KICK, 50, 80_000, 6, List.of(student.getId()))), SUBMISSION_CONFLICT);
        assertThat(records.findAll()).singleElement()
                .satisfies(record -> assertThat(record.getPlannedRepetitions()).isEqualTo(5));
    }

    @Test
    void differentActorCannotReuseAnotherActorsCompletedSubmissionToken() {
        // given: 관리자가 성공적으로 저장한 제출 토큰
        Child student = child("사용자 경계", ChildStatus.ACTIVE);
        BatchCommand command = batch(token(), student.getId());
        service.saveBatch(admin.getId(), command);

        // when: 강사가 다른 사용자의 제출 토큰을 같은 내용으로 재사용
        // then: 사용자 경계를 넘는 토큰 재사용은 충돌이며 추가 기록 없음
        assertReason(() -> service.saveBatch(coach.getId(), command), SUBMISSION_CONFLICT);
        assertThat(records.count()).isEqualTo(1);
    }

    @Test
    void deletingAllBatchRowsDoesNotLetOldSubmissionRecreateThem() {
        // given: 성공한 제출에서 생성된 유일한 기록을 관리자가 물리 삭제
        Child student = child("삭제 후 재전송", ChildStatus.ACTIVE);
        BatchCommand command = batch(token(), student.getId());
        service.saveBatch(admin.getId(), command);
        RecordDetail record = onlyRecord();
        service.delete(admin.getId(), record.id(), record.childId(), record.version());

        // when: 삭제 전에 성공한 원래 제출이 다시 도착
        int created = service.saveBatch(admin.getId(), command);

        // then: 완료 표식이 남아 삭제한 행을 되살리지 않음
        assertThat(created).isZero();
        assertThat(records.count()).isZero();
        assertThat(receiptCount()).isEqualTo(1);
    }

    @Test
    void oneInactiveStudentRollsBackWholeBatchAndReceiptCanBeRetriedAfterCorrection() {
        // given: ACTIVE 학생과 신규 누락 기록도 입력할 수 없는 INACTIVE 학생
        Child active = child("활성 학생", ChildStatus.ACTIVE);
        Child inactive = child("비활성 학생", ChildStatus.INACTIVE);
        String token = token();
        BatchCommand invalid = new BatchCommand(token, TODAY.minusDays(1), FREESTYLE_KICK,
                50, 80_000, 5, List.of(active.getId(), inactive.getId()));

        // when: 두 학생을 함께 등록하려다 실패한 후 같은 토큰의 학생 선택을 바로잡아 재제출
        assertReason(() -> service.saveBatch(admin.getId(), invalid), INACTIVE_CHILD);
        assertThat(records.count()).isZero();
        assertThat(receiptCount()).isZero();
        int created = service.saveBatch(admin.getId(), batch(token, active.getId()));

        // then: 실패 당시 일부 저장/토큰 소비가 없었으므로 수정한 제출 전체가 정상 저장
        assertThat(created).isEqualTo(1);
        assertThat(records.findAll()).singleElement()
                .satisfies(record -> assertThat(record.getChildId()).isEqualTo(active.getId()));
    }

    @Test
    void nonexistentStudentRejectsAllOtherwiseValidSelections() {
        // given: 실제 ACTIVE 학생과 존재하지 않는 학생 ID가 섞인 선택
        Child active = child("존재하는 학생", ChildStatus.ACTIVE);

        // when: 두 학생을 하나의 제출로 등록
        // then: 실제 학생에게도 일부 기록을 남기지 않고 제출 표식도 롤백
        assertReason(() -> service.saveBatch(admin.getId(), batch(token(), active.getId(), 999_999L)),
                INVALID_STUDENT);
        assertThat(records.count()).isZero();
        assertThat(receiptCount()).isZero();
    }

    @Test
    void duplicatedStudentWithinOneSubmissionIsNotSilentlyDeduplicated() {
        // given: 같은 ACTIVE 학생 ID가 한 제출 안에 두 번 포함된 요청
        Child student = child("중복 선택", ChildStatus.ACTIVE);

        // when: 중복 학생 목록을 그대로 등록
        // then: 중복을 합쳐 저장하지 않고 전체 요청을 검증 오류로 거부
        assertReason(() -> service.saveBatch(admin.getId(), batch(token(), student.getId(), student.getId())),
                INVALID_INPUT);
        assertThat(records.count()).isZero();
        assertThat(receiptCount()).isZero();
    }

    @Test
    void emptyStudentSelectionIsRejectedWithoutConsumingSubmission() {
        // given: 공통 조건만 있고 학생을 고르지 않은 요청

        // when: 빈 학생 목록으로 등록
        // then: 아무 기록이나 제출 표식도 만들지 않고 요청을 거부
        assertReason(() -> service.saveBatch(admin.getId(), batch(token())), INVALID_INPUT);
        assertThat(records.count()).isZero();
        assertThat(receiptCount()).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1_000, 1, 80_001, Integer.MAX_VALUE})
    void intervalMustBePositiveWholeSecondWithinIntegerStorage(int intervalMs) {
        // given: 양수 1000ms 배수 저장 계약을 위반한 주기
        Child student = child("잘못된 주기", ChildStatus.ACTIVE);

        // when: 밀리초 형식의 공통 조건을 서비스에 직접 전달
        // then: 웹 파서를 우회해도 저장 전에 계약 위반을 거부
        assertReason(() -> service.saveBatch(admin.getId(), new BatchCommand(token(), TODAY,
                FREESTYLE_KICK, 50, intervalMs, 5, List.of(student.getId()))), INVALID_INPUT);
        assertThat(records.count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, Integer.MIN_VALUE})
    void plannedRepetitionsMustBePositive(int repetitions) {
        // given: 계획 횟수의 양의 정수 계약에 맞지 않는 입력
        Child student = child("횟수 검증", ChildStatus.ACTIVE);

        // when: 잘못된 계획 횟수로 일괄 등록
        // then: 일부 저장 없이 입력을 거부
        assertReason(() -> service.saveBatch(admin.getId(), new BatchCommand(token(), TODAY,
                FREESTYLE_KICK, 50, 80_000, repetitions, List.of(student.getId()))), INVALID_INPUT);
        assertThat(records.count()).isZero();
    }

    @Test
    void futurePerformedDateIsRejectedUsingKoreanToday() {
        // given: 한국 날짜 기준 내일 수행한 것으로 입력된 요청
        Child student = child("미래 훈련", ChildStatus.ACTIVE);

        // when: 아직 발생하지 않은 훈련을 저장
        // then: FUTURE_DATE 오류로 거부하고 제출도 소비하지 않음
        assertReason(() -> service.saveBatch(admin.getId(), new BatchCommand(token(), TODAY.plusDays(1),
                FREESTYLE_KICK, 50, 80_000, 5, List.of(student.getId()))), FUTURE_DATE);
        assertThat(records.count()).isZero();
        assertThat(receiptCount()).isZero();
    }

    @Test
    void coachCanEditInactiveExistingRecordWithoutChangingCreatorOrSiblingRow() {
        // given: 관리자가 일괄 등록한 두 학생 중 한 명이 비활성화된 기존 이력
        Child first = child("비활성 수정", ChildStatus.ACTIVE);
        Child second = child("변경하지 않을 행", ChildStatus.ACTIVE);
        service.saveBatch(admin.getId(), batch(token(), first.getId(), second.getId()));
        RecordDetail firstRecord = service.findHistory(0, null, "비활성", null, null).getContent().getFirst();
        setStatus(first, ChildStatus.INACTIVE);

        // when: 강사가 비활성 학생의 기존 한 행을 정정
        service.update(coach.getId(), firstRecord.id(), new UpdateCommand(first.getId(), firstRecord.version(),
                TODAY.minusDays(1), IntervalStroke.BACKSTROKE_KICK, 100, 90_000, 6));

        // then: 최초 입력자와 다른 학생 기록은 유지하고 정정한 행만 새 버전으로 저장
        var updated = records.findById(firstRecord.id()).orElseThrow();
        assertThat(updated.getCreatedBy()).isEqualTo(admin.getId());
        assertThat(updated.getVersion()).isGreaterThan(firstRecord.version());
        assertThat(updated.getTargetIntervalMs()).isEqualTo(90_000);
        assertThat(service.find(firstRecord.id()).childStatus()).isEqualTo(ChildStatus.INACTIVE);
        assertThat(records.findAll()).filteredOn(record -> record.getChildId() == second.getId())
                .singleElement().satisfies(record -> {
                    assertThat(record.getTargetIntervalMs()).isEqualTo(80_000);
                    assertThat(record.getPlannedRepetitions()).isEqualTo(5);
                });
    }

    @Test
    void administratorCanDeleteCoachRecordForInactiveChildWithoutDeletingSibling() {
        // given: 강사가 일괄 등록한 두 학생 기록과 이후 비활성화된 첫 학생
        Child first = child("삭제할 기록", ChildStatus.ACTIVE);
        Child second = child("남길 기록", ChildStatus.ACTIVE);
        service.saveBatch(coach.getId(), batch(token(), first.getId(), second.getId()));
        RecordDetail record = service.findHistory(0, null, "삭제할", null, null).getContent().getFirst();
        setStatus(first, ChildStatus.INACTIVE);

        // when: 관리자가 해당 비활성 학생 기록의 버전을 확인하고 삭제
        service.delete(admin.getId(), record.id(), first.getId(), record.version());

        // then: 해당 행만 물리 삭제하며 같은 배치의 둘째 학생 기록은 보존
        assertThat(records.existsById(record.id())).isFalse();
        assertThat(records.findAll()).singleElement()
                .satisfies(remaining -> assertThat(remaining.getChildId()).isEqualTo(second.getId()));
    }

    @Test
    void activeCoachCannotDeleteOwnIntervalRecordThroughApplicationService() {
        // given: 활성 강사가 직접 등록한 인터벌 기록
        Child student = child("강사 삭제 거부", ChildStatus.ACTIVE);
        service.saveBatch(coach.getId(), batch(token(), student.getId()));
        RecordDetail record = onlyRecord();

        // when: 작성자인 강사가 서비스에 직접 삭제를 요청
        // then: 삭제 권한을 거부하고 목표 주기와 버전을 보존
        assertThatThrownBy(() -> service.delete(coach.getId(), record.id(), student.getId(), record.version()))
                .isInstanceOf(AccessDeniedException.class);
        RecordDetail detail = service.find(record.id());
        assertThat(detail.targetIntervalMs()).isEqualTo(record.targetIntervalMs());
        assertThat(detail.version()).isEqualTo(record.version());
    }

    @Test
    void suspendedAdminCannotDeleteIntervalRecordThroughApplicationService() {
        // given: 인터벌 기록을 등록한 뒤 이용이 중지된 관리자
        Child student = child("중지 관리자 삭제 거부", ChildStatus.ACTIVE);
        service.saveBatch(admin.getId(), batch(token(), student.getId()));
        RecordDetail record = onlyRecord();
        admin.suspend();
        users.saveAndFlush(admin);

        // when: 중지된 관리자가 서비스에 직접 삭제를 요청
        // then: 현재 계정 상태를 확인해 거부하고 기록을 보존
        assertThatThrownBy(() -> service.delete(admin.getId(), record.id(), student.getId(), record.version()))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(records.existsById(record.id())).isTrue();
    }

    @Test
    void staleUpdateDoesNotOverwriteAnotherStaffMembersCorrection() {
        // given: 같은 버전을 읽은 뒤 강사가 먼저 주기를 변경
        Child student = child("동시 수정", ChildStatus.ACTIVE);
        service.saveBatch(admin.getId(), batch(token(), student.getId()));
        RecordDetail old = onlyRecord();
        service.update(coach.getId(), old.id(), update(old, 90_000));

        // when: 관리자가 화면에 남아 있던 이전 버전으로 다시 수정
        // then: 충돌을 반환하고 먼저 저장된 1:30을 유지
        assertReason(() -> service.update(admin.getId(), old.id(), update(old, 100_000)), STALE_RECORD);
        assertThat(service.find(old.id()).targetIntervalMs()).isEqualTo(90_000);
    }

    @Test
    void staleDeleteCannotRemoveAnUpdatedRecord() {
        // given: 삭제 확인 화면을 연 후 다른 사용자가 횟수/주기를 수정한 기록
        Child student = child("동시 삭제", ChildStatus.ACTIVE);
        service.saveBatch(admin.getId(), batch(token(), student.getId()));
        RecordDetail old = onlyRecord();
        service.update(coach.getId(), old.id(), update(old, 90_000));

        // when: 이전 버전으로 삭제를 확인
        // then: 최신 수정 내용을 지우지 않고 충돌 처리
        assertReason(() -> service.delete(admin.getId(), old.id(), old.childId(), old.version()), STALE_RECORD);
        assertThat(records.existsById(old.id())).isTrue();
    }

    @Test
    void deletedRecordIsNotRecreatedByStaleEdit() {
        // given: 수정 화면에서 조회한 기록을 다른 사용자가 이미 삭제
        Child student = child("삭제된 행", ChildStatus.ACTIVE);
        service.saveBatch(admin.getId(), batch(token(), student.getId()));
        RecordDetail old = onlyRecord();
        service.delete(admin.getId(), old.id(), old.childId(), old.version());

        // when: 오래된 수정 화면을 제출
        // then: 삭제된 행을 새로 만들지 않고 충돌 처리
        assertReason(() -> service.update(admin.getId(), old.id(), update(old, 90_000)), STALE_RECORD);
        assertThat(records.count()).isZero();
    }

    @Test
    void forgedRecordChildRelationshipIsRejected() {
        // given: 한 학생 기록 ID와 별개의 ACTIVE 학생 ID
        Child owner = child("실제 대상", ChildStatus.ACTIVE);
        Child other = child("변조 대상", ChildStatus.ACTIVE);
        service.saveBatch(admin.getId(), batch(token(), owner.getId()));
        RecordDetail record = onlyRecord();

        // when: 다른 학생 ID를 붙여 기존 기록을 수정
        // then: recordId-child 관계를 검증해 원본을 변경하지 않음
        assertReason(() -> service.update(coach.getId(), record.id(), new UpdateCommand(other.getId(),
                record.version(), TODAY, FREESTYLE_KICK, 50, 90_000, 6)), INVALID_RECORD);
        assertThat(service.find(record.id()).childId()).isEqualTo(owner.getId());
        assertThat(service.find(record.id()).targetIntervalMs()).isEqualTo(80_000);
    }

    @Test
    void intervalTargetsNeverEnterMainPersonalBest() {
        // given: 메인 자유형 50m PB가 1:10인 학생
        Child student = child("PB 분리", ChildStatus.ACTIVE);
        mainRecords.saveAndFlush(SwimRecord.create(student.getId(), TODAY, SwimStroke.FREESTYLE,
                50, 70_000, admin.getId()));

        // when: 같은 영법·거리의 짧은 출발 간격을 인터벌 목표로 등록
        service.saveBatch(admin.getId(), new BatchCommand(token(), TODAY, IntervalStroke.FREESTYLE,
                50, 30_000, 5, List.of(student.getId())));

        // then: 목표 주기를 실제 메인 시간으로 취급하지 않아 PB와 메인 행은 변화 없음
        assertThat(mainService.findPersonalBest(student.getId(), SwimStroke.FREESTYLE, 50)).isEqualTo(70_000);
        assertThat(mainRecords.count()).isEqualTo(1);
        assertThat(records.count()).isEqualTo(1);
    }

    @Test
    void parentCannotWriteEvenWhenCallingApplicationServiceDirectly() {
        // given: 활성화된 학부모 계정과 자녀
        parent.completeInvitation("interval-parent", "{noop}password");
        users.saveAndFlush(parent);
        Child student = child("학부모 쓰기 거부", ChildStatus.ACTIVE);

        // when: 관리 화면 밖에서 학부모 ID로 서비스를 직접 호출
        // then: 현재 역할을 검증해 신규 기록과 제출 표식을 만들지 않음
        assertThatThrownBy(() -> service.saveBatch(parent.getId(), batch(token(), student.getId())))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(records.count()).isZero();
        assertThat(receiptCount()).isZero();
    }

    @Test
    void simultaneousIdenticalSubmissionCommitsOnlyOneBatch() throws Exception {
        // given: 동일한 제출 토큰과 두 ACTIVE 학생을 가진 동시 요청 두 개
        Child first = child("동시 첫 학생", ChildStatus.ACTIVE);
        Child second = child("동시 둘째 학생", ChildStatus.ACTIVE);
        BatchCommand command = batch(token(), first.getId(), second.getId());
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch firstClaimed = new CountDownLatch(1);
        CountDownLatch secondAttemptedClaim = new CountDownLatch(1);
        AtomicInteger attempts = new AtomicInteger();
        var originalAnswer = mockingDetails(submissions).getMockCreationSettings().getDefaultAnswer();
        doAnswer(invocation -> {
            if (attempts.incrementAndGet() == 1) {
                Object receipt = originalAnswer.answer(invocation);
                firstClaimed.countDown();
                await(secondAttemptedClaim);
                return receipt;
            }
            await(firstClaimed);
            secondAttemptedClaim.countDown();
            return originalAnswer.answer(invocation);
        }).when(submissions).claim(anyString(), anyLong(), anyString(), any(Instant.class));

        // when: 같은 사용자의 두 요청을 동시에 시작
        var firstResult = executor.submit(() -> { await(start); return service.saveBatch(admin.getId(), command); });
        var secondResult = executor.submit(() -> { await(start); return service.saveBatch(admin.getId(), command); });
        start.countDown();
        List<Integer> results = new ArrayList<>();
        try {
            results.add(firstResult.get(10, TimeUnit.SECONDS));
            results.add(secondResult.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        // then: 한 요청만 두 행을 만들고 나머지는 재전송으로 안전하게 no-op
        assertThat(results).containsExactlyInAnyOrder(2, 0);
        assertThat(records.count()).isEqualTo(2);
        assertThat(receiptCount()).isEqualTo(1);
    }

    @Test
    void concurrentNewSubmissionsForSameTrainingBothCommit() throws Exception {
        // given: 같은 학생과 같은 훈련 조건이지만 서로 다른 새 제출 두 개
        Child student = child("서로 다른 동시 훈련", ChildStatus.ACTIVE);
        BatchCommand firstCommand = batch(token(), student.getId());
        BatchCommand secondCommand = batch(token(), student.getId());
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);

        // when: 관리자와 강사가 두 개의 별도 훈련을 동시에 등록
        var first = executor.submit(() -> { await(start); return service.saveBatch(admin.getId(), firstCommand); });
        var second = executor.submit(() -> { await(start); return service.saveBatch(coach.getId(), secondCommand); });
        start.countDown();
        List<Integer> results = new ArrayList<>();
        try {
            results.add(first.get(10, TimeUnit.SECONDS));
            results.add(second.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        // then: 업무 값이 같아도 별도 제출을 중복으로 취급하지 않고 둘 다 커밋
        assertThat(results).containsExactly(1, 1);
        assertThat(records.count()).isEqualTo(2);
        assertThat(receiptCount()).isEqualTo(2);
    }

    @Test
    void failureAfterFirstInsertRollsBackRecordsAndSubmissionTogether() {
        // given: 두 학생 배치에서 첫 INSERT 뒤 다음 저장이 실패하도록 설정
        Child first = child("롤백 첫 학생", ChildStatus.ACTIVE);
        Child second = child("롤백 둘째 학생", ChildStatus.ACTIVE);
        AtomicInteger writes = new AtomicInteger();
        var originalAnswer = mockingDetails(records).getMockCreationSettings().getDefaultAnswer();
        doAnswer(invocation -> {
            if (writes.incrementAndGet() == 2) {
                throw new IllegalStateException("simulated interval write failure");
            }
            return originalAnswer.answer(invocation);
        }).when(records).save(any(com.ssams.swim.domain.IntervalRecord.class));

        // when: 실제 첫 INSERT가 발생하는 일괄 저장을 시도
        // then: 뒤의 실패로 기록 행과 완료 전 제출 표식이 모두 롤백
        assertThatThrownBy(() -> service.saveBatch(admin.getId(), batch(token(), first.getId(), second.getId())))
                .isInstanceOf(IllegalStateException.class).hasMessage("simulated interval write failure");
        assertThat(writes.get()).isEqualTo(2);
        assertThat(records.count()).isZero();
        assertThat(receiptCount()).isZero();
    }

    @Test
    void statusChangeCommittedBeforeBatchAcquiresChildLockRejectsEntireBatch() throws Exception {
        // given: 첫 학생을 잠근 상태로 INACTIVE 전환 중이며 둘째 학생은 ACTIVE인 배치
        Child changing = child("상태 변경 중", ChildStatus.ACTIVE);
        Child active = child("같은 배치 활성", ChildStatus.ACTIVE);
        CountDownLatch childLocked = new CountDownLatch(1);
        CountDownLatch batchAttemptedLock = new CountDownLatch(1);
        CountDownLatch releaseStatusChange = new CountDownLatch(1);
        var originalAnswer = mockingDetails(children).getMockCreationSettings().getDefaultAnswer();
        doAnswer(invocation -> {
            batchAttemptedLock.countDown();
            return originalAnswer.answer(invocation);
        }).when(children).findAllByIdInForUpdate(anyCollection());
        var executor = Executors.newFixedThreadPool(2);
        var statusChange = executor.submit(() -> transactions.executeWithoutResult(transaction -> {
            Child locked = children.findByIdForUpdate(changing.getId()).orElseThrow();
            locked.changeBasicInformation(locked.getName(), ChildStatus.INACTIVE, locked.getSwimLevel());
            childLocked.countDown();
            await(releaseStatusChange);
        }));
        await(childLocked);

        // when: 배치가 자녀 잠금을 요청한 뒤 상태 변경을 먼저 커밋
        var save = executor.submit(() -> {
            try {
                service.saveBatch(admin.getId(), batch(token(), changing.getId(), active.getId()));
                return null;
            } catch (SwimRecordValidationException exception) {
                return exception.getReason();
            }
        });
        await(batchAttemptedLock);
        releaseStatusChange.countDown();
        SwimRecordValidationException.Reason failure;
        try {
            statusChange.get(10, TimeUnit.SECONDS);
            failure = save.get(10, TimeUnit.SECONDS);
        } finally {
            releaseStatusChange.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        // then: 잠금 후 최신 상태를 검증해 ACTIVE 학생에게도 일부 기록을 저장하지 않음
        assertThat(failure).isEqualTo(INACTIVE_CHILD);
        assertThat(records.count()).isZero();
        assertThat(receiptCount()).isZero();
    }

    private Child child(String name, ChildStatus status) {
        return children.saveAndFlush(Child.create(parent, name, status, SwimLevel.UNASSESSED));
    }

    private void setStatus(Child child, ChildStatus status) {
        transactions.executeWithoutResult(transaction -> {
            Child locked = children.findByIdForUpdate(child.getId()).orElseThrow();
            locked.changeBasicInformation(locked.getName(), status, locked.getSwimLevel());
        });
    }

    private RecordDetail onlyRecord() {
        return service.findHistory(0, null, "", null, null).getContent().getFirst();
    }

    private long receiptCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM interval_record_submission", Long.class);
    }

    private static String token() { return UUID.randomUUID().toString(); }

    private static BatchCommand batch(String token, Long... childIds) {
        return new BatchCommand(token, TODAY, FREESTYLE_KICK, 50, 80_000, 5, List.of(childIds));
    }

    private static UpdateCommand update(RecordDetail record, int targetIntervalMs) {
        return new UpdateCommand(record.childId(), record.version(), record.performedOn(), record.stroke(),
                record.distanceM(), targetIntervalMs, record.plannedRepetitions());
    }

    private static void assertReason(Runnable action, SwimRecordValidationException.Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(SwimRecordValidationException.class,
                error -> assertThat(error.getReason()).isEqualTo(reason));
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("interval concurrency test signal timed out");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean @Primary
        Clock intervalTestClock() {
            return Clock.fixed(Instant.parse("2026-09-02T16:00:00Z"), ZoneOffset.UTC);
        }
    }
}
