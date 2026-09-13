package com.ssams.swim.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.swim.application.IntervalRecordService.Config;
import com.ssams.swim.application.IntervalRecordService.ChildTrainingDay;
import com.ssams.swim.application.IntervalRecordService.ChildResult;
import com.ssams.swim.application.IntervalRecordService.RoundCommand;
import com.ssams.swim.application.IntervalRecordService.RoundResult;
import com.ssams.swim.application.IntervalRecordService.SaveCommand;
import com.ssams.swim.application.IntervalRecordService.StudentCommand;
import com.ssams.swim.application.IntervalRecordService.StudentResult;
import com.ssams.swim.application.IntervalRecordService.Summary;
import com.ssams.swim.repository.IntervalRecordRepository;
import com.ssams.swim.repository.IntervalRecordSubmissionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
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
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static com.ssams.swim.application.SwimRecordValidationException.Reason.INVALID_INPUT;
import static com.ssams.swim.application.SwimRecordValidationException.Reason.INVALID_STUDENT;
import static com.ssams.swim.application.SwimRecordValidationException.Reason.SUBMISSION_CONFLICT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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

    private static final Instant NOW = Instant.parse("2026-09-12T02:00:00Z");
    private static final long START = Instant.parse("2026-09-11T14:59:40Z").toEpochMilli();
    private static final long FINISH = START + 65_400;

    @Autowired IntervalRecordService service;
    @Autowired IntervalRecordRepository results;
    @MockitoSpyBean IntervalRecordSubmissionRepository submissions;
    @Autowired AppUserRepository users;
    @Autowired ChildRepository children;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;

    private AppUser coach;
    private AppUser otherCoach;
    private AppUser parent;
    private Child student;

    @BeforeEach
    void setUp() {
        results.deleteAllInBatch();
        jdbc.update("DELETE FROM interval_record_submission");
        children.deleteAllInBatch();
        users.deleteAllInBatch();
        coach = users.saveAndFlush(AppUser.createCoach("session-coach", "{noop}password", "강사"));
        otherCoach = users.saveAndFlush(AppUser.createCoach("session-other", "{noop}password", "다른 강사"));
        parent = users.saveAndFlush(AppUser.createInvitedParent("학부모", null, null));
        student = children.saveAndFlush(Child.create(parent, "첫 학생"));
    }

    @Test
    void savesOrderedResultTableAndKeepsOriginalNamesAfterStudentChanges() {
        // given: 서로 다른 상태의 3회 기록을 가진 학생 둘과 자정을 넘긴 완료 시각
        Child second = children.saveAndFlush(Child.create(parent, "둘째 학생"));
        Config config = new Config(50, "개인혼영", 90_000, 3);
        SaveCommand command = new SaveCommand(token(), FINISH + 100_000, config, List.of(
                new StudentCommand(second.getId().toString(), List.of(
                        new RoundCommand("complete", START, FINISH),
                        new RoundCommand("dns", null, null),
                        new RoundCommand("complete", FINISH + 10_000, FINISH + 70_000))),
                new StudentCommand(student.getId().toString(), List.of(
                        new RoundCommand("dns", null, null),
                        new RoundCommand("dnf", START + 10_000, null),
                        new RoundCommand("dns", null, null)))));

        // when: 결과를 저장하고 학생 이름과 재원 상태를 바꾼 뒤 저장된 결과를 재조회
        long id = service.save(coach.getId(), command);
        second.changeBasicInformation("변경된 이름", ChildStatus.INACTIVE, SwimLevel.UNASSESSED);
        children.saveAndFlush(second);
        var detail = service.find(coach.getId(), id);

        // then: 최초 출발의 한국 날짜와 학생 순서·이름·회차 상태 및 평균을 그대로 보존
        assertThat(detail.performedOn()).isEqualTo(LocalDate.of(2026, 9, 11));
        assertThat(detail.completedAt()).isEqualTo(Instant.ofEpochMilli(command.completedAt()));
        assertThat(detail.config()).isEqualTo(config);
        assertThat(detail.students()).extracting(StudentResult::name).containsExactly("둘째 학생", "첫 학생");
        assertThat(detail.students().getFirst().records()).extracting(RoundResult::status)
                .containsExactly("complete", "dns", "complete");
        assertThat(detail.students().getFirst().records()).extracting(RoundResult::elapsedMs)
                .containsExactly(65_400L, null, 60_000L);
        assertThat(detail.students().getFirst().averageMs()).isEqualTo(62_700L);
        assertThat(detail.students().getLast().averageMs()).isNull();
        assertThat(results.count()).isEqualTo(2);
    }

    @Test
    void allDnsSessionUsesCompletionDateAndHasNoAverage() {
        // given: 실제 출발 기록이 없는 세션과 한국 날짜가 다음 날인 종료 시각
        SaveCommand command = withRounds(base(), List.of(new RoundCommand("dns", null, null)));

        // when: 전원 미출발 세션을 저장
        long id = service.save(coach.getId(), command);
        var detail = service.find(coach.getId(), id);

        // then: 종료 날짜로 조회되며 소요 시간과 평균을 만들지 않음
        assertThat(detail.performedOn()).isEqualTo(LocalDate.of(2026, 9, 12));
        assertThat(detail.students().getFirst().averageMs()).isNull();
        assertThat(detail.students().getFirst().records().getFirst().elapsedMs()).isNull();
    }

    @Test
    void averageDoesNotRoundUpAcrossTheLiveTimerTenthBoundary() {
        // given: 평균이 99999.5ms여서 진행 화면에는 01:39.9로 표시되는 두 완주 기록
        SaveCommand command = new SaveCommand(token(), START + 200_000,
                new Config(50, "자유형", 90_000, 2), List.of(new StudentCommand(student.getId().toString(), List.of(
                new RoundCommand("complete", START, START + 99_999),
                new RoundCommand("complete", START + 100_000, START + 200_000)))));

        // when: 결과를 저장한 뒤 평균 기록을 다시 조회
        long id = service.save(coach.getId(), command);

        // then: 평균의 소수 밀리초를 올림하지 않아 기존 화면의 0.1초 표시와 일치
        assertThat(service.find(coach.getId(), id).students().getFirst().averageMs()).isEqualTo(99_999L);
    }

    @Test
    void delayedUploadAcceptsInactiveStudentAndUsesWorkoutDate() {
        // given: 오프라인 진행 이후 비활성화된 학생과 전날의 타이머 결과
        student.changeBasicInformation("첫 학생", ChildStatus.INACTIVE, SwimLevel.UNASSESSED);
        children.saveAndFlush(student);
        SaveCommand command = base();

        // when: 인터넷에 재연결된 시각에 완료된 결과를 저장
        long id = service.save(coach.getId(), command);

        // then: 업로드 날짜가 아닌 실제 출발 날짜에 결과가 남음
        assertThat(service.find(coach.getId(), id).performedOn()).isEqualTo(LocalDate.of(2026, 9, 11));
        assertThat(service.findHistory(coach.getId(), 0, LocalDate.of(2026, 9, 11), null).getContent())
                .extracting(Summary::id).containsExactly(id);
    }

    @Test
    void identicalRetryReturnsSameIdAfterStudentNameAndStatusChange() {
        // given: 저장 성공 후 응답을 받지 못했고 대상 학생은 이후 이름과 재원 상태가 변경된 상태
        SaveCommand command = base();
        long firstId = service.save(coach.getId(), command);
        student.changeBasicInformation("변경된 학생", ChildStatus.INACTIVE, SwimLevel.UNASSESSED);
        children.saveAndFlush(student);

        // when: 같은 UUID와 원본 결과를 다시 전송
        long retriedId = service.save(coach.getId(), command);

        // then: 학생을 다시 검증하지 않고 기존 결과를 반환하며 스냅샷을 유지
        assertThat(retriedId).isEqualTo(firstId);
        assertThat(results.count()).isEqualTo(1);
        assertThat(service.find(coach.getId(), firstId).students().getFirst().name()).isEqualTo("첫 학생");
    }

    @Test
    void changedPayloadWithSameUuidCannotOverwriteOriginal() {
        // given: 이미 저장된 세션과 UUID가 같지만 회차 기록이 다른 요청
        SaveCommand original = base();
        long id = service.save(coach.getId(), original);
        SaveCommand changed = withRounds(original, List.of(new RoundCommand("complete", START, FINISH - 1000)));

        // when: 기존 UUID에 다른 결과를 저장
        // then: 충돌로 거부하고 원본 소요 시간을 유지
        assertThatThrownBy(() -> service.save(coach.getId(), changed))
                .isInstanceOfSatisfying(SwimRecordValidationException.class,
                        exception -> assertThat(exception.getReason()).isEqualTo(SUBMISSION_CONFLICT));
        assertThat(service.find(coach.getId(), id).students().getFirst().records().getFirst().elapsedMs())
                .isEqualTo(65_400L);
        assertThat(results.count()).isEqualTo(1);
    }

    @Test
    void everyCoachAndAdministratorCanReadSessionsSavedByAnotherAccount() {
        // given: 한 강사 계정으로 저장한 결과와 다른 강사 및 관리자 계정
        long id = service.save(coach.getId(), base());
        AppUser admin = users.saveAndFlush(AppUser.createAdmin("timer-admin", "{noop}password", "관리자"));

        // when: 작성자가 아닌 강사와 관리자가 같은 결과 목록 및 상세를 조회
        var coachResult = service.find(otherCoach.getId(), id);
        var adminResult = service.find(admin.getId(), id);

        // then: 두 권한 모두 동일한 결과 표를 조회하고 공유 목록에서 발견
        assertThat(coachResult).isEqualTo(adminResult);
        assertThat(service.findHistory(otherCoach.getId(), 0, null, null).getContent())
                .extracting(Summary::id).containsExactly(id);
        assertThat(service.findHistory(admin.getId(), 0, null, null).getContent())
                .extracting(Summary::id).containsExactly(id);
    }

    @Test
    void anotherAccountCannotClaimTheSameSubmissionUuid() {
        // given: 한 강사가 저장한 원본 요청
        SaveCommand command = base();
        service.save(coach.getId(), command);

        // when: 다른 강사가 동일 UUID로 저장을 재전송
        // then: 조회 공유와 관계없이 제출 소유권 충돌로 거부하고 원본만 유지
        assertThatThrownBy(() -> service.save(otherCoach.getId(), command))
                .isInstanceOfSatisfying(SwimRecordValidationException.class,
                        exception -> assertThat(exception.getReason()).isEqualTo(SUBMISSION_CONFLICT));
        assertThat(results.count()).isEqualTo(1);
    }

    @Test
    void historyPaginatesWholeSessionsAcrossAccountsAndFiltersWorkoutDate() {
        // given: 두 강사가 번갈아 저장한 같은 날짜 세션 21개와 다른 날짜 세션
        List<Long> savedIds = new ArrayList<>();
        for (int index = 0; index < 21; index++) {
            SaveCommand value = base();
            savedIds.add(service.save(index % 2 == 0 ? coach.getId() : otherCoach.getId(),
                    new SaveCommand(value.clientSessionId(), FINISH + index, value.config(), value.students())));
        }
        service.save(coach.getId(), withRounds(base(), List.of(new RoundCommand("dns", null, null))));

        // when: 최초 출발 날짜로 첫 페이지와 다음 페이지를 조회
        var firstPage = service.findHistory(coach.getId(), 0, LocalDate.of(2026, 9, 11), null);
        var secondPage = service.findHistory(coach.getId(), 1, LocalDate.of(2026, 9, 11), null);

        // then: 작성자와 관계없이 같은 날짜 세션 21개를 종료 시각 내림차순으로 페이지에 나눔
        assertThat(firstPage.getTotalElements()).isEqualTo(21);
        assertThat(firstPage).hasSize(20);
        assertThat(firstPage.getContent()).extracting(Summary::id)
                .containsExactlyElementsOf(savedIds.reversed().subList(0, 20));
        assertThat(secondPage.getContent()).extracting(Summary::id).containsExactly(savedIds.getFirst());
        assertThat(service.findHistory(coach.getId(), 0, null, null).getTotalElements()).isEqualTo(22);
    }

    @Test
    void studentSearchMatchesSnapshotNameButKeepsTheWholeSession() {
        // given: 이름에 검색 와일드카드가 포함된 둘째 학생과 함께 참여한 세션
        Child second = children.saveAndFlush(Child.create(parent, "학생%_!"));
        SaveCommand value = base();
        SaveCommand command = withStudents(value, List.of(value.students().getFirst(),
                new StudentCommand(second.getId().toString(), value.students().getFirst().records())));
        long id = service.save(coach.getId(), command);
        second.changeBasicInformation("바뀐 이름", ChildStatus.ACTIVE, SwimLevel.UNASSESSED);
        children.saveAndFlush(second);
        service.save(coach.getId(), base());

        // when: 저장 당시 둘째 학생 이름으로 공유 목록을 조회
        var history = service.findHistory(otherCoach.getId(), 0, null, " %_! ");

        // then: 와일드카드를 문자 그대로 검색하고 대표 학생 및 모든 학생의 결과를 유지
        assertThat(history.getTotalElements()).isEqualTo(1);
        assertThat(history.getContent().getFirst().id()).isEqualTo(id);
        assertThat(history.getContent().getFirst().studentCount()).isEqualTo(2);
        assertThat(service.find(otherCoach.getId(), id).students()).extracting(StudentResult::name)
                .containsExactly("첫 학생", "학생%_!");
    }

    @Test
    void childHistoryIncludesOnlyTheSelectedChildsRoundsFromSharedSessions() {
        // given: 서로 다른 기록을 가진 두 학생의 세션과 둘째 학생만 참여한 세션
        Child second = children.saveAndFlush(Child.create(parent, "둘째 학생"));
        SaveCommand value = base();
        service.save(coach.getId(), withStudents(value, List.of(value.students().getFirst(),
                new StudentCommand(second.getId().toString(), List.of(new RoundCommand("dns", null, null))))));
        service.save(coach.getId(), withStudents(base(), List.of(
                new StudentCommand(second.getId().toString(), value.students().getFirst().records()))));

        // when: 관계 검증을 수행한 호출자가 첫 학생의 이력만 조회
        var history = service.findChildHistory(student.getId(), 0);

        // then: 같은 세션에 참가한 다른 학생의 이름이나 기록을 포함하지 않음
        assertThat(history.getTotalElements()).isEqualTo(1);
        assertThat(history.getContent().getFirst().sessions().getFirst().student().id()).isEqualTo(student.getId().toString());
        assertThat(history.getContent().getFirst().sessions().getFirst().student().records().getFirst().elapsedMs()).isEqualTo(65_400L);
    }

    @Test
    void childHistoryPagesFiveTrainingDatesWithoutSplittingAnyDaysSessions() {
        // given: 최근 날짜에 21회·다섯째 날짜에 3회 훈련한 자녀의 서로 다른 7일 기록
        List<LocalDate> dates = new ArrayList<>();
        List<Long> latestIds = new ArrayList<>();
        for (int day = 0; day < 7; day++) {
            Instant completedAt = NOW.minusSeconds(day * 86_400L);
            dates.add(completedAt.atZone(ZoneOffset.ofHours(9)).toLocalDate());
            int sessions = day == 0 ? 21 : day == 4 ? 3 : 1;
            for (int session = 0; session < sessions; session++) {
                long id = service.save(coach.getId(), new SaveCommand(token(), completedAt.toEpochMilli(),
                        new Config(50, "자유형", 90_000, 1), List.of(new StudentCommand(student.getId().toString(),
                        List.of(new RoundCommand("dns", null, null))))));
                if (day == 0) latestIds.add(id);
            }
        }

        // when: 첫째·둘째 날짜 페이지와 전체 범위 밖 페이지를 조회
        var first = service.findChildHistory(student.getId(), 0);
        var second = service.findChildHistory(student.getId(), 1);
        var beyond = service.findChildHistory(student.getId(), 2);

        // then: 세션 수와 관계없이 5일씩 나누고 하루의 모든 세션 및 안정적인 ID 정렬을 유지
        assertThat(first.getSize()).isEqualTo(5);
        assertThat(first.getTotalElements()).isEqualTo(7);
        assertThat(first.getTotalPages()).isEqualTo(2);
        assertThat(first).extracting(ChildTrainingDay::performedOn).containsExactlyElementsOf(dates.subList(0, 5));
        assertThat(second).extracting(ChildTrainingDay::performedOn).containsExactlyElementsOf(dates.subList(5, 7));
        assertThat(first.getContent().getFirst().sessions()).extracting(ChildResult::id)
                .containsExactlyElementsOf(latestIds.reversed());
        assertThat(first.getContent().getLast().sessions()).hasSize(3);
        assertThat(second.getTotalElements()).isEqualTo(7);
        assertThat(beyond).isEmpty();
        assertThat(beyond.getTotalElements()).isEqualTo(7);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 107374183, Integer.MAX_VALUE})
    void invalidPageOffsetIsRejectedBeforeDatabaseQuery(int page) {
        // given: 음수이거나 JPA가 표현할 수 있는 조회 시작 위치를 넘는 페이지

        // when: 해당 페이지의 결과 목록을 요청
        // then: 데이터베이스 조회 오류 대신 입력 검증 오류를 반환
        assertThatThrownBy(() -> service.findHistory(coach.getId(), page, null, null))
                .isInstanceOfSatisfying(SwimRecordValidationException.class,
                        exception -> assertThat(exception.getReason()).isEqualTo(INVALID_INPUT));
    }

    @ParameterizedTest
    @ValueSource(strings = {"save", "history", "detail"})
    void parentCannotAccessResultsThroughApplicationService(String operation) {
        // given: 로그인 가능한 학부모 계정과 강사가 저장한 결과
        parent.completeInvitation("session-parent", "{noop}password");
        users.saveAndFlush(parent);
        long id = service.save(coach.getId(), base());

        // when: 학부모 ID로 결과 저장 또는 조회 유스케이스를 호출
        // then: 웹 보안 계층 밖에서도 접근을 거부
        assertThatThrownBy(() -> {
            switch (operation) {
                case "save" -> service.save(parent.getId(), base());
                case "history" -> service.findHistory(parent.getId(), 0, null, null);
                default -> service.find(parent.getId(), id);
            }
        }).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void suspendedCoachCannotSaveNewResult() {
        // given: 세션 진행 이후 계정이 정지된 강사
        coach.suspend();
        users.saveAndFlush(coach);

        // when: 정지된 계정으로 결과 저장을 시도
        // then: 현재 계정 상태를 확인해 저장을 거부
        assertThatThrownBy(() -> service.save(coach.getId(), base())).isInstanceOf(AccessDeniedException.class);
        assertThat(results.count()).isZero();
    }

    @Test
    void missingStudentRejectsWholeSessionWithoutPartialResult() {
        // given: 존재하는 학생과 존재하지 않는 학생이 함께 있는 결과
        SaveCommand value = base();
        SaveCommand command = new SaveCommand(value.clientSessionId(), value.completedAt(), value.config(),
                List.of(value.students().getFirst(), new StudentCommand(Long.toString(Long.MAX_VALUE),
                        value.students().getFirst().records())));

        // when: 전체 세션 결과를 저장
        // then: 잘못된 학생으로 거부하고 정상 학생의 부분 결과도 남기지 않음
        assertThatThrownBy(() -> service.save(coach.getId(), command))
                .isInstanceOfSatisfying(SwimRecordValidationException.class,
                        exception -> assertThat(exception.getReason()).isEqualTo(INVALID_STUDENT));
        assertThat(results.count()).isZero();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidCommands")
    void malformedOrUnfinishedResultsAreNotSaved(String scenario, UnaryOperator<SaveCommand> change) {
        // given: 시나리오에 해당하는 잘못된 세션 입력
        SaveCommand command = change.apply(base());

        // when: 검증되지 않은 세션 결과를 서비스에 직접 전달
        // then: 입력 오류로 거부하고 결과를 남기지 않음
        assertThatThrownBy(() -> service.save(coach.getId(), command))
                .isInstanceOfSatisfying(SwimRecordValidationException.class,
                        exception -> assertThat(exception.getReason()).isEqualTo(INVALID_INPUT));
        assertThat(results.count()).isZero();
    }

    @Test
    void simultaneousIdenticalRetriesCommitOneResultAndReturnSameId() throws Exception {
        // given: 같은 UUID와 내용을 동시에 업로드하는 두 요청
        SaveCommand command = base();
        synchronizeConcurrentInserts();

        // when: 첫 INSERT가 아직 커밋되지 않은 동안 같은 결과를 다시 INSERT
        List<Object> responses = concurrent(command, command);

        // then: 두 요청 모두 같은 결과 ID로 성공하고 한 행만 저장
        assertThat(responses.getFirst()).isInstanceOf(Long.class).isEqualTo(responses.getLast());
        assertThat(results.count()).isEqualTo(1);
    }

    @Test
    void simultaneousDifferentPayloadsWithSameUuidPreserveOneWinnerAndRejectConflict() throws Exception {
        // given: 같은 UUID에 서로 다른 기록을 전송하는 두 요청
        SaveCommand original = base();
        SaveCommand changed = withRounds(original, List.of(new RoundCommand("complete", START, FINISH - 1000)));
        synchronizeConcurrentInserts();

        // when: 두 내용이 같은 결과 식별자를 차지하려고 동시에 저장
        List<Object> responses = concurrent(original, changed);

        // then: 한 요청만 저장되고 다른 요청은 내용을 덮어쓰지 않은 채 충돌로 거부
        assertThat(responses.stream().filter(Long.class::isInstance)).hasSize(1);
        assertThat(responses.stream().filter(SwimRecordValidationException.class::isInstance)
                .map(SwimRecordValidationException.class::cast).map(SwimRecordValidationException::getReason))
                .containsExactly(SUBMISSION_CONFLICT);
        assertThat(results.count()).isEqualTo(1);
    }

    @Test
    void oneAccountCanConcurrentlySaveIndependentSessionsWithSameStudentsAndSettings() throws Exception {
        // given: 같은 계정의 서로 다른 기기에서 만든 별도 UUID 세션 두 개
        SaveCommand first = base();
        SaveCommand second = base();

        // when: 동일한 학생과 설정의 결과를 동시에 저장
        List<Object> responses = concurrent(first, second);

        // then: 서로 다른 세션으로 보존되어 각각 재조회 가능
        assertThat(responses).allMatch(Long.class::isInstance).doesNotHaveDuplicates();
        assertThat(service.findHistory(coach.getId(), 0, null, null).getTotalElements()).isEqualTo(2);
    }

    @Test
    void rolledBackSaveCanBeRetriedWithSameUuid() {
        // given: 결과 INSERT 이후 상위 트랜잭션이 실패하는 요청
        SaveCommand command = base();

        // when: 첫 저장을 롤백한 뒤 같은 UUID로 재시도
        assertThatThrownBy(() -> transactions.execute(status -> {
            service.save(coach.getId(), command);
            throw new IllegalStateException("rollback this save");
        })).isInstanceOf(IllegalStateException.class);
        long id = service.save(coach.getId(), command);

        // then: 실패한 결과나 중복 표식 없이 하나의 완전한 결과를 조회
        assertThat(results.count()).isEqualTo(1);
        assertThat(service.find(coach.getId(), id).students().getFirst().records().getFirst().elapsedMs())
                .isEqualTo(65_400L);
    }

    private static Stream<Arguments> invalidCommands() {
        return Stream.of(
                invalid("요청 없음", value -> null),
                invalid("잘못된 UUID", value -> new SaveCommand("bad", value.completedAt(), value.config(), value.students())),
                invalid("설정 없음", value -> new SaveCommand(value.clientSessionId(), value.completedAt(), null, value.students())),
                invalid("지원하지 않는 거리", value -> withConfig(value, new Config(75, "자유형", 90_000, 1))),
                invalid("지원하지 않는 영법", value -> withConfig(value, new Config(50, "알수없음", 90_000, 1))),
                invalid("밀리초 인터벌", value -> withConfig(value, new Config(50, "자유형", 90_001, 1))),
                invalid("너무 긴 인터벌", value -> withConfig(value, new Config(50, "자유형", 3_600_000, 1))),
                invalid("반복 횟수 초과", value -> withConfig(value, new Config(50, "자유형", 90_000, 21))),
                invalid("빈 학생 목록", value -> withStudents(value, List.of())),
                invalid("누락된 학생", value -> withStudents(value, Arrays.asList((StudentCommand) null))),
                invalid("중복 학생", value -> withStudents(value, List.of(value.students().getFirst(), value.students().getFirst()))),
                invalid("잘못된 학생 ID", value -> withStudents(value, List.of(new StudentCommand("01", value.students().getFirst().records())))),
                invalid("미완성 회차 목록", value -> withRounds(value, List.of())),
                invalid("누락된 회차", value -> withRounds(value, Arrays.asList((RoundCommand) null))),
                invalid("아직 진행 중", value -> withRounds(value, List.of(new RoundCommand("swimming", START, null)))),
                invalid("출발 기록 없는 완주", value -> withRounds(value, List.of(new RoundCommand("complete", null, FINISH)))),
                invalid("역전된 도착 시각", value -> withRounds(value, List.of(new RoundCommand("complete", FINISH, START)))),
                invalid("미출발의 출발 시각", value -> withRounds(value, List.of(new RoundCommand("dns", START, null)))),
                invalid("미완주의 도착 시각", value -> withRounds(value, List.of(new RoundCommand("dnf", START, FINISH)))),
                invalid("종료 이후 도착", value -> withRounds(value, List.of(new RoundCommand("complete", START, value.completedAt() + 1)))),
                invalid("미래 종료 시각", value -> new SaveCommand(value.clientSessionId(), NOW.toEpochMilli() + 300_001, value.config(), value.students())),
                invalid("회차 출발 시각 겹침", value -> withRounds(withConfig(value, new Config(50, "자유형", 90_000, 2)),
                        List.of(new RoundCommand("complete", START, FINISH), new RoundCommand("complete", START + 1, FINISH + 1))))
        );
    }

    private static Arguments invalid(String name, UnaryOperator<SaveCommand> change) { return Arguments.of(name, change); }
    private static String token() { return UUID.randomUUID().toString(); }
    private SaveCommand base() {
        return new SaveCommand(token(), FINISH + 100_000, new Config(50, "자유형", 90_000, 1),
                List.of(new StudentCommand(student.getId().toString(), List.of(new RoundCommand("complete", START, FINISH)))));
    }
    private static SaveCommand withConfig(SaveCommand value, Config config) {
        return new SaveCommand(value.clientSessionId(), value.completedAt(), config, value.students());
    }
    private static SaveCommand withStudents(SaveCommand value, List<StudentCommand> students) {
        return new SaveCommand(value.clientSessionId(), value.completedAt(), value.config(), students);
    }
    private static SaveCommand withRounds(SaveCommand value, List<RoundCommand> rounds) {
        return withStudents(value, List.of(new StudentCommand(value.students().getFirst().id(), rounds)));
    }

    private void synchronizeConcurrentInserts() {
        CountDownLatch firstInserted = new CountDownLatch(1);
        CountDownLatch secondAttempted = new CountDownLatch(1);
        AtomicInteger attempts = new AtomicInteger();
        var original = mockingDetails(submissions).getMockCreationSettings().getDefaultAnswer();
        doAnswer(invocation -> {
            if (attempts.incrementAndGet() == 1) {
                Object receipt = original.answer(invocation);
                firstInserted.countDown();
                await(secondAttempted);
                return receipt;
            }
            await(firstInserted);
            secondAttempted.countDown();
            return original.answer(invocation);
        }).when(submissions).claim(anyString(), anyLong(), anyString(), any(Instant.class));
    }

    private List<Object> concurrent(SaveCommand first, SaveCommand second) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var firstResult = executor.submit(() -> saveAfter(start, first));
            var secondResult = executor.submit(() -> saveAfter(start, second));
            start.countDown();
            return List.of(firstResult.get(15, TimeUnit.SECONDS), secondResult.get(15, TimeUnit.SECONDS));
        }
    }

    private Object saveAfter(CountDownLatch start, SaveCommand command) {
        await(start);
        try {
            return service.save(coach.getId(), command);
        } catch (SwimRecordValidationException exception) {
            return exception;
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("concurrent save timed out");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean @Primary
        Clock intervalSessionClock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
    }
}
