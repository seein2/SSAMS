package com.ssams.schedule.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.application.ChildLessonQueryService.LessonParticipation;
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
    @DisplayName("KST 오늘을 포함해 실제 수강 중인 수업만 조회한다")
    void findActiveLessonsUsesInclusiveBoundariesAndExcludesOtherStates() {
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

        // when: 학생 상세에 표시할 현재 수강 수업을 조회
        List<LessonParticipation> result = childLessonQueryService.findActiveLessons(
                child.getId()
        );

        // then: 오늘 종료 경계는 포함하고 종료·예정·다른 학생 참여는 제외해 시작일 순으로 반환함
        assertThat(result)
                .extracting(LessonParticipation::lessonId)
                .containsExactly(lessonEndingToday.getId(), openLesson.getId());
        assertThat(result.getFirst())
                .satisfies(participation -> {
                    assertThat(participation.effectiveEndDate()).isEqualTo(TODAY);
                    assertThat(participation.weekdays())
                            .containsExactly(DayOfWeek.MONDAY, DayOfWeek.THURSDAY);
                    assertThat(participation.startTime()).isEqualTo(LocalTime.of(17, 0));
                    assertThat(participation.startDate()).isEqualTo(TODAY.minusDays(10));
                });
        assertThat(result.getLast().effectiveEndDate()).isEqualTo(TODAY);
    }

    @Test
    @DisplayName("수강 중인 수업이 없는 학생은 빈 목록을 반환한다")
    void findActiveLessonsReturnsEmptyListWithoutActiveParticipation() {
        // given: 수강 참여 이력이 없는 학생
        Child child = saveChild("수강 없음 학생");

        // when: 학생 상세에 표시할 현재 수강 수업을 조회
        List<LessonParticipation> result = childLessonQueryService.findActiveLessons(
                child.getId()
        );

        // then: 예정·이력용 자리 표시자 없이 빈 목록을 반환함
        assertThat(result).isEmpty();
    }

    @Test
    @DisplayName("현재 수업이 늘어도 수업과 요일을 한 쿼리로 조회한다")
    void findActiveLessonsUsesOneQueryForEveryActiveLesson() {
        // given: 서로 다른 12개 열린 반복수업을 현재 수강 중인 한 학생
        Child child = saveChild("현재 수업 쿼리 학생");
        List<RecurringLessonParticipation> participations = IntStream.range(0, 12)
                .mapToObj(index -> RecurringLessonParticipation.create(
                        saveLesson(
                                Set.of(DayOfWeek.MONDAY, DayOfWeek.THURSDAY),
                                LocalTime.of(8 + index, 0),
                                TODAY.minusMonths(1),
                                null
                        ),
                        child.getId(),
                        TODAY.minusMonths(1),
                        null
                ))
                .toList();
        participationRepository.saveAllAndFlush(participations);
        Statistics statistics = statistics();
        statistics.clear();

        // when: 학생 상세에 표시할 현재 수강 수업을 조회
        List<LessonParticipation> result = childLessonQueryService.findActiveLessons(
                child.getId()
        );
        long queryCount = statistics.getPrepareStatementCount();

        // then: 수업과 요일 수에 관계없이 한 쿼리로 정렬된 현재 수업만 반환함
        assertThat(queryCount).isEqualTo(1);
        assertThat(result).hasSize(12);
        assertThat(result)
                .allSatisfy(participation -> assertThat(participation.weekdays())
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
        RecurringLesson lesson = RecurringLesson.create(startDate, startTime, weekdays);
        if (endDate != null) {
            lesson.closeOn(endDate);
        }
        return lessonRepository.saveAndFlush(lesson);
    }

    private void saveParticipation(
            RecurringLesson lesson,
            Child child,
            LocalDate startDate,
            LocalDate endDate
    ) {
        participationRepository.saveAndFlush(RecurringLessonParticipation.create(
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
