package com.ssams.schedule.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.application.ChildLessonQueryService.LessonParticipation;
import com.ssams.schedule.application.ChildLessonQueryService.LessonManagement;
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
import java.util.List;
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
    @DisplayName("학생 수업 관리는 KST 오늘 종료 경계를 수강 중으로 분류한다")
    void findLessonManagementUsesInclusiveBoundariesForActiveLessons() {
        // given: 오늘이 종료 경계인 두 현재 참여와 어제 종료·내일 시작·다른 학생 참여
        Child child = saveChild("현재 수강 학생");
        Child otherChild = saveChild("다른 학생");
        RecurringLesson lessonEndingToday = saveLesson(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.THURSDAY),
                LocalTime.of(17, 0),
                TODAY.minusMonths(1),
                TODAY
        );
        RecurringLesson openLesson = saveLesson(
                Set.of(DayOfWeek.TUESDAY),
                LocalTime.of(18, 0),
                TODAY.minusMonths(1),
                null
        );
        RecurringLesson endedYesterdayLesson = saveLesson(
                Set.of(DayOfWeek.WEDNESDAY),
                LocalTime.of(19, 0),
                TODAY.minusMonths(1),
                TODAY.minusDays(1)
        );
        RecurringLesson plannedLesson = saveLesson(
                Set.of(DayOfWeek.FRIDAY),
                LocalTime.of(20, 0),
                TODAY.minusMonths(1),
                null
        );
        saveParticipation(
                lessonEndingToday,
                child,
                TODAY.minusDays(10),
                null
        );
        saveParticipation(
                openLesson,
                child,
                TODAY.minusDays(9),
                TODAY
        );
        saveParticipation(
                endedYesterdayLesson,
                child,
                TODAY.minusDays(8),
                null
        );
        saveParticipation(plannedLesson, child, TODAY.plusDays(1), null);
        saveParticipation(openLesson, otherChild, TODAY.minusDays(7), null);

        // when: 학생 상세에 표시할 전체 수업 관리 정보를 조회
        LessonManagement management = childLessonQueryService.findLessonManagement(
                child.getId()
        );
        List<LessonParticipation> result = management.activeLessons();

        // then: 오늘 종료 경계는 포함하고 종료·예정·다른 학생 참여는 제외해 최신 시작일 순으로 반환함
        assertThat(result)
                .extracting(LessonParticipation::lessonId)
                .containsExactly(openLesson.getId(), lessonEndingToday.getId());
        assertThat(result.getFirst())
                .satisfies(participation -> {
                    assertThat(participation.effectiveEndDate()).isEqualTo(TODAY);
                    assertThat(participation.weekdays()).containsExactly(DayOfWeek.TUESDAY);
                    assertThat(participation.startTime()).isEqualTo(LocalTime.of(18, 0));
                    assertThat(participation.startDate()).isEqualTo(TODAY.minusDays(9));
                });
        assertThat(result.getLast()).satisfies(participation -> {
            assertThat(participation.effectiveEndDate()).isEqualTo(TODAY);
            assertThat(participation.weekdays())
                    .containsExactly(DayOfWeek.MONDAY, DayOfWeek.THURSDAY);
        });
    }

    @Test
    @DisplayName("참여 이력과 열린 수업이 없는 학생은 빈 수업 관리 결과를 반환한다")
    void findLessonManagementReturnsEmptyResultWithoutHistoryOrLessons() {
        // given: 수강 참여 이력이 없는 학생
        Child child = saveChild("수강 없음 학생");

        // when: 학생 상세에 표시할 전체 수업 관리 정보를 조회
        LessonManagement result = childLessonQueryService.findLessonManagement(
                child.getId()
        );

        // then: 세 참여 상태와 배정 후보 모두 빈 불변 목록으로 반환함
        assertThat(result.activeLessons()).isEmpty();
        assertThat(result.plannedLessons()).isEmpty();
        assertThat(result.endedLessons()).isEmpty();
        assertThat(result.candidates()).isEmpty();
    }

    @Test
    @DisplayName("학생 수업 관리는 참여 상태를 분리하고 배정 가능한 열린 수업만 표시한다")
    void findLessonManagementSeparatesLifecyclesAndBuildsCandidates() {
        // given: 현재·예정·종료 참여와 무이력·재참여 후보 및 다른 학생의 열린 참여
        Child child = saveChild("전체 수업 학생");
        Child otherChild = saveChild("후보 수업 다른 학생");
        RecurringLesson activeLesson = saveLesson(
                Set.of(DayOfWeek.MONDAY, DayOfWeek.THURSDAY),
                LocalTime.of(8, 0),
                TODAY.minusMonths(1),
                null
        );
        RecurringLesson plannedLesson = saveLesson(
                Set.of(DayOfWeek.TUESDAY),
                LocalTime.of(9, 0),
                TODAY.minusMonths(1),
                null
        );
        RecurringLesson rejoiningLesson = saveLesson(
                Set.of(DayOfWeek.WEDNESDAY),
                LocalTime.of(10, 0),
                TODAY.minusMonths(1),
                null
        );
        RecurringLesson endedLesson = saveLesson(
                Set.of(DayOfWeek.FRIDAY),
                LocalTime.of(11, 0),
                TODAY.minusMonths(2),
                TODAY.minusDays(1)
        );
        RecurringLesson freshCandidate = saveLesson(
                Set.of(DayOfWeek.SATURDAY),
                LocalTime.of(12, 0),
                TODAY.minusMonths(1),
                null
        );
        RecurringLessonParticipation activeParticipation = saveParticipation(
                activeLesson,
                child,
                TODAY.minusDays(5),
                null
        );
        RecurringLessonParticipation plannedParticipation = saveParticipation(
                plannedLesson,
                child,
                TODAY.plusDays(1),
                null
        );
        RecurringLessonParticipation endedParticipation = saveParticipation(
                rejoiningLesson,
                child,
                TODAY.minusDays(10),
                TODAY.minusDays(1)
        );
        RecurringLessonParticipation lessonEndedParticipation = saveParticipation(
                endedLesson,
                child,
                TODAY.minusDays(20),
                null
        );
        saveParticipation(
                freshCandidate,
                otherChild,
                TODAY.minusDays(3),
                null
        );

        // when: 학생 상세용 전체 수업 관리 정보를 조회
        LessonManagement result = childLessonQueryService.findLessonManagement(child.getId());

        // then: 상태별 목록과 열린 참여를 제외한 무이력·재참여 후보를 정확히 반환함
        assertThat(result.activeLessons())
                .singleElement()
                .satisfies(participation -> {
                    assertThat(participation.participationId())
                            .isEqualTo(activeParticipation.getId());
                    assertThat(participation.lessonId()).isEqualTo(activeLesson.getId());
                    assertThat(participation.weekdays())
                            .containsExactly(DayOfWeek.MONDAY, DayOfWeek.THURSDAY);
                    assertThat(participation.startTime()).isEqualTo(LocalTime.of(8, 0));
                    assertThat(participation.startDate()).isEqualTo(TODAY.minusDays(5));
                    assertThat(participation.endDate()).isNull();
                    assertThat(participation.effectiveEndDate()).isNull();
                    assertThat(participation.defaultEndDate()).isEqualTo(TODAY);
                    assertThat(participation.lifecycle())
                            .isEqualTo(ParticipationLifecycle.ACTIVE);
                    assertThat(participation.lessonActive()).isTrue();
                });
        assertThat(result.plannedLessons())
                .singleElement()
                .satisfies(participation -> {
                    assertThat(participation.participationId())
                            .isEqualTo(plannedParticipation.getId());
                    assertThat(participation.lifecycle())
                            .isEqualTo(ParticipationLifecycle.PLANNED);
                    assertThat(participation.defaultEndDate()).isEqualTo(TODAY.plusDays(1));
                    assertThat(participation.lessonActive()).isTrue();
                });
        assertThat(result.endedLessons())
                .extracting(LessonParticipation::participationId)
                .containsExactly(
                        endedParticipation.getId(),
                        lessonEndedParticipation.getId()
                );
        assertThat(result.endedLessons().getLast())
                .satisfies(participation -> {
                    assertThat(participation.endDate()).isNull();
                    assertThat(participation.effectiveEndDate())
                            .isEqualTo(TODAY.minusDays(1));
                    assertThat(participation.defaultEndDate())
                            .isEqualTo(TODAY.minusDays(1));
                    assertThat(participation.lessonActive()).isFalse();
                });
        assertThat(result.candidates())
                .extracting(ChildLessonQueryService.LessonCandidate::lessonId)
                .containsExactly(rejoiningLesson.getId(), freshCandidate.getId());
        assertThat(result.candidates().getFirst().rejoining()).isTrue();
        assertThat(result.candidates().getLast().rejoining()).isFalse();
    }

    @Test
    @DisplayName("참여와 후보 수업 수가 늘어도 학생 수업 관리는 두 쿼리로 조회한다")
    void findLessonManagementUsesTwoQueriesForEveryHistoryAndCandidate() {
        // given: 종료 참여 이력 6개와 참여 이력이 없는 열린 후보 수업 6개가 있는 학생
        Child child = saveChild("전체 수업 쿼리 학생");
        IntStream.range(0, 6).forEach(index -> {
            RecurringLesson historicalLesson = saveLesson(
                    Set.of(DayOfWeek.MONDAY, DayOfWeek.THURSDAY),
                    LocalTime.of(8 + index, 0),
                    TODAY.minusMonths(1),
                    null
            );
            saveParticipation(
                    historicalLesson,
                    child,
                    TODAY.minusMonths(1),
                    TODAY.minusDays(1)
            );
            saveLesson(
                    Set.of(DayOfWeek.TUESDAY, DayOfWeek.FRIDAY),
                    LocalTime.of(14 + index, 0),
                    TODAY.minusMonths(1),
                    null
            );
        });
        Statistics statistics = statistics();
        statistics.clear();

        // when: 모든 참여 이력과 배정 후보의 요일까지 조회
        LessonManagement result = childLessonQueryService.findLessonManagement(child.getId());
        result.endedLessons().forEach(lesson -> assertThat(lesson.weekdays()).hasSize(2));
        result.candidates().forEach(candidate -> assertThat(candidate.weekdays()).hasSize(2));
        long queryCount = statistics.getPrepareStatementCount();

        // then: 참여 행과 수업 수에 관계없이 이력 한 번과 후보 한 번의 고정 쿼리만 실행함
        assertThat(queryCount).isEqualTo(2);
        assertThat(result.endedLessons()).hasSize(6);
        assertThat(result.candidates()).hasSize(12);
    }

    @Test
    @DisplayName("배정 후보 문자열 표현은 수업 날짜를 노출하지 않는다")
    void lessonCandidateToStringRedactsLessonPeriod() {
        // given: 수업 시작일과 규칙이 담긴 학생 배정 후보
        ChildLessonQueryService.LessonCandidate candidate =
                new ChildLessonQueryService.LessonCandidate(
                        42L,
                        List.of(DayOfWeek.MONDAY),
                        LocalTime.of(17, 0),
                        LocalDate.of(2026, 9, 1),
                        true
                );

        // when: 진단용 문자열 표현을 생성
        String rendered = candidate.toString();

        // then: 수업 ID와 재참여 여부만 남기고 날짜·시간은 가림
        assertThat(rendered)
                .contains("lessonId=42", "period=[REDACTED]", "rejoining=true")
                .doesNotContain("2026-09-01", "17:00");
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
        RecurringLesson lesson = RecurringLesson.create(startDate, startTime, weekdays);
        if (endDate != null) {
            lesson.closeOn(endDate);
        }
        return lessonRepository.saveAndFlush(lesson);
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
