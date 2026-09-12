package com.ssams.schedule.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.domain.Child;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.application.ChildLessonQueryService.LessonParticipation;
import com.ssams.schedule.application.ChildLessonQueryService.LessonManagement;
import com.ssams.schedule.domain.FacilityClosure;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonOccurrence;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.FacilityClosureRepository;
import com.ssams.schedule.repository.RecurringLessonOccurrenceRepository;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
    RecurringLessonOccurrenceRepository occurrenceRepository;

    @Autowired
    FacilityClosureRepository closureRepository;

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
        occurrenceRepository.deleteAllInBatch();
        participationRepository.deleteAllInBatch();
        jdbcTemplate.update("DELETE FROM recurring_lesson_weekday");
        lessonRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
        closureRepository.deleteAllInBatch();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(nullValues = "-", value = {
            "운영 시작일은 포함, 0, -, 0, -, THURSDAY, true",
            "운영 종료일은 포함, -14, 0, -14, -, THURSDAY, true",
            "참여 시작일은 포함, -14, -, 0, -, THURSDAY, true",
            "참여 종료일은 포함, -14, -, -14, 0, THURSDAY, true",
            "운영 시작 전은 제외, 1, -, 1, -, THURSDAY, false",
            "운영 종료 후는 제외, -14, -1, -14, -, THURSDAY, false",
            "참여 시작 전은 제외, -14, -, 1, -, THURSDAY, false",
            "참여 종료 후는 제외, -14, -, -14, -1, THURSDAY, false",
            "요일이 다르면 제외, -14, -, -14, -, FRIDAY, false"
    })
    @DisplayName("선택 날짜의 운영·참여 기간과 요일에 유효한 학생만 조회한다")
    void findEffectiveLessonChildrenUsesSelectedDateAndInclusivePeriods(
            String scenario,
            int lessonStartOffset,
            Integer lessonEndOffset,
            int participationStartOffset,
            Integer participationEndOffset,
            DayOfWeek weekday,
            boolean expected
    ) {
        // given: 오늘과 다른 선택 날짜를 기준으로 운영·참여 경계와 요일이 정해진 수업
        LocalDate selectedDate = TODAY.minusWeeks(1);
        Child child = saveChild("기간 경계 학생");
        RecurringLesson lesson = saveLesson(
                Set.of(weekday), LocalTime.of(17, 0),
                selectedDate.plusDays(lessonStartOffset),
                lessonEndOffset == null ? null : selectedDate.plusDays(lessonEndOffset)
        );
        saveParticipation(
                lesson, child, selectedDate.plusDays(participationStartOffset),
                participationEndOffset == null ? null : selectedDate.plusDays(participationEndOffset)
        );

        // when: 선택 날짜에 유효한 수업이 있는 학생 ID를 조회
        Set<Long> result = childLessonQueryService.findChildIdsWithEffectiveLessonOn(selectedDate);

        // then: 시작·종료일을 포함한 두 기간과 요일이 모두 맞을 때만 학생이 포함됨
        assertThat(result).isEqualTo(expected ? Set.of(child.getId()) : Set.of());
    }

    @ParameterizedTest(name = "{0} 회차의 학생 포함 여부는 {1}")
    @CsvSource({"NORMAL, true", "TIME_CHANGED, true", "CANCELLED, false"})
    @DisplayName("회차 시간 변경은 수업을 유지하고 휴강은 학생을 제외한다")
    void findEffectiveLessonChildrenAppliesOccurrenceExceptions(
            RecurringLessonOccurrence.Status status,
            boolean expected
    ) {
        // given: 오늘 참여 중인 학생과 정상·시간변경·휴강 중 하나인 수업 회차
        Child child = saveChild("회차 예외 학생");
        RecurringLesson lesson = saveLesson(
                Set.of(TODAY.getDayOfWeek()), LocalTime.of(17, 0), TODAY, null
        );
        saveParticipation(lesson, child, TODAY, null);
        RecurringLessonOccurrence occurrence = RecurringLessonOccurrence.create(lesson, TODAY);
        if (status == RecurringLessonOccurrence.Status.CANCELLED) {
            occurrence.cancel();
        } else if (status == RecurringLessonOccurrence.Status.TIME_CHANGED) {
            occurrence.changeStartTime(LocalTime.of(18, 30));
        }
        occurrenceRepository.saveAndFlush(occurrence);

        // when: 선택 날짜에 유효한 수업이 있는 학생 ID를 조회
        Set<Long> result = childLessonQueryService.findChildIdsWithEffectiveLessonOn(TODAY);

        // then: 휴강만 제외하고 정상 또는 시간이 변경된 수업의 학생은 포함함
        assertThat(result).isEqualTo(expected ? Set.of(child.getId()) : Set.of());
    }

    @ParameterizedTest(name = "{0} 휴관 활성 상태가 {1}이면 학생 포함 여부는 {2}")
    @CsvSource({
            "CUSTOM, true, false", "OFFICIAL, true, false",
            "CUSTOM, false, true", "OFFICIAL, false, true"
    })
    @DisplayName("공식·자체 휴관이 활성 상태인 날짜만 수업 학생을 제외한다")
    void findEffectiveLessonChildrenAppliesActiveClosures(
            FacilityClosure.Source source,
            boolean active,
            boolean expected
    ) {
        // given: 정상 수업 참여 학생과 활성 또는 해제된 공식·자체 휴관
        Child child = saveChild("휴관 학생");
        RecurringLesson lesson = saveLesson(
                Set.of(TODAY.getDayOfWeek()), LocalTime.of(17, 0), TODAY, null
        );
        saveParticipation(lesson, child, TODAY, null);
        FacilityClosure closure = source == FacilityClosure.Source.CUSTOM
                ? FacilityClosure.createCustom(TODAY, "시설 점검")
                : FacilityClosure.createOfficial(TODAY, "공식 휴관", Instant.EPOCH);
        if (!active) {
            if (source == FacilityClosure.Source.CUSTOM) {
                closure.deactivateCustom();
            } else {
                closure.markOfficialMissing(Instant.EPOCH.plusSeconds(1));
            }
        }
        closureRepository.saveAndFlush(closure);

        // when: 선택 날짜에 유효한 수업이 있는 학생 ID를 조회
        Set<Long> result = childLessonQueryService.findChildIdsWithEffectiveLessonOn(TODAY);

        // then: 휴관 출처와 관계없이 활성 휴관만 학생을 제외함
        assertThat(result).isEqualTo(expected ? Set.of(child.getId()) : Set.of());
    }

    @Test
    @DisplayName("재참여 이력과 여러 수업이 있는 학생은 유효 수업이 있으면 한 번만 반환한다")
    void findEffectiveLessonChildrenDeduplicatesMultipleLessonsAndHistory() {
        // given: 종료 후 재참여한 수업과 다른 정상 수업 및 휴강 수업에 참여 중인 같은 학생
        Child child = saveChild("여러 수업 학생");
        RecurringLesson first = saveLesson(
                Set.of(TODAY.getDayOfWeek()), LocalTime.of(17, 0), TODAY.minusMonths(1), null
        );
        RecurringLesson second = saveLesson(
                Set.of(TODAY.getDayOfWeek()), LocalTime.of(18, 0), TODAY, null
        );
        RecurringLesson cancelled = saveLesson(
                Set.of(TODAY.getDayOfWeek()), LocalTime.of(19, 0), TODAY, null
        );
        saveParticipation(first, child, TODAY.minusMonths(1), TODAY.minusWeeks(1));
        saveParticipation(first, child, TODAY, null);
        saveParticipation(second, child, TODAY, null);
        saveParticipation(cancelled, child, TODAY, null);
        RecurringLessonOccurrence occurrence = RecurringLessonOccurrence.create(cancelled, TODAY);
        occurrence.cancel();
        occurrenceRepository.saveAndFlush(occurrence);

        // when: 선택 날짜에 유효한 수업이 있는 학생 ID를 조회
        Set<Long> result = childLessonQueryService.findChildIdsWithEffectiveLessonOn(TODAY);

        // then: 일부 수업이 휴강이어도 다른 유효 수업이 있는 학생은 중복 없이 포함함
        assertThat(result).containsExactly(child.getId());
    }

    @Test
    @DisplayName("등록된 수업이 없으면 우선 표시할 학생도 없다")
    void findEffectiveLessonChildrenReturnsEmptyWithoutLessons() {
        // given: 별도 사전 조건 없음 — 등록된 수업과 참여가 없음

        // when: 선택 날짜에 유효한 수업이 있는 학생 ID를 조회
        Set<Long> result = childLessonQueryService.findChildIdsWithEffectiveLessonOn(TODAY);

        // then: 수업이 없는 날짜에는 빈 학생 집합을 반환함
        assertThat(result).isEmpty();
    }

    @Test
    @DisplayName("수업과 학생 수가 늘어도 날짜별 수업 학생 조회 쿼리 수는 일정하다")
    void findEffectiveLessonChildrenUsesBoundedQueriesAsStudentsAndLessonsGrow() {
        // given: 선택 날짜에 유효한 수업 하나와 참여 학생 한 명
        Child firstChild = saveChild("쿼리 학생 0");
        RecurringLesson firstLesson = saveLesson(
                Set.of(TODAY.getDayOfWeek()), LocalTime.of(8, 0), TODAY, null
        );
        saveParticipation(firstLesson, firstChild, TODAY, null);
        Statistics statistics = statistics();

        // when: 학생 한 명을 조회한 뒤 수업과 학생을 열 배로 늘려 각 조회의 SQL 수를 측정
        statistics.clear();
        Set<Long> single = childLessonQueryService.findChildIdsWithEffectiveLessonOn(TODAY);
        long singleQueryCount = statistics.getPrepareStatementCount();
        IntStream.range(1, 10).forEach(index -> {
            Child child = saveChild("쿼리 학생 " + index);
            RecurringLesson lesson = saveLesson(
                    Set.of(TODAY.getDayOfWeek()), LocalTime.of(8 + index, 0), TODAY, null
            );
            saveParticipation(lesson, child, TODAY, null);
        });
        statistics.clear();
        Set<Long> expanded = childLessonQueryService.findChildIdsWithEffectiveLessonOn(TODAY);
        long expandedQueryCount = statistics.getPrepareStatementCount();

        // then: 학생 수에 따른 추가 쿼리나 쓰기 없이 휴관·수업·회차·참여를 일괄 조회함
        assertThat(single).containsExactly(firstChild.getId());
        assertThat(expanded).hasSize(10).contains(firstChild.getId());
        assertThat(singleQueryCount).isBetween(1L, 4L);
        assertThat(expandedQueryCount).isEqualTo(singleQueryCount);
        assertThat(statistics.getEntityInsertCount()).isZero();
        assertThat(statistics.getEntityUpdateCount()).isZero();
        assertThat(statistics.getEntityDeleteCount()).isZero();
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
