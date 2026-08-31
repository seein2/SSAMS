package com.ssams.schedule.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.application.ChildLessonQueryService.ChildLessonOverview;
import com.ssams.schedule.application.ChildLessonQueryService.LessonParticipation;
import com.ssams.schedule.application.ChildLessonQueryService.ParticipationState;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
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
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@Import({
        TestcontainersConfiguration.class,
        ChildLessonQueryServiceIntegrationTest.FixedClockConfiguration.class
})
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "ssams.schedule.official-holiday.service-key="
})
@DisplayName("학생 중심 반복수업 공개 조회 통합 테스트")
class ChildLessonQueryServiceIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 10);

    @Autowired
    ChildLessonQueryService childLessonQueryService;

    @Autowired
    RecurringLessonService recurringLessonService;

    @Autowired
    RecurringLessonRepository lessonRepository;

    @Autowired
    RecurringLessonParticipationRepository participationRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    EntityManagerFactory entityManagerFactory;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @AfterEach
    void cleanDatabase() {
        participationRepository.deleteAllInBatch();
        jdbcTemplate.update("DELETE FROM recurring_lesson_weekday");
        lessonRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @Test
    @DisplayName("UTC 전날이어도 KST 오늘의 유효 종료일 포함 경계로 상태를 분류한다")
    void findAllClassifiesByInclusiveEffectiveEndDate() {
        // given: KST 9월 10일 00시 30분에 오늘 종료·어제 종료·내일 시작하는 참여
        Child child = saveChild("상태 경계 학생");
        RecurringLesson activeLesson = saveLesson(
                Set.of(DayOfWeek.FRIDAY, DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                TODAY.minusMonths(1),
                TODAY.plusMonths(1)
        );
        RecurringLesson endedLesson = saveLesson(
                Set.of(DayOfWeek.TUESDAY),
                LocalTime.of(18, 0),
                TODAY.minusMonths(1),
                TODAY.minusDays(1)
        );
        RecurringLesson plannedLesson = saveLesson(
                Set.of(DayOfWeek.WEDNESDAY),
                LocalTime.of(19, 0),
                TODAY.plusDays(1),
                null
        );
        RecurringLessonParticipation active = saveParticipation(
                activeLesson,
                child,
                TODAY.minusDays(10),
                TODAY
        );
        RecurringLessonParticipation ended = saveParticipation(
                endedLesson,
                child,
                TODAY.minusDays(10),
                null
        );
        RecurringLessonParticipation planned = saveParticipation(
                plannedLesson,
                child,
                TODAY.plusDays(1),
                null
        );

        // when: 학생의 전체 참여와 목록용 현재·예정 참여를 조회
        ChildLessonOverview overview = childLessonQueryService.findAll(child.getId());
        ChildLessonOverview listOverview = childLessonQueryService
                .findCurrentAndPlanned(List.of(child.getId()))
                .get(child.getId());

        // then: 포함 경계로 상태를 나누고 목록 조회에서는 종료 이력을 제외
        assertThat(overview.active())
                .singleElement()
                .satisfies(result -> {
                    assertThat(result.participationId()).isEqualTo(active.getId());
                    assertThat(result.effectiveEndDate()).isEqualTo(TODAY);
                    assertThat(result.state()).isEqualTo(ParticipationState.ACTIVE);
                    assertThat(result.weekdays())
                            .containsExactly(DayOfWeek.MONDAY, DayOfWeek.FRIDAY);
                });
        assertThat(overview.ended())
                .singleElement()
                .satisfies(result -> {
                    assertThat(result.participationId()).isEqualTo(ended.getId());
                    assertThat(result.effectiveEndDate()).isEqualTo(TODAY.minusDays(1));
                    assertThat(result.state()).isEqualTo(ParticipationState.ENDED);
                });
        assertThat(overview.planned())
                .singleElement()
                .satisfies(result -> {
                    assertThat(result.participationId()).isEqualTo(planned.getId());
                    assertThat(result.state()).isEqualTo(ParticipationState.PLANNED);
                });
        assertThat(listOverview.active())
                .extracting(LessonParticipation::participationId)
                .containsExactly(active.getId());
        assertThat(listOverview.planned())
                .extracting(LessonParticipation::participationId)
                .containsExactly(planned.getId());
        assertThat(listOverview.ended()).isEmpty();
    }

    @Test
    @DisplayName("목록은 계보마다 가장 가까운 미래 참여만 표시한다")
    void currentAndPlannedKeepsActiveAndNearestFutureRuleInSameLineage() {
        // given: 두 번 이어진 규칙 계보와 별개 수업에 참여 예정인 학생
        Child child = saveChild("미래 분할 학생");
        long originalLessonId = recurringLessonService.create(new RecurringLessonCommand(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                TODAY.minusMonths(1),
                null
        ));
        recurringLessonService.enroll(
                originalLessonId,
                child.getId(),
                TODAY.minusMonths(1)
        );
        LocalDate firstEffectiveDate = LocalDate.of(2026, 9, 20);
        long firstSuccessorId = recurringLessonService.changeRule(
                originalLessonId,
                new RecurringLessonChangeCommand(
                        Set.of(DayOfWeek.TUESDAY),
                        LocalTime.of(18, 0),
                        null,
                        firstEffectiveDate
                )
        );
        LocalDate secondEffectiveDate = LocalDate.of(2026, 10, 1);
        long secondSuccessorId = recurringLessonService.changeRule(
                firstSuccessorId,
                new RecurringLessonChangeCommand(
                        Set.of(DayOfWeek.WEDNESDAY),
                        LocalTime.of(19, 0),
                        null,
                        secondEffectiveDate
                )
        );
        LocalDate independentStartDate = LocalDate.of(2026, 9, 25);
        RecurringLesson independentLesson = saveLesson(
                Set.of(DayOfWeek.THURSDAY),
                LocalTime.of(15, 0),
                independentStartDate,
                null
        );
        saveParticipation(
                independentLesson,
                child,
                independentStartDate,
                null
        );

        // when: 목록용 현재·예정 참여와 상세용 전체 참여를 각각 조회
        ChildLessonOverview listOverview = childLessonQueryService
                .findCurrentAndPlanned(List.of(child.getId()))
                .get(child.getId());
        ChildLessonOverview detailOverview = childLessonQueryService.findAll(child.getId());

        // then: 목록은 각 계보의 가까운 예정만, 상세는 모든 후속 규칙을 보존
        assertThat(listOverview.active())
                .singleElement()
                .extracting(LessonParticipation::lessonId)
                .isEqualTo(originalLessonId);
        assertThat(listOverview.planned())
                .extracting(LessonParticipation::lessonId)
                .containsExactly(firstSuccessorId, independentLesson.getId());
        assertThat(listOverview.planned().getFirst().startDate())
                .isEqualTo(firstEffectiveDate);
        assertThat(listOverview.ended()).isEmpty();
        assertThat(detailOverview.planned())
                .extracting(LessonParticipation::lessonId)
                .containsExactly(
                        firstSuccessorId,
                        independentLesson.getId(),
                        secondSuccessorId
                );
    }

    @Test
    @DisplayName("적용일이 되면 이전 규칙 참여는 종료되고 후속 참여는 수강 중이 된다")
    void findAllMovesPredecessorToHistoryOnSuccessorStartDate() {
        // given: 오늘부터 후속 규칙이 적용되고 이전 참여가 어제 종료된 규칙 계보
        Child child = saveChild("적용일 학생");
        RecurringLesson predecessor = saveLesson(
                Set.of(DayOfWeek.MONDAY),
                LocalTime.of(17, 0),
                TODAY.minusMonths(1),
                TODAY.minusDays(1)
        );
        RecurringLesson successor = saveLesson(
                Set.of(DayOfWeek.TUESDAY),
                LocalTime.of(18, 0),
                TODAY,
                null
        );
        predecessor.markSucceededBy(successor.getId());
        lessonRepository.saveAndFlush(predecessor);
        RecurringLessonParticipation oldParticipation = saveParticipation(
                predecessor,
                child,
                TODAY.minusMonths(1),
                TODAY.minusDays(1)
        );
        RecurringLessonParticipation currentParticipation = saveParticipation(
                successor,
                child,
                TODAY,
                null
        );

        // when: 후속 규칙 적용일에 학생의 전체 수강 상태를 조회
        ChildLessonOverview overview = childLessonQueryService.findAll(child.getId());

        // then: 이전 참여는 종료 이력, 오늘 시작한 후속 참여는 수강 중으로 구분
        assertThat(overview.ended())
                .singleElement()
                .extracting(LessonParticipation::participationId)
                .isEqualTo(oldParticipation.getId());
        assertThat(overview.active())
                .singleElement()
                .extracting(LessonParticipation::participationId)
                .isEqualTo(currentParticipation.getId());
        assertThat(overview.planned()).isEmpty();
    }

    @Test
    @DisplayName("학생 수가 늘어도 목록용 일정 조회는 한 번이고 참여 없는 학생도 포함한다")
    void currentAndPlannedUsesOneQueryForAllChildren() {
        // given: 같은 수업에 참여 중인 학생 15명과 참여가 없는 학생 1명
        AppUser parent = appUserRepository.saveAndFlush(
                AppUser.createInvitedParent("쿼리 학부모", null, null)
        );
        List<Child> participatingChildren = childRepository.saveAllAndFlush(
                IntStream.range(0, 15)
                        .mapToObj(index -> Child.create(parent, "쿼리 학생 " + index))
                        .toList()
        );
        Child childWithoutLesson = childRepository.saveAndFlush(
                Child.create(parent, "참여 없는 학생")
        );
        RecurringLesson lesson = saveLesson(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                LocalTime.of(17, 0),
                TODAY.minusDays(1),
                null
        );
        participationRepository.saveAllAndFlush(participatingChildren.stream()
                .map(child -> RecurringLessonParticipation.create(
                        lesson,
                        child.getId(),
                        TODAY.minusDays(1),
                        null
                ))
                .toList());
        List<Long> allChildIds = new ArrayList<>(participatingChildren.stream()
                .map(Child::getId)
                .toList());
        allChildIds.add(childWithoutLesson.getId());
        Statistics statistics = statistics();
        statistics.clear();

        // when: 학생 한 명과 전체 학생의 목록용 일정을 각각 일괄 조회
        childLessonQueryService.findCurrentAndPlanned(List.of(
                participatingChildren.getFirst().getId()
        ));
        long singleChildQueryCount = statistics.getPrepareStatementCount();
        statistics.clear();
        Map<Long, ChildLessonOverview> allOverviews = childLessonQueryService
                .findCurrentAndPlanned(allChildIds);
        long allChildrenQueryCount = statistics.getPrepareStatementCount();

        // then: 학생 수와 무관하게 한 쿼리만 실행하고 참여가 없는 학생도 빈 결과로 반환
        assertThat(singleChildQueryCount).isEqualTo(1);
        assertThat(allChildrenQueryCount).isEqualTo(singleChildQueryCount);
        assertThat(allOverviews).hasSize(16);
        assertThat(allOverviews.get(childWithoutLesson.getId()))
                .isEqualTo(new ChildLessonOverview(List.of(), List.of(), List.of()));
        assertThat(allOverviews.get(participatingChildren.getLast().getId()).active())
                .singleElement()
                .satisfies(result -> assertThat(result.weekdays())
                        .containsExactly(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY));
    }

    @Test
    @DisplayName("상세용 전체 이력은 수업과 요일을 한 쿼리로 조회한다")
    void findAllUsesOneQueryForEveryParticipation() {
        // given: 서로 다른 12개 반복수업에 현재·과거 참여 이력이 있는 한 학생
        Child child = saveChild("상세 쿼리 학생");
        List<RecurringLessonParticipation> participations = IntStream.range(0, 12)
                .mapToObj(index -> {
                    LocalDate endDate = index % 2 == 0 ? TODAY.minusDays(1) : null;
                    RecurringLesson lesson = saveLesson(
                            Set.of(DayOfWeek.MONDAY, DayOfWeek.THURSDAY),
                            LocalTime.of(8 + index, 0),
                            TODAY.minusMonths(1),
                            endDate
                    );
                    return RecurringLessonParticipation.create(
                            lesson,
                            child.getId(),
                            TODAY.minusMonths(1),
                            null
                    );
                })
                .toList();
        participationRepository.saveAllAndFlush(participations);
        Statistics statistics = statistics();
        statistics.clear();

        // when: 학생 상세용 전체 참여 이력을 조회
        ChildLessonOverview overview = childLessonQueryService.findAll(child.getId());
        long queryCount = statistics.getPrepareStatementCount();

        // then: 참여 수와 요일 수에 관계없이 한 쿼리로 모든 현재·종료 이력을 반환
        assertThat(queryCount).isEqualTo(1);
        assertThat(overview.active()).hasSize(6);
        assertThat(overview.ended()).hasSize(6);
        assertThat(overview.planned()).isEmpty();
        assertThat(overview.active())
                .allSatisfy(result -> assertThat(result.weekdays())
                        .containsExactly(DayOfWeek.MONDAY, DayOfWeek.THURSDAY));
    }

    private Statistics statistics() {
        return entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    }

    private Child saveChild(String name) {
        AppUser parent = appUserRepository.saveAndFlush(
                AppUser.createInvitedParent(name + " 학부모", null, null)
        );
        return childRepository.saveAndFlush(Child.create(parent, name));
    }

    private RecurringLesson saveLesson(
            Set<DayOfWeek> weekdays,
            LocalTime startTime,
            LocalDate startDate,
            LocalDate endDate
    ) {
        return lessonRepository.saveAndFlush(RecurringLesson.create(
                startDate,
                endDate,
                startTime,
                weekdays
        ));
    }

    private RecurringLessonParticipation saveParticipation(
            RecurringLesson lesson,
            Child child,
            LocalDate startDate,
            LocalDate endDate
    ) {
        return participationRepository.saveAndFlush(RecurringLessonParticipation.create(
                lesson,
                child.getId(),
                startDate,
                endDate
        ));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedChildLessonQueryClock() {
            return Clock.fixed(
                    Instant.parse("2026-09-09T15:30:00Z"),
                    ZoneOffset.UTC
            );
        }
    }
}
