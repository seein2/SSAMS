package com.ssams.swim.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.application.ChildDashboardNotFoundException;
import com.ssams.child.application.ChildManagementService;
import com.ssams.child.application.ChildUpdateCommand;
import com.ssams.child.application.UnavailableParentAccountException;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.swim.application.ParentRecordService.IntervalEntry;
import com.ssams.swim.application.ParentRecordService.MainEntry;
import com.ssams.swim.application.ParentRecordService.MainGraph;
import com.ssams.swim.application.ParentRecordService.MainRecords;
import com.ssams.swim.domain.IntervalRecord;
import com.ssams.swim.domain.IntervalStroke;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import com.ssams.swim.repository.IntervalRecordRepository;
import com.ssams.swim.repository.SwimRecordRepository;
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

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static com.ssams.swim.application.SwimRecordValidationException.Reason.INACTIVE_CHILD;
import static com.ssams.swim.application.SwimRecordValidationException.Reason.INVALID_INPUT;
import static com.ssams.swim.domain.SwimStroke.FREESTYLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({TestcontainersConfiguration.class, ParentRecordServiceIntegrationTest.FixedClockConfiguration.class})
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "ssams.schedule.official-holiday.service-key="
})
class ParentRecordServiceIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 5, 31);
    private static final LocalDate GRAPH_FROM = LocalDate.of(2026, 2, 28);

    @Autowired ParentRecordService service;
    @Autowired SwimRecordService mainManagement;
    @Autowired IntervalRecordService intervalManagement;
    @Autowired ChildManagementService childManagement;
    @Autowired SwimRecordRepository mainRecords;
    @Autowired IntervalRecordRepository intervalRecords;
    @Autowired ChildRepository children;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    private AppUser admin;
    private AppUser parent;
    private AppUser otherParent;
    private Child child;
    private Child sibling;
    private Child otherChild;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM interval_record");
        jdbc.update("DELETE FROM interval_record_submission");
        jdbc.update("DELETE FROM swim_record");
        jdbc.update("DELETE FROM account_invitation");
        children.deleteAllInBatch();
        users.deleteAllInBatch();
        admin = users.saveAndFlush(AppUser.createAdmin("parent-record-admin", "{noop}password", "관리자"));
        parent = activeParent("parent-record-owner", "기록 학부모");
        otherParent = activeParent("parent-record-other", "다른 학부모");
        child = children.saveAndFlush(Child.create(parent, "선택 자녀"));
        sibling = children.saveAndFlush(Child.create(parent, "형제 자녀"));
        otherChild = children.saveAndFlush(Child.create(otherParent, "다른 집 자녀"));
    }

    @Test
    void mainRecordsOnlyContainSelectedChildAndSelectedEvent() {
        // given: 선택 자녀와 형제·타인의 동일 종목 기록 및 다른 영법·거리 기록
        saveMain(child, TODAY, FREESTYLE, 50, 40_120);
        saveMain(sibling, TODAY, FREESTYLE, 50, 20_000);
        saveMain(otherChild, TODAY, FREESTYLE, 50, 10_000);
        saveMain(child, TODAY, SwimStroke.BACKSTROKE, 50, 30_000);
        saveMain(child, TODAY, FREESTYLE, 25, 15_000);

        // when: 학부모가 선택 자녀의 자유형 50m 기록을 조회
        MainRecords result = main(0);

        // then: PB·그래프·전체 이력 모두 해당 자녀와 종목만 반환
        assertThat(result.personalBestMs()).isEqualTo(40_120);
        assertThat(result.graph()).containsExactly(new MainEntry(TODAY, 40_120));
        assertThat(result.history().getContent()).containsExactly(new MainEntry(TODAY, 40_120));
        assertThat(result.dashboard().selectedChildName()).isEqualTo(child.getName());
        assertThat(result.dashboard().selectableChildren()).hasSize(2);
    }

    @ParameterizedTest(name = "개인혼영 {0}m 기록은 다른 영법·거리와 구분된다")
    @ValueSource(ints = {25, 50, 100, 200})
    void individualMedleyRecordsKeepEachSupportedDistanceSeparate(int distanceM) {
        // given: 선택 거리의 개인혼영 두 기록과 더 빠른 자유형·다른 거리 개인혼영 기록
        saveMain(child, TODAY.minusDays(1), SwimStroke.IM, distanceM, 40_120);
        saveMain(child, TODAY, SwimStroke.IM, distanceM, 42_120);
        saveMain(child, TODAY, FREESTYLE, distanceM, 20_000);
        saveMain(child, TODAY, SwimStroke.IM, distanceM == 25 ? 50 : 25, 10_000);

        // when: 학부모가 지원 거리의 개인혼영 기록을 조회
        MainRecords result = service.findMain(parent.getId(), child.getId(), SwimStroke.IM, distanceM, 0);

        // then: PB·그래프·전체 이력은 개인혼영의 선택 거리만 반환하고 각 정렬 순서를 유지함
        assertThat(result.stroke()).isEqualTo(SwimStroke.IM);
        assertThat(result.distanceM()).isEqualTo(distanceM);
        assertThat(result.personalBestMs()).isEqualTo(40_120);
        assertThat(result.graph()).containsExactly(
                new MainEntry(TODAY.minusDays(1), 40_120), new MainEntry(TODAY, 42_120));
        assertThat(result.history().getContent()).containsExactly(
                new MainEntry(TODAY, 42_120), new MainEntry(TODAY.minusDays(1), 40_120));
    }

    @Test
    void graphUsesKoreanTodayAndClampsThreeCalendarMonthsAtMonthEnd() {
        // given: UTC 5월 30일 15시 30분으로 한국은 5월 31일인 시계

        // when: 최근 3개월 그래프의 날짜 범위를 조회
        MainRecords result = main(0);

        // then: 한국 날짜를 사용하고 5월 말에서 3개월 전인 2월 말로 보정
        assertThat(result.today()).isEqualTo(TODAY);
        assertThat(result.graphFrom()).isEqualTo(GRAPH_FROM);
    }

    @Test
    void graphIncludesBothDateBoundariesAndIgnoresRecordCreationDate() {
        // given: 그래프 시작일 전날·시작일·오늘·내일의 측정 기록과 뒤섞인 생성 시각
        saveMain(child, GRAPH_FROM.minusDays(1), FREESTYLE, 50, 43_000);
        SwimRecord first = saveMain(child, GRAPH_FROM, FREESTYLE, 50, 42_000);
        SwimRecord last = saveMain(child, TODAY, FREESTYLE, 50, 41_000);
        saveMain(child, TODAY.plusDays(1), FREESTYLE, 50, 44_000);
        jdbc.update("UPDATE swim_record SET created_at = ? WHERE id = ?", "2020-01-01 00:00:00", last.getId());
        jdbc.update("UPDATE swim_record SET created_at = ? WHERE id = ?", "2027-01-01 00:00:00", first.getId());

        // when: 최근 3개월 그래프를 조회
        MainRecords result = main(0);

        // then: 생성 시각과 무관하게 측정일 양끝만 포함하고 오래된 순으로 정렬
        assertThat(result.graph()).containsExactly(
                new MainEntry(GRAPH_FROM, 42_000), new MainEntry(TODAY, 41_000));
    }

    @Test
    void homeGraphUsesKoreanDateBoundariesAndOnlyTheSelectedChildEvent() {
        // given: 비활성 자녀의 조회 기간 양끝 기록과 범위 밖·다른 종목·형제·타인 기록
        saveMain(child, GRAPH_FROM.minusDays(1), SwimStroke.BACKSTROKE, 100, 50_000);
        saveMain(child, GRAPH_FROM, SwimStroke.BACKSTROKE, 100, 49_000);
        saveMain(child, TODAY, SwimStroke.BACKSTROKE, 100, 48_000);
        saveMain(child, TODAY.plusDays(1), SwimStroke.BACKSTROKE, 100, 47_000);
        saveMain(child, TODAY, FREESTYLE, 100, 30_000);
        saveMain(child, TODAY, SwimStroke.BACKSTROKE, 50, 31_000);
        saveMain(sibling, TODAY, SwimStroke.BACKSTROKE, 100, 20_000);
        saveMain(otherChild, TODAY, SwimStroke.BACKSTROKE, 100, 10_000);
        child.changeBasicInformation(child.getName(), ChildStatus.INACTIVE, SwimLevel.RED);
        children.saveAndFlush(child);

        // when: 홈에서 선택한 자녀의 배영 100m 그래프를 조회
        MainGraph result = service.findMainGraph(
                parent.getId(), child.getId(), SwimStroke.BACKSTROKE, 100);

        // then: KST 달력 3개월 양끝과 선택 조건만 오래된 순으로 반환하고 비활성 자녀도 읽을 수 있음
        assertThat(result.today()).isEqualTo(TODAY);
        assertThat(result.graphFrom()).isEqualTo(GRAPH_FROM);
        assertThat(result.stroke()).isEqualTo(SwimStroke.BACKSTROKE);
        assertThat(result.distanceM()).isEqualTo(100);
        assertThat(result.graph()).containsExactly(
                new MainEntry(GRAPH_FROM, 49_000),
                new MainEntry(TODAY, 48_000));
        assertThat(result.dashboard().selectedChildName()).isEqualTo(child.getName());
        assertThat(result.dashboard().selectedChildSwimLevel()).isEqualTo(SwimLevel.RED);
        assertThat(result.dashboard().selectableChildren())
                .extracting(summary -> summary.childId())
                .containsExactlyInAnyOrder(child.getId(), sibling.getId());
    }

    @Test
    void homeGraphRejectsAnotherParentsChild() {
        // given: 최근 메인 기록이 있는 다른 학부모 소유 자녀
        saveMain(otherChild, TODAY, FREESTYLE, 50, 20_000);

        // when: 현재 학부모가 타인의 자녀 식별자로 홈 그래프를 요청
        Runnable lookup = () -> service.findMainGraph(
                parent.getId(), otherChild.getId(), FREESTYLE, 50);

        // then: 기록이나 자녀 정보를 반환하지 않고 공통 자녀 찾기 실패로 차단
        assertThatThrownBy(lookup::run).isInstanceOf(ChildDashboardNotFoundException.class);
    }

    @ParameterizedTest
    @MethodSource("invalidHomeGraphSelections")
    void invalidHomeGraphSelectionIsRejectedInsteadOfUsingDefaults(SwimStroke stroke, int distance) {
        // given: 소유권이 있는 자녀와 null 영법 또는 지원하지 않는 거리

        // when: 검증되지 않은 필터로 홈 그래프를 요청
        Runnable lookup = () -> service.findMainGraph(parent.getId(), child.getId(), stroke, distance);

        // then: 기본 종목으로 조용히 치환하지 않고 INVALID_INPUT으로 거부
        assertThatThrownBy(lookup::run).isInstanceOfSatisfying(SwimRecordValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(INVALID_INPUT));
    }

    @Test
    void homeGraphResultIsImmutableAndRedacted() {
        // given: 학부모·자녀 이름과 측정 시간이 포함된 홈 그래프 결과 및 가변 복사본
        saveMain(child, TODAY, FREESTYLE, 50, 40_120);
        MainGraph loaded = service.findMainGraph(parent.getId(), child.getId(), FREESTYLE, 50);
        List<MainEntry> source = new ArrayList<>(loaded.graph());

        // when: 공개 결과를 가변 목록으로 다시 구성한 뒤 원본 목록을 비움
        MainGraph copied = new MainGraph(loaded.dashboard(), loaded.today(), loaded.graphFrom(),
                loaded.stroke(), loaded.distanceM(), source);
        source.clear();

        // then: 식별·기록 값은 로그에서 가려지고 그래프는 방어 복사되어 수정할 수 없음
        assertThat(componentNames(MainGraph.class)).containsExactly(
                "dashboard", "today", "graphFrom", "stroke", "distanceM", "graph");
        assertThat(copied.toString()).contains("[REDACTED]")
                .doesNotContain(parent.getName(), child.getName(), "40120");
        assertThat(copied.graph()).containsExactly(new MainEntry(TODAY, 40_120));
        assertThatThrownBy(() -> copied.graph().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void oldPersonalBestIsIndependentOfGraphWindowAndHistoryPage() {
        // given: 그래프 범위 밖의 PB와 최근 30일의 더 느린 기록
        saveMain(child, GRAPH_FROM.minusYears(1), FREESTYLE, 50, 30_000);
        for (int offset = 0; offset < 30; offset++) {
            saveMain(child, TODAY.minusDays(offset), FREESTYLE, 50, 40_000 + offset * 10);
        }

        // when: 전체 이력의 첫 페이지와 두 번째 페이지를 각각 조회
        MainRecords first = main(0);
        MainRecords second = main(1);

        // then: 페이지당 25건이지만 PB와 30개 그래프 점은 페이지에 영향받지 않음
        assertThat(first.history().getContent()).hasSize(25);
        assertThat(second.history().getContent()).hasSize(6);
        assertThat(first.history().getTotalElements()).isEqualTo(31);
        assertThat(second.history().getContent().getLast()).isEqualTo(new MainEntry(GRAPH_FROM.minusYears(1), 30_000));
        assertThat(first.personalBestMs()).isEqualTo(30_000);
        assertThat(second.personalBestMs()).isEqualTo(30_000);
        assertThat(first.graph()).hasSize(30).isEqualTo(second.graph());
        assertThat(first.history().getContent()).extracting(MainEntry::measuredOn)
                .isSortedAccordingTo((left, right) -> right.compareTo(left));
    }

    @Test
    void selectedEventWithoutRecordsDoesNotFallBackToAnotherEvent() {
        // given: 같은 자녀의 배영 25m 기록만 있는 상태
        saveMain(child, TODAY, SwimStroke.BACKSTROKE, 25, 21_500);

        // when: 기록이 없는 자유형 50m를 조회
        MainRecords result = main(0);

        // then: 선택 조건을 유지한 채 PB·그래프·이력을 모두 비워 반환
        assertThat(result.stroke()).isEqualTo(FREESTYLE);
        assertThat(result.distanceM()).isEqualTo(50);
        assertThat(result.personalBestMs()).isNull();
        assertThat(result.graph()).isEmpty();
        assertThat(result.history()).isEmpty();
    }

    @Test
    void outOfRangeHistoryPageDoesNotClearPersonalBestOrGraph() {
        // given: 현재 선택 조건에 기록 한 건만 있는 상태
        saveMain(child, TODAY, FREESTYLE, 50, 40_120);

        // when: 전체 이력의 존재하지 않는 높은 페이지를 조회
        MainRecords result = main(100);

        // then: 이력만 비어 있고 PB와 그래프는 정상 조회
        assertThat(result.history()).isEmpty();
        assertThat(result.history().getTotalElements()).isEqualTo(1);
        assertThat(result.personalBestMs()).isEqualTo(40_120);
        assertThat(result.graph()).containsExactly(new MainEntry(TODAY, 40_120));
    }

    @Test
    void mainCorrectionImmediatelyUpdatesPersonalBestGraphAndHistory() {
        // given: 기존 PB 기록과 더 느린 기록 한 건
        SwimRecord best = saveMain(child, TODAY.minusDays(1), FREESTYLE, 50, 30_000);
        saveMain(child, TODAY, FREESTYLE, 50, 40_000);

        // when: 관리자가 기존 PB의 시간과 측정일을 수정하고 학부모가 다시 조회
        mainManagement.update(admin.getId(), best.getId(), new SwimRecordService.UpdateCommand(
                child.getId(), best.getVersion(), TODAY.minusDays(2), FREESTYLE, 50, 50_000));
        MainRecords result = main(0);

        // then: 수정된 날짜·시간을 표시하고 PB를 현재 저장값으로 다시 계산
        assertThat(result.personalBestMs()).isEqualTo(40_000);
        assertThat(result.graph()).containsExactly(
                new MainEntry(TODAY.minusDays(2), 50_000), new MainEntry(TODAY, 40_000));
        assertThat(result.history().getContent()).containsExactly(
                new MainEntry(TODAY, 40_000), new MainEntry(TODAY.minusDays(2), 50_000));
    }

    @Test
    void mainDeletionImmediatelyRemovesHistoryGraphAndPreviousPersonalBest() {
        // given: 삭제할 PB와 남겨 둘 기록
        SwimRecord best = saveMain(child, TODAY.minusDays(1), FREESTYLE, 50, 30_000);
        saveMain(child, TODAY, FREESTYLE, 50, 40_000);

        // when: 관리자가 PB를 물리 삭제한 뒤 학부모가 재조회
        mainManagement.delete(admin.getId(), best.getId(), child.getId(), best.getVersion());
        MainRecords result = main(0);

        // then: 삭제 기록은 이력·그래프에서 사라지고 남은 기록이 PB
        assertThat(result.personalBestMs()).isEqualTo(40_000);
        assertThat(result.graph()).containsExactly(new MainEntry(TODAY, 40_000));
        assertThat(result.history().getContent()).containsExactly(new MainEntry(TODAY, 40_000));
    }

    @Test
    void deletingTheLastMainRecordClearsPersonalBestGraphAndHistory() {
        // given: 선택 자녀·종목에 측정 기록이 한 건만 존재
        SwimRecord last = saveMain(child, TODAY, FREESTYLE, 50, 40_120);

        // when: 관리자가 마지막 기록을 삭제한 뒤 학부모가 다시 조회
        mainManagement.delete(admin.getId(), last.getId(), child.getId(), last.getVersion());
        MainRecords result = main(0);

        // then: 이전 PB나 그래프가 남지 않고 전체 이력도 빈 상태로 반환
        assertThat(result.personalBestMs()).isNull();
        assertThat(result.graph()).isEmpty();
        assertThat(result.history()).isEmpty();
        assertThat(result.history().getTotalElements()).isZero();
    }

    @Test
    void intervalHistoryContainsAllEventsAndOldDatesOnlyForSelectedChild() {
        // given: 자녀의 과거·현재 인터벌과 형제·타인의 기록
        saveInterval(child, GRAPH_FROM.minusYears(1), IntervalStroke.FREESTYLE_KICK, 25, 80_000, 5);
        saveInterval(child, TODAY, IntervalStroke.BUTTERFLY, 200, 240_000, 3);
        saveInterval(sibling, TODAY, IntervalStroke.FREESTYLE_KICK, 25, 50_000, 9);
        saveInterval(otherChild, TODAY, IntervalStroke.FREESTYLE_KICK, 25, 10_000, 1);

        // when: 학부모가 선택 자녀의 인터벌 전체 이력을 조회
        var result = service.findIntervals(parent.getId(), child.getId(), 0);

        // then: 기간·종목·거리 제한 없이 자녀의 두 기록만 최근 날짜순으로 반환
        assertThat(result.history().getContent()).containsExactly(
                new IntervalEntry(TODAY, IntervalStroke.BUTTERFLY, 200, 240_000, 3),
                new IntervalEntry(GRAPH_FROM.minusYears(1), IntervalStroke.FREESTYLE_KICK, 25, 80_000, 5));
    }

    @Test
    void sameDayIntervalsKeepDuplicateTrainingsAndStableIdDescendingPages() {
        // given: 같은 날 동일 조건 26건 뒤에 시간만 다른 최신 인터벌 한 건
        for (int index = 0; index < 26; index++) {
            saveInterval(child, TODAY, IntervalStroke.FREESTYLE_KICK, 50, 80_000, 5);
        }
        saveInterval(child, TODAY, IntervalStroke.FREESTYLE_KICK, 50, 90_000, 5);

        // when: 첫 페이지·두 번째 페이지·첫 페이지 재조회를 수행
        var first = service.findIntervals(parent.getId(), child.getId(), 0).history();
        var second = service.findIntervals(parent.getId(), child.getId(), 1).history();
        var repeated = service.findIntervals(parent.getId(), child.getId(), 0).history();

        // then: 최신 ID가 먼저이며 같은 값의 별도 훈련도 합치지 않고 27건 보존
        assertThat(first.getContent()).hasSize(25).isEqualTo(repeated.getContent());
        assertThat(first.getContent().getFirst().targetIntervalMs()).isEqualTo(90_000);
        assertThat(first.getContent().subList(1, 25)).allMatch(entry -> entry.targetIntervalMs() == 80_000);
        assertThat(second.getContent()).hasSize(2).allMatch(entry -> entry.targetIntervalMs() == 80_000);
        assertThat(first.getTotalElements()).isEqualTo(27);
        assertThat(second.getTotalElements()).isEqualTo(27);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void intervalSubmissionIdentityControlsEachParentsHistoryWithoutMixingChildren(boolean newSubmission) {
        // given: 서로 다른 학부모의 두 자녀를 실제 인터벌 일괄 등록으로 저장한 완료 제출
        var firstSubmission = intervalBatch(TODAY, child.getId(), otherChild.getId());
        intervalManagement.saveBatch(admin.getId(), firstSubmission);
        var original = new IntervalEntry(TODAY, IntervalStroke.FREESTYLE_KICK, 50, 80_000, 5);

        // when: 동일한 훈련을 원래 제출로 재전송하거나 새 제출로 다시 등록
        int added = intervalManagement.saveBatch(admin.getId(), newSubmission
                ? intervalBatch(TODAY, child.getId(), otherChild.getId()) : firstSubmission);

        // then: 각 학부모는 재전송이면 한 건, 새 제출이면 두 건만 보고 미참여 형제는 빈 이력
        assertThat(added).isEqualTo(newSubmission ? 2 : 0);
        List<IntervalEntry> expected = newSubmission ? List.of(original, original) : List.of(original);
        assertThat(intervalHistory(parent, child)).containsExactlyElementsOf(expected);
        assertThat(intervalHistory(otherParent, otherChild)).containsExactlyElementsOf(expected);
        assertThat(intervalHistory(parent, sibling)).isEmpty();
    }

    @Test
    void correctingOneChildsSharedBatchIntervalOnlyChangesThatParentsHistory() {
        // given: 서로 다른 학부모의 두 자녀가 같은 실제 인터벌 제출에 참여한 상태
        intervalManagement.saveBatch(admin.getId(), intervalBatch(TODAY, child.getId(), otherChild.getId()));
        var corrected = intervalManagement.findHistory(0, TODAY, child.getName(), 50,
                IntervalStroke.FREESTYLE_KICK).getContent().getFirst();
        List<IntervalEntry> otherHistory = intervalHistory(otherParent, otherChild);

        // when: 관리자가 첫 자녀의 기록만 다른 날짜·종목·거리·주기·횟수로 개별 정정
        intervalManagement.update(admin.getId(), corrected.id(), new IntervalRecordService.UpdateCommand(
                child.getId(), corrected.version(), TODAY.minusDays(1),
                IntervalStroke.BUTTERFLY_KICK, 100, 120_000, 4));

        // then: 첫 학부모 이력만 정정되고 같은 제출의 다른 자녀 이력과 미참여 형제는 불변
        assertThat(intervalHistory(parent, child)).containsExactly(
                new IntervalEntry(TODAY.minusDays(1), IntervalStroke.BUTTERFLY_KICK, 100, 120_000, 4));
        assertThat(intervalHistory(otherParent, otherChild)).isEqualTo(otherHistory);
        assertThat(intervalHistory(parent, sibling)).isEmpty();
    }

    @Test
    void deletingOneChildsSharedBatchIntervalDoesNotRemoveTheOtherParentsHistory() {
        // given: 서로 다른 학부모의 두 자녀가 실제 일괄 등록한 독립 인터벌 기록
        intervalManagement.saveBatch(admin.getId(), intervalBatch(TODAY, child.getId(), otherChild.getId()));
        var deleted = intervalManagement.findHistory(0, TODAY, child.getName(), 50,
                IntervalStroke.FREESTYLE_KICK).getContent().getFirst();
        List<IntervalEntry> otherHistory = intervalHistory(otherParent, otherChild);

        // when: 관리자가 같은 제출 중 첫 자녀의 기록만 개별 삭제
        intervalManagement.delete(admin.getId(), deleted.id(), child.getId(), deleted.version());

        // then: 첫 학부모 이력만 비워지고 같은 제출의 다른 자녀 기록은 그대로 남음
        assertThat(intervalHistory(parent, child)).isEmpty();
        assertThat(intervalHistory(otherParent, otherChild)).isEqualTo(otherHistory);
        assertThat(intervalHistory(parent, sibling)).isEmpty();
    }

    @Test
    void intervalCorrectionIsReflectedWithoutAffectingMainRecords() {
        // given: 메인 기록과 수정할 인터벌 기록 각 한 건
        saveMain(child, TODAY, FREESTYLE, 50, 40_000);
        IntervalRecord edited = saveInterval(child, TODAY, IntervalStroke.FREESTYLE_KICK, 50, 80_000, 5);

        // when: 관리자가 인터벌을 수정한 뒤 학부모가 다시 조회
        intervalManagement.update(admin.getId(), edited.getId(), new IntervalRecordService.UpdateCommand(
                child.getId(), edited.getVersion(), TODAY.minusDays(1), IntervalStroke.BUTTERFLY_KICK, 100, 120_000, 4));
        var intervals = service.findIntervals(parent.getId(), child.getId(), 0);
        MainRecords main = main(0);

        // then: 인터벌은 현재 저장 상태만 보이고 메인 PB·그래프·이력은 변함없음
        assertThat(intervals.history().getContent()).containsExactly(
                new IntervalEntry(TODAY.minusDays(1), IntervalStroke.BUTTERFLY_KICK, 100, 120_000, 4));
        assertThat(main.personalBestMs()).isEqualTo(40_000);
        assertThat(main.graph()).containsExactly(new MainEntry(TODAY, 40_000));
        assertThat(main.history().getContent()).containsExactly(new MainEntry(TODAY, 40_000));
    }

    @Test
    void intervalDeletionRemovesOnlyTheSelectedRowAndLeavesMainRecordsUnchanged() {
        // given: 메인 기록과 같은 날짜의 서로 다른 인터벌 두 건
        saveMain(child, TODAY, FREESTYLE, 50, 40_000);
        saveInterval(child, TODAY, IntervalStroke.FREESTYLE_KICK, 50, 80_000, 5);
        IntervalRecord deleted = saveInterval(child, TODAY, IntervalStroke.BREASTSTROKE, 25, 60_000, 3);

        // when: 관리자가 인터벌 한 건을 물리 삭제한 뒤 학부모가 다시 조회
        intervalManagement.delete(admin.getId(), deleted.getId(), child.getId(), deleted.getVersion());
        var intervals = service.findIntervals(parent.getId(), child.getId(), 0);
        MainRecords main = main(0);

        // then: 삭제 행만 사라지고 남은 인터벌과 메인 기록은 원래 값을 유지
        assertThat(intervals.history().getContent()).containsExactly(
                new IntervalEntry(TODAY, IntervalStroke.FREESTYLE_KICK, 50, 80_000, 5));
        assertThat(main.personalBestMs()).isEqualTo(40_000);
        assertThat(main.history().getContent()).containsExactly(new MainEntry(TODAY, 40_000));
    }

    @Test
    void intervalOnlyChildHasNoMainPersonalBestOrGraph() {
        // given: 인터벌 페이스만 등록되어 있고 실제 메인 측정 기록은 없는 자녀
        saveInterval(child, TODAY, IntervalStroke.FREESTYLE, 50, 30_000, 5);

        // when: 같은 자녀·자유형·50m의 메인 기록을 조회
        MainRecords result = main(0);

        // then: 인터벌 페이스를 실제 기록으로 섞지 않아 모든 메인 결과가 비어 있음
        assertThat(result.personalBestMs()).isNull();
        assertThat(result.graph()).isEmpty();
        assertThat(result.history()).isEmpty();
    }

    @Test
    void inactiveOwnedChildRetainsMainAndIntervalReadAccess() {
        // given: 실제 일괄 등록으로 두 종류의 과거 기록을 남기고 학생 관리에서 INACTIVE로 전환
        registerChildRecords(TODAY.minusDays(2));
        childManagement.update(child.getId(),
                new ChildUpdateCommand(child.getName(), ChildStatus.INACTIVE, SwimLevel.UNASSESSED));

        // when: 활성 학부모가 해당 자녀의 메인 및 인터벌을 조회
        MainRecords main = main(0);
        var intervals = service.findIntervals(parent.getId(), child.getId(), 0);

        // then: 비활성 자녀의 과거 기록과 자녀 선택 항목을 계속 제공
        assertThat(childManagement.find(child.getId()).status()).isEqualTo(ChildStatus.INACTIVE);
        assertThat(main.history().getContent()).containsExactly(new MainEntry(TODAY.minusDays(2), 40_000));
        assertThat(intervals.history().getContent()).containsExactly(
                new IntervalEntry(TODAY.minusDays(2), IntervalStroke.FREESTYLE_KICK, 50, 80_000, 5));
        assertThat(main.dashboard().selectableChildren()).extracting(summary -> summary.childId())
                .contains(child.getId());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void managedInactiveChildCannotAddTodayOrMissingPastRecordsAndKeepsParentHistory(int daysAgo) {
        // given: 실제 두 종류의 기록 등록 후 학생 관리에서 비활성화한 자녀와 기록이 없는 날짜
        registerChildRecords(TODAY.minusDays(2));
        childManagement.update(child.getId(),
                new ChildUpdateCommand(child.getName(), ChildStatus.INACTIVE, SwimLevel.UNASSESSED));
        LocalDate missingDate = TODAY.minusDays(daysAgo);
        MainRecords mainBefore = main(0);
        List<IntervalEntry> intervalsBefore = intervalHistory(parent, child);

        // when: 오늘 기록 또는 과거 누락 기록을 메인·인터벌 일괄 등록으로 추가 시도
        assertThatThrownBy(() -> mainManagement.saveBatch(admin.getId(), new SwimRecordService.BatchCommand(
                missingDate, FREESTYLE, 50,
                List.of(new SwimRecordService.Entry(child.getId(), null, null, 30_000)))))
                .isInstanceOfSatisfying(SwimRecordValidationException.class,
                        exception -> assertThat(exception.getReason()).isEqualTo(INACTIVE_CHILD));
        assertThatThrownBy(() -> intervalManagement.saveBatch(admin.getId(),
                intervalBatch(missingDate, child.getId())))
                .isInstanceOfSatisfying(SwimRecordValidationException.class,
                        exception -> assertThat(exception.getReason()).isEqualTo(INACTIVE_CHILD));

        // then: 두 추가 요청을 거부하며 학부모 PB·그래프·전체 이력과 자녀 선택은 유지
        MainRecords mainAfter = main(0);
        assertThat(mainAfter.personalBestMs()).isEqualTo(mainBefore.personalBestMs());
        assertThat(mainAfter.graph()).isEqualTo(mainBefore.graph());
        assertThat(mainAfter.history().getContent()).isEqualTo(mainBefore.history().getContent());
        assertThat(intervalHistory(parent, child)).isEqualTo(intervalsBefore);
        assertThat(mainAfter.dashboard().selectableChildren()).extracting(summary -> summary.childId())
                .contains(child.getId());
    }

    @Test
    void managedInactiveChildExistingCorrectionsAreStillVisibleToParent() {
        // given: 실제 메인·인터벌 기록 등록 뒤 학생 관리에서 비활성화한 자녀
        registerChildRecords(TODAY.minusDays(2));
        childManagement.update(child.getId(),
                new ChildUpdateCommand(child.getName(), ChildStatus.INACTIVE, SwimLevel.UNASSESSED));
        var mainRecord = mainManagement.findHistory(0).getContent().getFirst();
        var intervalRecord = intervalManagement.findHistory(0, null, null, null, null).getContent().getFirst();

        // when: 새 행을 만들지 않고 비활성 자녀의 기존 메인·인터벌 기록을 개별 정정
        mainManagement.update(admin.getId(), mainRecord.id(), new SwimRecordService.UpdateCommand(
                child.getId(), mainRecord.version(), TODAY.minusDays(1), FREESTYLE, 50, 39_000));
        intervalManagement.update(admin.getId(), intervalRecord.id(), new IntervalRecordService.UpdateCommand(
                child.getId(), intervalRecord.version(), TODAY.minusDays(1),
                IntervalStroke.FREESTYLE_KICK, 50, 90_000, 6));

        // then: 정정을 허용하고 학부모 PB·그래프·이력에 각 최신 값이 반영됨
        MainRecords main = main(0);
        assertThat(childManagement.find(child.getId()).status()).isEqualTo(ChildStatus.INACTIVE);
        assertThat(main.personalBestMs()).isEqualTo(39_000);
        assertThat(main.graph()).containsExactly(new MainEntry(TODAY.minusDays(1), 39_000));
        assertThat(main.history().getContent()).containsExactly(new MainEntry(TODAY.minusDays(1), 39_000));
        assertThat(intervalHistory(parent, child)).containsExactly(
                new IntervalEntry(TODAY.minusDays(1), IntervalStroke.FREESTYLE_KICK, 50, 90_000, 6));
    }

    @Test
    void managedInactiveChildExistingDeletionClearsRecordsWithoutRemovingParentAccess() {
        // given: 실제 두 종류 기록 등록과 학생 관리의 비활성 전환을 마친 자녀
        registerChildRecords(TODAY.minusDays(2));
        childManagement.update(child.getId(),
                new ChildUpdateCommand(child.getName(), ChildStatus.INACTIVE, SwimLevel.UNASSESSED));
        var mainRecord = mainManagement.findHistory(0).getContent().getFirst();
        var intervalRecord = intervalManagement.findHistory(0, null, null, null, null).getContent().getFirst();

        // when: 관리자가 비활성 자녀의 기존 메인·인터벌 기록을 각각 개별 삭제
        mainManagement.delete(admin.getId(), mainRecord.id(), child.getId(), mainRecord.version());
        intervalManagement.delete(admin.getId(), intervalRecord.id(), child.getId(), intervalRecord.version());

        // then: 삭제된 기록의 PB·그래프·이력은 비워지되 학부모 자녀 선택과 조회 접근은 유지
        MainRecords main = main(0);
        assertThat(childManagement.find(child.getId()).status()).isEqualTo(ChildStatus.INACTIVE);
        assertThat(main.personalBestMs()).isNull();
        assertThat(main.graph()).isEmpty();
        assertThat(main.history()).isEmpty();
        assertThat(intervalHistory(parent, child)).isEmpty();
        assertThat(main.dashboard().selectableChildren()).extracting(summary -> summary.childId())
                .contains(child.getId());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void otherParentsChildIsRejectedForBothRecordKinds(boolean interval) {
        // given: 다른 학부모 소유 자녀에 메인·인터벌 기록이 있는 상태
        saveMain(otherChild, TODAY, FREESTYLE, 50, 20_000);
        saveInterval(otherChild, TODAY, IntervalStroke.FREESTYLE, 50, 20_000, 5);

        // when: 현재 학부모가 타인의 자녀 식별자로 기록을 요청
        Runnable lookup = () -> find(interval, parent.getId(), otherChild.getId());

        // then: 기록 존재와 관계없이 공통 자녀 찾기 실패로 차단
        assertThatThrownBy(lookup::run).isInstanceOf(ChildDashboardNotFoundException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void missingChildIsRejectedLikeAnUnownedChild(boolean interval) {
        // given: 현재 학부모에게 존재하지 않는 자녀 식별자
        long missingChildId = Long.MAX_VALUE;

        // when: 존재하지 않는 자녀의 메인 또는 인터벌 기록을 요청
        Runnable lookup = () -> find(interval, parent.getId(), missingChildId);

        // then: 다른 학부모 소유 자녀와 같은 예외로 처리
        assertThatThrownBy(lookup::run).isInstanceOf(ChildDashboardNotFoundException.class);
    }

    @ParameterizedTest
    @MethodSource("unavailableAccounts")
    void inactiveOrNonParentAccountCannotReadEitherRecordKind(String account, boolean interval) {
        // given: 초대 대기·정지·탈퇴 학부모 또는 관리자 계정
        long accountId;
        if ("admin".equals(account)) {
            accountId = admin.getId();
        } else if ("invited".equals(account)) {
            accountId = users.saveAndFlush(AppUser.createInvitedParent("초대 학부모", null, null)).getId();
        } else {
            if ("suspended".equals(account)) parent.suspend();
            else parent.withdraw();
            users.saveAndFlush(parent);
            accountId = parent.getId();
        }

        // when: 활성 학부모가 아닌 계정으로 자녀 기록을 요청
        Runnable lookup = () -> find(interval, accountId, child.getId());

        // then: 자녀 소유권이나 기록을 반환하기 전에 계정 접근을 거부
        assertThatThrownBy(lookup::run).isInstanceOf(UnavailableParentAccountException.class);
    }

    @ParameterizedTest
    @MethodSource("invalidMainSelections")
    void invalidMainSelectionIsRejectedInsteadOfSilentlyReplacingIt(SwimStroke stroke, int distance, int page) {
        // given: 소유권이 있는 자녀와 지원하지 않는 영법·거리·페이지 중 하나

        // when: 검증되지 않은 선택 조건으로 메인 기록을 요청
        Runnable lookup = () -> service.findMain(parent.getId(), child.getId(), stroke, distance, page);

        // then: 다른 기본 선택으로 바꾸지 않고 INVALID_INPUT으로 거부
        assertThatThrownBy(lookup::run).isInstanceOfSatisfying(SwimRecordValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(INVALID_INPUT));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, Integer.MAX_VALUE})
    void invalidIntervalPageIsRejected(int page) {
        // given: 소유권이 있는 자녀와 음수 또는 JPA offset 한계를 넘는 페이지

        // when: 유효하지 않은 인터벌 이력 페이지를 조회
        Runnable lookup = () -> service.findIntervals(parent.getId(), child.getId(), page);

        // then: 잘못된 페이지를 조용히 치환하지 않고 INVALID_INPUT으로 거부
        assertThatThrownBy(lookup::run).isInstanceOfSatisfying(SwimRecordValidationException.class,
                exception -> assertThat(exception.getReason()).isEqualTo(INVALID_INPUT));
    }

    @Test
    void exposedRecordEntriesContainOnlyReadOnlyDisplayFieldsAndRedactLogs() {
        // given: 학부모 이름·자녀 이름과 두 종류의 기록이 있는 조회 결과
        saveMain(child, TODAY, FREESTYLE, 50, 40_120);
        saveInterval(child, TODAY, IntervalStroke.FREESTYLE_KICK, 50, 80_000, 5);

        // when: 공개 DTO의 구성요소와 로그 문자열을 확인
        MainRecords main = main(0);
        var intervals = service.findIntervals(parent.getId(), child.getId(), 0);

        // then: 기록 ID·작성자·version·연락처를 노출하지 않고 값과 자녀 정보도 로그에서 가림
        assertThat(componentNames(MainEntry.class)).containsExactly("measuredOn", "elapsedMs");
        assertThat(componentNames(IntervalEntry.class)).containsExactly(
                "performedOn", "stroke", "distanceM", "targetIntervalMs", "plannedRepetitions");
        assertThat(main.toString()).doesNotContain(parent.getName(), child.getName(), "40120");
        assertThat(intervals.toString()).doesNotContain(parent.getName(), child.getName(), "80000");
        assertThat(main.graph().getFirst().toString()).contains("[REDACTED]").doesNotContain("40120");
        assertThat(intervals.history().getContent().getFirst().toString()).contains("[REDACTED]").doesNotContain("80000");
    }

    @Test
    void graphAndHistoryContentsCannotBeMutatedThroughTheResult() {
        // given: 측정 기록 한 건과 결과를 다시 구성할 가변 그래프 목록
        saveMain(child, TODAY, FREESTYLE, 50, 40_120);
        MainRecords loaded = main(0);
        List<MainEntry> source = new ArrayList<>(loaded.graph());

        // when: 공개 결과를 만든 뒤 원본 목록을 비움
        MainRecords copied = new MainRecords(loaded.dashboard(), loaded.today(), loaded.graphFrom(),
                loaded.stroke(), loaded.distanceM(), loaded.personalBestMs(), source, loaded.history());
        source.clear();

        // then: 그래프는 방어적으로 복사되며 조회 결과 목록은 외부 수정 불가
        assertThat(copied.graph()).hasSize(1);
        assertThatThrownBy(() -> copied.graph().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> copied.history().getContent().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    private static Stream<Arguments> unavailableAccounts() {
        return Stream.of("invited", "suspended", "withdrawn", "admin")
                .flatMap(account -> Stream.of(Arguments.of(account, false), Arguments.of(account, true)));
    }

    private static Stream<Arguments> invalidMainSelections() {
        return Stream.of(Arguments.of(null, 50, 0), Arguments.of(FREESTYLE, 0, 0),
                Arguments.of(FREESTYLE, 75, 0), Arguments.of(FREESTYLE, 50, -1),
                Arguments.of(FREESTYLE, 50, Integer.MAX_VALUE));
    }

    private static Stream<Arguments> invalidHomeGraphSelections() {
        return Stream.of(Arguments.of(null, 50), Arguments.of(FREESTYLE, 0),
                Arguments.of(FREESTYLE, 75));
    }

    private static List<String> componentNames(Class<?> type) {
        return Arrays.stream(type.getRecordComponents()).map(component -> component.getName()).toList();
    }

    private MainRecords main(int page) {
        return service.findMain(parent.getId(), child.getId(), FREESTYLE, 50, page);
    }

    private List<IntervalEntry> intervalHistory(AppUser owner, Child student) {
        return service.findIntervals(owner.getId(), student.getId(), 0).history().getContent();
    }

    private IntervalRecordService.BatchCommand intervalBatch(LocalDate performedOn, Long... childIds) {
        return new IntervalRecordService.BatchCommand(UUID.randomUUID().toString(), performedOn,
                IntervalStroke.FREESTYLE_KICK, 50, 80_000, 5, List.of(childIds));
    }

    private void registerChildRecords(LocalDate measuredOn) {
        mainManagement.saveBatch(admin.getId(), new SwimRecordService.BatchCommand(measuredOn, FREESTYLE, 50,
                List.of(new SwimRecordService.Entry(child.getId(), null, null, 40_000))));
        intervalManagement.saveBatch(admin.getId(), intervalBatch(measuredOn, child.getId()));
    }

    private void find(boolean interval, long parentId, long childId) {
        if (interval) service.findIntervals(parentId, childId, 0);
        else service.findMain(parentId, childId, FREESTYLE, 50, 0);
    }

    private AppUser activeParent(String loginId, String name) {
        AppUser user = AppUser.createInvitedParent(name, "010-0000-0000", loginId + "@example.com");
        user.completeInvitation(loginId, "{noop}password");
        return users.saveAndFlush(user);
    }

    private SwimRecord saveMain(Child student, LocalDate measuredOn, SwimStroke stroke, int distance, int elapsed) {
        return mainRecords.saveAndFlush(SwimRecord.create(student.getId(), measuredOn, stroke, distance, elapsed, admin.getId()));
    }

    private IntervalRecord saveInterval(Child student, LocalDate performedOn, IntervalStroke stroke,
                                         int distance, int interval, int repetitions) {
        return intervalRecords.saveAndFlush(IntervalRecord.create(student.getId(), performedOn, stroke, distance,
                interval, repetitions, admin.getId()));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean
        @Primary
        Clock parentRecordTestClock() {
            return Clock.fixed(Instant.parse("2026-05-30T15:30:00Z"), ZoneOffset.UTC);
        }
    }
}
