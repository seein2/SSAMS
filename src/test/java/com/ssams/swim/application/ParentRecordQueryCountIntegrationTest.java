package com.ssams.swim.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.application.MyChildSummary;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.swim.domain.IntervalRecord;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static com.ssams.swim.domain.SwimStroke.FREESTYLE;
import static org.assertj.core.api.Assertions.assertThat;

@Import({TestcontainersConfiguration.class, ParentRecordQueryCountIntegrationTest.FixedClockConfiguration.class})
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "ssams.schedule.official-holiday.service-key="
})
@DisplayName("학부모 기록 조회 쿼리 수·조회량 통합 테스트")
class ParentRecordQueryCountIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 3);
    private static final int PAGE_SIZE = 25;
    private static final int INTERVAL_DAYS_PER_PAGE = 5;
    private static final int INTERVAL_SESSIONS_PER_DAY = 10;
    private static final long MAX_MAIN_QUERY_COUNT = 7;
    private static final long MAX_HOME_GRAPH_QUERY_COUNT = 4;
    private static final long MAX_INTERVAL_QUERY_COUNT = 6;

    @Autowired ParentRecordService service;
    @Autowired AppUserRepository users;
    @Autowired ChildRepository children;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManagerFactory entityManagerFactory;

    private AppUser admin;
    private AppUser parent;
    private AppUser otherParent;

    @BeforeEach
    void cleanDatabase() {
        jdbc.update("DELETE FROM interval_record");
        jdbc.update("DELETE FROM interval_record_submission");
        jdbc.update("DELETE FROM swim_record");
        jdbc.update("DELETE FROM account_invitation");
        children.deleteAllInBatch();
        users.deleteAllInBatch();
        admin = users.saveAndFlush(AppUser.createAdmin("query-record-admin", "{noop}password", "관리자"));
        parent = saveActiveParent("query-record-parent", "조회 학부모");
        otherParent = saveActiveParent("query-record-other", "다른 학부모");
    }

    @Test
    @DisplayName("메인 기록이 천 건을 넘어도 고정 쿼리 수와 3개월 그래프·25행 이력·자녀 범위를 유지한다")
    void mainRecordGrowthDoesNotIncreaseQueryCountOrLoadUnboundedHistory() {
        // given: 비활성 자녀의 최근 30개 기록과 오래된 PB, 같은 학부모의 활성 형제 및 다른 학부모 자녀
        Child selected = saveChild(parent, "선택 비활성 학생", ChildStatus.INACTIVE);
        Child sibling = saveChild(parent, "활성 형제", ChildStatus.ACTIVE);
        Child unrelated = saveChild(otherParent, "다른 집 학생", ChildStatus.ACTIVE);
        insertMainRecords(selected.getId(), FREESTYLE, 50, 0, 30, 60_000);
        insertMainRecords(selected.getId(), FREESTYLE, 50, 3_650, 1, 40_000);
        Statistics statistics = statistics();
        statistics.clear();

        // when: 첫 조회 후 오래된 기록과 더 빠른 형제·타 학부모·다른 종목 기록을 추가하여 같은 화면을 재조회
        ParentRecordService.MainRecords small = service.findMain(parent.getId(), selected.getId(), FREESTYLE, 50, 0);
        long smallQueryCount = statistics.getPrepareStatementCount();
        insertMainRecords(selected.getId(), FREESTYLE, 50, 30, 970, 70_000);
        insertMainRecords(sibling.getId(), FREESTYLE, 50, 0, 300, 10_000);
        insertMainRecords(unrelated.getId(), FREESTYLE, 50, 0, 300, 20_000);
        insertMainRecords(selected.getId(), SwimStroke.BACKSTROKE, 50, 0, 100, 30_000);
        insertMainRecords(selected.getId(), FREESTYLE, 100, 0, 100, 35_000);
        statistics.clear();
        ParentRecordService.MainRecords large = service.findMain(parent.getId(), selected.getId(), FREESTYLE, 50, 0);
        long largeQueryCount = statistics.getPrepareStatementCount();
        long loadedMainRecords = statistics.getEntityStatistics(SwimRecord.class.getName()).getLoadCount();
        long loadedEntities = statistics.getEntityLoadCount();

        // then: 전체 PB는 유지하되 그래프·페이지·학부모 범위만 조회하고 데이터 증가가 추가 쿼리나 전체 로딩을 만들지 않음
        assertThat(smallQueryCount).isPositive().isLessThanOrEqualTo(MAX_MAIN_QUERY_COUNT);
        assertThat(largeQueryCount).isEqualTo(smallQueryCount);
        assertThat(small.history().getTotalElements()).isEqualTo(31);
        assertThat(large.history().getTotalElements()).isEqualTo(1_001);
        assertThat(large.history().getSize()).isEqualTo(PAGE_SIZE);
        assertThat(large.history().getContent()).hasSize(PAGE_SIZE).isEqualTo(small.history().getContent());
        assertThat(small.personalBestMs()).isEqualTo(40_000);
        assertThat(large.personalBestMs()).isEqualTo(40_000);
        assertThat(large.today()).isEqualTo(TODAY);
        assertThat(large.graphFrom()).isEqualTo(TODAY.minusMonths(3));
        int graphDays = Math.toIntExact(ChronoUnit.DAYS.between(TODAY.minusMonths(3), TODAY) + 1);
        assertThat(small.graph()).hasSize(30);
        assertThat(large.graph()).hasSize(graphDays).hasSizeLessThanOrEqualTo(94);
        assertThat(large.graph()).extracting(SwimRecordGraphService.MainEntry::measuredOn)
                .doesNotHaveDuplicates().isSorted()
                .startsWith(TODAY.minusMonths(3)).endsWith(TODAY);
        assertThat(large.graph()).allSatisfy(entry -> {
            assertThat(entry.measuredOn()).isBetween(TODAY.minusMonths(3), TODAY);
            assertThat(entry.elapsedMs()).isGreaterThanOrEqualTo(60_000);
        });
        assertThat(large.dashboard().selectedChildName()).isEqualTo("선택 비활성 학생");
        assertThat(large.dashboard().selectableChildren()).extracting(MyChildSummary::childId)
                .containsExactlyInAnyOrder(selected.getId(), sibling.getId());
        assertThat(loadedMainRecords).isPositive().isLessThanOrEqualTo(graphDays + PAGE_SIZE);
        assertThat(loadedEntities).isLessThanOrEqualTo(graphDays + PAGE_SIZE + 2);
    }

    @Test
    @DisplayName("홈 그래프는 메인 기록이 천 건으로 늘어도 고정 쿼리로 최근 3개월만 로딩한다")
    void homeGraphGrowthDoesNotIncreaseQueryCountOrLoadAllHistory() {
        // given: 비활성 자녀의 최근 30일 기록과 오래된 기록, 같은 학부모의 형제 및 다른 학부모 자녀
        Child selected = saveChild(parent, "홈 선택 비활성 학생", ChildStatus.INACTIVE);
        Child sibling = saveChild(parent, "홈 활성 형제", ChildStatus.ACTIVE);
        Child unrelated = saveChild(otherParent, "홈 다른 집 학생", ChildStatus.ACTIVE);
        insertMainRecords(selected.getId(), FREESTYLE, 50, 0, 30, 60_000);
        insertMainRecords(selected.getId(), FREESTYLE, 50, 3_650, 1, 40_000);
        Statistics statistics = statistics();
        statistics.clear();

        // when: 첫 조회 후 선택 자녀의 오래된 이력과 형제·타인·다른 종목 기록을 크게 늘려 재조회
        ParentRecordService.MainGraph small = service.findMainGraph(
                parent.getId(), selected.getId(), FREESTYLE, 50);
        long smallQueryCount = statistics.getPrepareStatementCount();
        insertMainRecords(selected.getId(), FREESTYLE, 50, 30, 970, 70_000);
        insertMainRecords(sibling.getId(), FREESTYLE, 50, 0, 300, 10_000);
        insertMainRecords(unrelated.getId(), FREESTYLE, 50, 0, 300, 20_000);
        insertMainRecords(selected.getId(), SwimStroke.BACKSTROKE, 50, 0, 100, 30_000);
        insertMainRecords(selected.getId(), FREESTYLE, 100, 0, 100, 35_000);
        statistics.clear();
        ParentRecordService.MainGraph large = service.findMainGraph(
                parent.getId(), selected.getId(), FREESTYLE, 50);
        long largeQueryCount = statistics.getPrepareStatementCount();
        long loadedMainRecords = statistics.getEntityStatistics(SwimRecord.class.getName()).getLoadCount();
        long loadedEntities = statistics.getEntityLoadCount();

        // then: 데이터 총량과 무관하게 선택 조건의 최근 3개월만 고정 쿼리·최대 94개 엔티티로 반환
        int graphDays = Math.toIntExact(ChronoUnit.DAYS.between(TODAY.minusMonths(3), TODAY) + 1);
        assertThat(smallQueryCount).isPositive().isLessThanOrEqualTo(MAX_HOME_GRAPH_QUERY_COUNT);
        assertThat(largeQueryCount).isEqualTo(smallQueryCount);
        assertThat(small.graph()).hasSize(30);
        assertThat(large.graph()).hasSize(graphDays).hasSizeLessThanOrEqualTo(94);
        assertThat(large.graph()).extracting(SwimRecordGraphService.MainEntry::measuredOn)
                .doesNotHaveDuplicates().isSorted()
                .startsWith(TODAY.minusMonths(3)).endsWith(TODAY);
        assertThat(large.graph()).allSatisfy(entry -> {
            assertThat(entry.measuredOn()).isBetween(TODAY.minusMonths(3), TODAY);
            assertThat(entry.elapsedMs()).isGreaterThanOrEqualTo(60_000);
        });
        assertThat(large.dashboard().selectedChildName()).isEqualTo("홈 선택 비활성 학생");
        assertThat(large.dashboard().selectableChildren()).extracting(MyChildSummary::childId)
                .containsExactlyInAnyOrder(selected.getId(), sibling.getId());
        assertThat(loadedMainRecords).isPositive().isLessThanOrEqualTo(graphDays);
        assertThat(loadedEntities).isLessThanOrEqualTo(graphDays + 2);
    }

    @Test
    @DisplayName("인터벌 기록이 천 건으로 늘어도 고정 쿼리 수로 선택 자녀의 최근 5일만 로딩한다")
    void intervalRecordGrowthDoesNotIncreaseQueryCountOrLoadOtherChildren() {
        // given: 6일에 걸쳐 매일 10개 인터벌 기록이 있는 활성 자녀와 비활성 형제, 다른 학부모의 자녀
        Child selected = saveChild(parent, "선택 활성 학생", ChildStatus.ACTIVE);
        Child sibling = saveChild(parent, "비활성 형제", ChildStatus.INACTIVE);
        Child unrelated = saveChild(otherParent, "다른 집 학생", ChildStatus.ACTIVE);
        insertIntervals(selected.getId(), 0, 60, 80_000);
        Statistics statistics = statistics();
        statistics.clear();

        // when: 동일 조건의 반복 훈련을 포함해 천 건으로 늘리고 다른 학생들의 기록도 추가한 뒤 재조회
        ParentRecordService.IntervalRecords small = service.findIntervals(parent.getId(), selected.getId(), 0);
        long smallQueryCount = statistics.getPrepareStatementCount();
        long smallLoadedIntervals = statistics.getEntityStatistics(IntervalRecord.class.getName()).getLoadCount();
        insertIntervals(selected.getId(), 60, 940, 80_000);
        insertIntervals(sibling.getId(), 0, 300, 30_000);
        insertIntervals(unrelated.getId(), 0, 300, 40_000);
        statistics.clear();
        ParentRecordService.IntervalRecords large = service.findIntervals(parent.getId(), selected.getId(), 0);
        long largeQueryCount = statistics.getPrepareStatementCount();
        long largeLoadedIntervals = statistics.getEntityStatistics(IntervalRecord.class.getName()).getLoadCount();
        long loadedEntities = statistics.getEntityLoadCount();

        // then: 전체 날짜 수와 관계없이 고정 쿼리로 선택 자녀의 최근 5일·하루 10세션만 일괄 조회
        assertThat(smallQueryCount).isPositive().isLessThanOrEqualTo(MAX_INTERVAL_QUERY_COUNT);
        assertThat(largeQueryCount).isEqualTo(smallQueryCount);
        assertThat(small.history().getTotalElements()).isEqualTo(6);
        assertThat(large.history().getTotalElements()).isEqualTo(100);
        assertThat(large.history().getSize()).isEqualTo(INTERVAL_DAYS_PER_PAGE);
        assertThat(large.history().getContent()).hasSize(INTERVAL_DAYS_PER_PAGE).isEqualTo(small.history().getContent());
        assertThat(large.history()).allSatisfy(day -> assertThat(day.sessions()).hasSize(INTERVAL_SESSIONS_PER_DAY));
        assertThat(large.history().stream().flatMap(day -> day.sessions().stream())).allSatisfy(entry -> {
            assertThat(entry.config().stroke()).isEqualTo("자유형 발차기");
            assertThat(entry.config().distance()).isEqualTo(50);
            assertThat(entry.config().interval()).isEqualTo(80_000);
            assertThat(entry.config().repetitions()).isEqualTo(1);
            assertThat(entry.student().id()).isEqualTo(selected.getId().toString());
            assertThat(entry.student().records()).hasSize(1);
            assertThat(entry.student().averageMs()).isEqualTo(45_250L);
        });
        assertThat(large.dashboard().selectableChildren()).extracting(MyChildSummary::childId)
                .containsExactlyInAnyOrder(selected.getId(), sibling.getId());
        assertThat(smallLoadedIntervals).isEqualTo(INTERVAL_DAYS_PER_PAGE * INTERVAL_SESSIONS_PER_DAY);
        assertThat(largeLoadedIntervals).isEqualTo(smallLoadedIntervals);
        assertThat(loadedEntities).isLessThanOrEqualTo(INTERVAL_DAYS_PER_PAGE * INTERVAL_SESSIONS_PER_DAY + 2);
    }

    private AppUser saveActiveParent(String loginId, String name) {
        AppUser user = AppUser.createInvitedParent(name, null, null);
        user.completeInvitation(loginId, "{noop}password");
        return users.saveAndFlush(user);
    }

    private Child saveChild(AppUser owner, String name, ChildStatus status) {
        return children.saveAndFlush(Child.create(owner, name, status, SwimLevel.UNASSESSED));
    }

    private void insertMainRecords(long childId, SwimStroke stroke, int distanceM,
                                   int firstDayOffset, int count, int elapsedMs) {
        List<Object[]> rows = IntStream.range(0, count)
                .mapToObj(index -> new Object[]{childId, TODAY.minusDays(firstDayOffset + index),
                        stroke.name(), distanceM, elapsedMs, admin.getId()})
                .toList();
        jdbc.batchUpdate("""
                INSERT INTO swim_record
                    (child_id, measured_on, stroke, distance_m, elapsed_ms, created_by, version, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 0, CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6))
                """, rows);
    }

    private void insertIntervals(long childId, int firstTrainingOffset, int count, int targetIntervalMs) {
        List<Object[]> rows = IntStream.range(0, count).mapToObj(index -> {
            LocalDate date = TODAY.minusDays((firstTrainingOffset + index) / 10);
            Instant start = date.atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant();
            String rounds = "[{\"status\":\"complete\",\"start\":" + start.toEpochMilli()
                    + ",\"finish\":" + (start.toEpochMilli() + 45_250) + ",\"elapsedMs\":45250}]";
            return new Object[]{childId, date, targetIntervalMs, admin.getId(), UUID.randomUUID().toString(),
                    java.sql.Timestamp.from(start.plusSeconds(60)), rounds};
        }).toList();
        jdbc.batchUpdate("""
                INSERT INTO interval_record
                    (child_id, performed_on, stroke, distance_m, target_interval_ms, repetitions,
                     created_by, created_at, client_session_id, student_order, child_name, completed_at, rounds_json)
                VALUES (?, ?, 'FREESTYLE_KICK', 50, ?, 1, ?, CURRENT_TIMESTAMP(6), ?, 0, '측정 학생', ?, ?)
                """, rows);
    }

    private Statistics statistics() {
        return entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean
        @Primary
        Clock parentRecordQueryClock() {
            return Clock.fixed(Instant.parse("2026-09-03T01:00:00Z"), ZoneOffset.UTC);
        }
    }
}
