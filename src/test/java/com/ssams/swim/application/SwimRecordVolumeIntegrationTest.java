package com.ssams.swim.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.Page;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.ssams.swim.domain.SwimStroke.BACKSTROKE;
import static com.ssams.swim.domain.SwimStroke.BREASTSTROKE;
import static com.ssams.swim.domain.SwimStroke.BUTTERFLY;
import static com.ssams.swim.domain.SwimStroke.FREESTYLE;
import static org.assertj.core.api.Assertions.assertThat;

@Import({TestcontainersConfiguration.class, SwimRecordVolumeIntegrationTest.FixedClockConfiguration.class})
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "ssams.schedule.official-holiday.service-key="
})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("학생 70명의 연간 수영 기록 102,200건 조회 통합 테스트")
class SwimRecordVolumeIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 13);
    private static final int STUDENT_COUNT = 70;
    private static final int DAYS = 365;
    private static final int PAGE_SIZE = 25;
    private static final int SELECTED_STUDENT = 35;
    private static final List<SwimStroke> STROKES = List.of(FREESTYLE, BACKSTROKE, BREASTSTROKE, BUTTERFLY);
    private static final int TOTAL_RECORDS = STUDENT_COUNT * DAYS * STROKES.size();

    @Autowired SwimRecordService staffRecords;
    @Autowired ParentRecordService parentRecords;
    @Autowired AppUserRepository users;
    @Autowired ChildRepository children;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired EntityManagerFactory entityManagerFactory;

    private final List<Long> childIds = new ArrayList<>();
    private long selectedParentId;

    @BeforeAll
    void prepareOneYearOfRecordsInTestContainer() {
        transactionTemplate.executeWithoutResult(status -> {
            AppUser admin = users.saveAndFlush(AppUser.createAdmin(
                    "volume-admin", "{noop}password", "규모 검증 관리자"));
            for (int student = 0; student < STUDENT_COUNT; student++) {
                AppUser parent = AppUser.createInvitedParent("규모 검증 학부모 " + student, null, null);
                parent.completeInvitation("volume-parent-" + student, "{noop}password");
                parent = users.saveAndFlush(parent);
                Child child = children.saveAndFlush(Child.create(
                        parent, studentName(student), ChildStatus.ACTIVE, SwimLevel.UNASSESSED));
                childIds.add(child.getId());
                if (student == SELECTED_STUDENT) {
                    selectedParentId = parent.getId();
                }
                List<Object[]> rows = new ArrayList<>(DAYS * STROKES.size());
                for (int day = 0; day < DAYS; day++) {
                    for (SwimStroke stroke : STROKES) {
                        rows.add(new Object[]{child.getId(), TODAY.minusDays(day), stroke.name(),
                                elapsedMs(student, stroke, day), admin.getId()});
                    }
                }
                jdbc.batchUpdate("""
                        INSERT INTO swim_record
                            (child_id, measured_on, stroke, distance_m, elapsed_ms,
                             created_by, version, created_at, updated_at)
                        VALUES (?, ?, ?, 50, ?, ?, 0, CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6))
                        """, rows);
            }
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM swim_record", Integer.class))
                .isEqualTo(TOTAL_RECORDS);
    }

    @Test
    @DisplayName("연간 102,200건 중 과거 날짜 등록부는 해당 종목의 학생 70행과 각 학생의 전체 기간 PB만 반환한다")
    void historicalRegisterRemainsBoundedToSeventyStudents() {
        // given: 학생 70명이 365일 동안 매일 네 영법을 측정했고 가장 오래된 날짜에 각자의 PB가 있음
        LocalDate oldestDate = TODAY.minusDays(DAYS - 1);
        Statistics statistics = statistics();
        statistics.clear();

        // when: 출시 시 이관할 가장 오래된 날짜의 자유형 50m 등록부를 조회
        long started = System.nanoTime();
        SwimRecordService.Register register = staffRecords.findRegister(oldestDate, FREESTYLE, 50);
        reportDuration("findRegister", started, register.students().size());

        // then: 연간 이력을 전부 로딩하지 않고 이름순 70행에 해당 날짜 기록과 학생별 PB를 정확하게 표시
        assertThat(register.measuredOn()).isEqualTo(oldestDate);
        assertThat(register.students()).hasSize(STUDENT_COUNT);
        for (int student = 0; student < STUDENT_COUNT; student++) {
            SwimRecordService.StudentRow row = register.students().get(student);
            assertThat(row.childId()).isEqualTo(childIds.get(student));
            assertThat(row.childName()).isEqualTo(studentName(student));
            assertThat(row.recordId()).isNotNull();
            assertThat(row.elapsedMs()).isEqualTo(elapsedMs(student, FREESTYLE, DAYS - 1));
            assertThat(row.personalBestMs()).isEqualTo(row.elapsedMs());
        }
        assertThat(statistics.getPrepareStatementCount()).isPositive().isLessThanOrEqualTo(10);
        assertThat(statistics.getEntityStatistics(SwimRecord.class.getName()).getLoadCount())
                .isEqualTo(STUDENT_COUNT);
    }

    @Test
    @DisplayName("연간 전체 이력의 첫·마지막 페이지와 날짜·학생명·종목 검색은 25행 제한과 정확한 결과를 유지한다")
    void staffCanPageThroughAndFindHistoricalRecordsAmongOneHundredThousandRows() {
        // given: 학생 70명의 102,200건과 가장 오래된 날짜의 특정 학생·종목 검색 조건
        LocalDate oldestDate = TODAY.minusDays(DAYS - 1);
        int lastPage = (TOTAL_RECORDS - 1) / PAGE_SIZE;
        Statistics statistics = statistics();
        statistics.clear();

        // when: 전체 이력의 첫 페이지와 4,088번째 페이지를 열고 날짜·학생명·거리·영법으로 과거 기록을 검색
        long started = System.nanoTime();
        Page<SwimRecordService.RecordDetail> first = staffRecords.findHistory(0);
        reportDuration("findHistory.first", started, first.getNumberOfElements());
        started = System.nanoTime();
        Page<SwimRecordService.RecordDetail> last = staffRecords.findHistory(lastPage);
        reportDuration("findHistory.last", started, last.getNumberOfElements());
        started = System.nanoTime();
        Page<SwimRecordService.RecordDetail> filtered = staffRecords.findHistory(
                0, oldestDate, studentName(SELECTED_STUDENT), 50, BREASTSTROKE);
        reportDuration("findHistory.filtered", started, filtered.getNumberOfElements());

        // then: 첫·마지막 페이지는 25행씩 최신순이고 검색은 다른 학생·날짜·종목 없이 정확히 한 건을 반환
        assertThat(first.getTotalElements()).isEqualTo(TOTAL_RECORDS);
        assertThat(first.getContent()).hasSize(PAGE_SIZE)
                .allSatisfy(row -> assertThat(row.measuredOn()).isEqualTo(TODAY));
        assertThat(last.getTotalElements()).isEqualTo(TOTAL_RECORDS);
        assertThat(last.getContent()).hasSize(PAGE_SIZE)
                .allSatisfy(row -> assertThat(row.measuredOn()).isEqualTo(oldestDate));
        assertThat(last.isLast()).isTrue();
        assertThat(first.getContent()).extracting(SwimRecordService.RecordDetail::id)
                .isSortedAccordingTo(java.util.Comparator.reverseOrder());
        assertThat(last.getContent()).extracting(SwimRecordService.RecordDetail::id)
                .isSortedAccordingTo(java.util.Comparator.reverseOrder());
        assertThat(filtered.getTotalElements()).isEqualTo(1);
        assertThat(filtered.getContent()).singleElement().satisfies(row -> {
            assertThat(row.childId()).isEqualTo(childIds.get(SELECTED_STUDENT));
            assertThat(row.measuredOn()).isEqualTo(oldestDate);
            assertThat(row.stroke()).isEqualTo(BREASTSTROKE);
            assertThat(row.distanceM()).isEqualTo(50);
            assertThat(row.elapsedMs()).isEqualTo(elapsedMs(SELECTED_STUDENT, BREASTSTROKE, DAYS - 1));
        });
        assertThat(statistics.getPrepareStatementCount()).isPositive().isLessThanOrEqualTo(9);
        assertThat(statistics.getEntityStatistics(SwimRecord.class.getName()).getLoadCount())
                .isEqualTo(2L * PAGE_SIZE + 1);
    }

    @Test
    @DisplayName("학부모는 전체 102,200건 중 자기 자녀의 3개월 그래프·연간 PB·365일 이력을 제한된 양으로 조회한다")
    void parentSeesBoundedGraphAndCompleteYearOfOwnChildHistory() {
        // given: 학부모마다 한 명의 자녀가 있고 선택 자녀의 PB는 3개월 그래프 바깥의 가장 오래된 날에 있음
        long childId = childIds.get(SELECTED_STUDENT);
        int lastPage = (DAYS - 1) / PAGE_SIZE;
        int graphDays = Math.toIntExact(ChronoUnit.DAYS.between(TODAY.minusMonths(3), TODAY) + 1);
        Statistics statistics = statistics();
        statistics.clear();

        // when: 학부모가 자유형 50m 기록의 첫 페이지와 1년 전 기록이 있는 마지막 페이지를 조회
        long started = System.nanoTime();
        ParentRecordService.MainRecords first = parentRecords.findMain(
                selectedParentId, childId, FREESTYLE, 50, 0);
        reportDuration("findMain.first", started, first.graph().size() + first.history().getNumberOfElements());
        started = System.nanoTime();
        ParentRecordService.MainRecords last = parentRecords.findMain(
                selectedParentId, childId, FREESTYLE, 50, lastPage);
        reportDuration("findMain.last", started, last.graph().size() + last.history().getNumberOfElements());

        // then: 그래프와 이력은 선택 종목만 담고, 최근 등록은 페이지마다 한 번 조회해 최대 두 건을 표시
        assertThat(first.dashboard().selectableChildren()).singleElement()
                .satisfies(child -> assertThat(child.childId()).isEqualTo(childId));
        assertThat(first.graph()).hasSize(graphDays).hasSizeLessThanOrEqualTo(94)
                .allSatisfy(entry -> assertThat(entry.elapsedMs()).isEqualTo(elapsedMs(
                        SELECTED_STUDENT, FREESTYLE, Math.toIntExact(ChronoUnit.DAYS.between(entry.measuredOn(), TODAY)))));
        assertThat(first.graph()).extracting(SwimRecordGraphService.MainEntry::measuredOn)
                .doesNotHaveDuplicates().isSorted().startsWith(TODAY.minusMonths(3)).endsWith(TODAY);
        assertThat(first.personalBestMs()).isEqualTo(elapsedMs(SELECTED_STUDENT, FREESTYLE, DAYS - 1));
        assertThat(first.history().getTotalElements()).isEqualTo(DAYS);
        assertThat(first.history().getContent()).hasSize(PAGE_SIZE);
        assertThat(first.history().getContent()).extracting(SwimRecordGraphService.MainEntry::measuredOn)
                .isSortedAccordingTo(java.util.Comparator.reverseOrder())
                .startsWith(TODAY).endsWith(TODAY.minusDays(PAGE_SIZE - 1));
        assertThat(last.graph()).isEqualTo(first.graph());
        assertThat(last.personalBestMs()).isEqualTo(first.personalBestMs());
        assertThat(last.history().getTotalElements()).isEqualTo(DAYS);
        assertThat(last.history().getContent()).hasSize(DAYS % PAGE_SIZE);
        assertThat(last.history().isLast()).isTrue();
        assertThat(last.history().getContent()).extracting(SwimRecordGraphService.MainEntry::measuredOn)
                .isSortedAccordingTo(java.util.Comparator.reverseOrder())
                .startsWith(TODAY.minusDays((long) lastPage * PAGE_SIZE)).endsWith(TODAY.minusDays(DAYS - 1));
        assertThat(first.registrations()).hasSizeLessThanOrEqualTo(2);
        assertThat(last.registrations()).hasSizeLessThanOrEqualTo(2);
        assertThat(statistics.getPrepareStatementCount()).isPositive().isLessThanOrEqualTo(16);
        assertThat(statistics.getEntityStatistics(SwimRecord.class.getName()).getLoadCount())
                .isLessThanOrEqualTo(2L * graphDays + 2L * PAGE_SIZE);
    }

    private static String studentName(int student) {
        return String.format(Locale.ROOT, "규모 검증 학생 %02d", student);
    }

    private static int elapsedMs(int student, SwimStroke stroke, int dayOffset) {
        return 60_000 + student * 100 + stroke.ordinal() * 1_000 + (DAYS - 1 - dayOffset) * 10;
    }

    private Statistics statistics() {
        return entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    }

    private static void reportDuration(String method, long started, int rows) {
        System.out.printf(Locale.ROOT, "SWIM_VOLUME method=%s rows=%d ms=%.3f%n",
                method, rows, (System.nanoTime() - started) / 1_000_000.0);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean
        @Primary
        Clock swimRecordVolumeClock() {
            return Clock.fixed(Instant.parse("2026-09-13T01:00:00Z"), ZoneOffset.UTC);
        }
    }
}
