package com.ssams.child.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AccountInvitation;
import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.application.ChildManagementService.ChildProfile;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.child.repository.ChildRepository;
import com.ssams.schedule.domain.RecurringLesson;
import com.ssams.schedule.domain.RecurringLessonParticipation;
import com.ssams.schedule.repository.RecurringLessonParticipationRepository;
import com.ssams.schedule.repository.RecurringLessonRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "ssams.schedule.official-holiday.service-key="
})
class ChildManagementServiceIntegrationTest {

    @Autowired
    ChildManagementService childManagementService;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AccountInvitationRepository invitationRepository;

    @Autowired
    RecurringLessonRepository lessonRepository;

    @Autowired
    RecurringLessonParticipationRepository participationRepository;

    @Autowired
    EntityManagerFactory entityManagerFactory;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @AfterEach
    void cleanDatabase() {
        participationRepository.deleteAllInBatch();
        jdbcTemplate.update("DELETE FROM recurring_lesson_weekday");
        lessonRepository.deleteAllInBatch();
        invitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @Test
    void findAllReturnsEveryChildOrderedWithRepresentativeParentAccountInformation() {
        // given: ACTIVE·INACTIVE 학생과 초대 대기·정지 상태의 각 대표 학부모
        AppUser invitedParent = saveInvitedParent(
                "초대 학부모",
                "010-1111-2222",
                "invited@example.com"
        );
        Child beta = childRepository.saveAndFlush(
                Child.create(invitedParent, "Beta", ChildStatus.ACTIVE, SwimLevel.BLUE)
        );
        Child gamma = childRepository.saveAndFlush(
                Child.create(invitedParent, "Gamma", ChildStatus.ACTIVE, SwimLevel.YELLOW)
        );
        AppUser suspendedParent = saveActiveParent(
                "suspended.parent",
                "정지 학부모",
                "010-3333-4444",
                "suspended@example.com"
        );
        Child alpha = childRepository.saveAndFlush(
                Child.create(suspendedParent, "Alpha", ChildStatus.INACTIVE, SwimLevel.RED)
        );
        Child delta = childRepository.saveAndFlush(
                Child.create(suspendedParent, "Delta", ChildStatus.INACTIVE, SwimLevel.BLACK)
        );
        suspendedParent.suspend();
        appUserRepository.saveAndFlush(suspendedParent);

        // when: 관리자 학생 관리용 전체 프로필을 조회
        List<ChildProfile> profiles = childManagementService.findAll();

        // then: ACTIVE를 먼저 두고 이름·ID 순으로 정렬하며 대표 학부모의 최신 계정 정보도 반환
        assertThat(profiles).extracting(ChildProfile::id)
                .containsExactly(beta.getId(), gamma.getId(), alpha.getId(), delta.getId());
        assertThat(profiles.get(2)).satisfies(profile -> {
            assertThat(profile.name()).isEqualTo("Alpha");
            assertThat(profile.status()).isEqualTo(ChildStatus.INACTIVE);
            assertThat(profile.swimLevel()).isEqualTo(SwimLevel.RED);
            assertThat(profile.representativeParentId()).isEqualTo(suspendedParent.getId());
            assertThat(profile.representativeParentName()).isEqualTo("정지 학부모");
            assertThat(profile.representativeParentStatus()).isEqualTo(UserStatus.SUSPENDED);
            assertThat(profile.representativeParentPhone()).isEqualTo("010-3333-4444");
            assertThat(profile.representativeParentEmail())
                    .isEqualTo("suspended@example.com");
        });
        assertThat(profiles.getFirst().representativeParentStatus())
                .isEqualTo(UserStatus.INVITED);
        assertThat(profiles.get(2).toString())
                .doesNotContain(
                        alpha.getId().toString(),
                        "Alpha",
                        suspendedParent.getId().toString(),
                        "정지 학부모",
                        "010-3333-4444",
                        "suspended@example.com"
                );
    }

    @Test
    void findReturnsRequestedChildEvenWhenRepresentativeParentWasWithdrawn() {
        // given: 학생 등록 후 탈퇴 상태가 된 대표 학부모
        AppUser parent = saveActiveParent(
                "withdrawn.parent",
                "탈퇴 학부모",
                null,
                "withdrawn@example.com"
        );
        Child child = childRepository.saveAndFlush(
                Child.create(parent, "조회 학생", ChildStatus.ACTIVE, SwimLevel.YELLOW)
        );
        parent.withdraw();
        appUserRepository.saveAndFlush(parent);

        // when: 해당 학생의 관리 프로필을 단건 조회
        ChildProfile profile = childManagementService.find(child.getId());

        // then: 학생과 탈퇴한 대표 학부모 관계를 바꾸지 않고 읽기 전용 정보로 반환
        assertThat(profile.id()).isEqualTo(child.getId());
        assertThat(profile.name()).isEqualTo("조회 학생");
        assertThat(profile.status()).isEqualTo(ChildStatus.ACTIVE);
        assertThat(profile.swimLevel()).isEqualTo(SwimLevel.YELLOW);
        assertThat(profile.representativeParentId()).isEqualTo(parent.getId());
        assertThat(profile.representativeParentStatus()).isEqualTo(UserStatus.WITHDRAWN);
        assertThat(profile.representativeParentEmail()).isEqualTo("withdrawn@example.com");
    }

    @Test
    void childCountDoesNotIncreaseParentLoadingQueryCount() {
        // given: 서로 다른 대표 학부모를 둔 학생 열두 명
        IntStream.range(0, 12).forEach(index -> {
            AppUser parent = saveInvitedParent("쿼리 학부모 " + index, null, null);
            childRepository.saveAndFlush(Child.create(
                    parent,
                    "학생 " + String.format("%02d", index)
            ));
        });
        Statistics statistics = entityManagerFactory
                .unwrap(SessionFactory.class)
                .getStatistics();
        statistics.clear();

        // when: 학생과 대표 학부모 정보가 포함된 전체 프로필을 조회
        List<ChildProfile> profiles = childManagementService.findAll();
        long queryCount = statistics.getPrepareStatementCount();

        // then: 학생 수와 관계없이 join fetch 한 번으로 모든 대표 학부모를 함께 조회
        assertThat(profiles).hasSize(12);
        assertThat(queryCount).isEqualTo(1L);
    }

    @Test
    void findAllFiltersByNormalizedNameAndStatusWithOneParentFetchQuery() {
        // given: 이름 일부가 같지만 상태와 대표 학부모가 서로 다른 세 학생
        AppUser activeParent = saveInvitedParent("ACTIVE 검색 학부모", null, null);
        Child activeMatch = childRepository.saveAndFlush(Child.create(
                activeParent,
                "가람 수영",
                ChildStatus.ACTIVE,
                SwimLevel.BLUE
        ));
        AppUser inactiveParent = saveInvitedParent("INACTIVE 검색 학부모", null, null);
        childRepository.saveAndFlush(Child.create(
                inactiveParent,
                "가람 선수",
                ChildStatus.INACTIVE,
                SwimLevel.RED
        ));
        AppUser otherParent = saveInvitedParent("다른 학부모", null, null);
        childRepository.saveAndFlush(Child.create(
                otherParent,
                "나래 수영",
                ChildStatus.ACTIVE,
                SwimLevel.YELLOW
        ));
        Statistics statistics = entityManagerFactory
                .unwrap(SessionFactory.class)
                .getStatistics();
        statistics.clear();

        // when: 앞뒤 공백이 있는 이름 일부와 ACTIVE 상태를 함께 검색
        List<ChildProfile> profiles = childManagementService.findAll(
                "  가람  ",
                ChildStatus.ACTIVE
        );
        long queryCount = statistics.getPrepareStatementCount();

        // then: 두 조건을 모두 만족하는 학생과 학부모만 join fetch 한 쿼리로 반환
        assertThat(profiles)
                .singleElement()
                .satisfies(profile -> {
                    assertThat(profile.id()).isEqualTo(activeMatch.getId());
                    assertThat(profile.name()).isEqualTo("가람 수영");
                    assertThat(profile.status()).isEqualTo(ChildStatus.ACTIVE);
                    assertThat(profile.representativeParentName())
                            .isEqualTo("ACTIVE 검색 학부모");
                });
        assertThat(queryCount).isEqualTo(1L);
    }

    @Test
    void findAllTreatsBlankNameAsNoNameFilter() {
        // given: 같은 대표 학부모에게 등록된 ACTIVE·INACTIVE 학생
        AppUser parent = saveInvitedParent("상태 검색 학부모", null, null);
        childRepository.saveAndFlush(Child.create(
                parent,
                "활성 학생",
                ChildStatus.ACTIVE,
                SwimLevel.WHITE
        ));
        Child inactiveChild = childRepository.saveAndFlush(Child.create(
                parent,
                "비활성 학생",
                ChildStatus.INACTIVE,
                SwimLevel.WHITE
        ));

        // when: 공백 이름과 INACTIVE 상태만으로 학생을 검색
        List<ChildProfile> profiles = childManagementService.findAll(
                " \t ",
                ChildStatus.INACTIVE
        );

        // then: 이름 조건은 적용하지 않고 요청한 상태의 학생만 반환
        assertThat(profiles)
                .singleElement()
                .satisfies(profile -> {
                    assertThat(profile.id()).isEqualTo(inactiveChild.getId());
                    assertThat(profile.status()).isEqualTo(ChildStatus.INACTIVE);
                });
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("literalNameQueries")
    void findAllTreatsLikeMetacharactersAsLiteralText(
            String scenario,
            String query,
            String expectedName
    ) {
        // given: LIKE 와일드카드와 escape 문자를 이름에 포함하거나 포함하지 않은 학생들
        AppUser parent = saveInvitedParent("리터럴 검색 학부모", null, null);
        childRepository.saveAllAndFlush(List.of(
                Child.create(parent, "100% 수영"),
                Child.create(parent, "100점 수영"),
                Child.create(parent, "A_B"),
                Child.create(parent, "ACB"),
                Child.create(parent, "느낌!표"),
                Child.create(parent, "느낌표")
        ));

        // when: 특수문자 하나를 이름 부분검색어로 전달
        List<ChildProfile> profiles = childManagementService.findAll(query, null);

        // then: 특수문자를 패턴 문법이 아닌 실제 문자로 포함한 학생만 반환
        assertThat(profiles)
                .extracting(ChildProfile::name)
                .containsExactly(expectedName);
    }

    @Test
    void findAllReturnsNoMatchesWithoutQueryForOverlongName() {
        // given: 저장 가능한 학생 이름 최대 길이보다 긴 검색어와 기존 학생
        AppUser parent = saveInvitedParent("긴 검색 학부모", null, null);
        childRepository.saveAndFlush(Child.create(parent, "가나다 학생"));
        Statistics statistics = entityManagerFactory
                .unwrap(SessionFactory.class)
                .getStatistics();
        statistics.clear();

        // when: 앞뒤 공백을 제거해도 101자인 이름 검색을 요청
        List<ChildProfile> profiles = childManagementService.findAll(
                "  " + "가".repeat(101) + "  ",
                null
        );
        long queryCount = statistics.getPrepareStatementCount();

        // then: DB에 과도한 패턴을 보내지 않고 안전하게 빈 결과를 반환
        assertThat(profiles).isEmpty();
        assertThat(queryCount).isZero();
    }

    @Test
    void updateChangesOnlyNormalizedChildBasicInformation() {
        // given: 초대·반복수업 참여가 연결된 ACTIVE·미정 단계의 학생
        AppUser parent = saveInvitedParent(
                "유지 학부모",
                "010-5555-6666",
                "unchanged@example.com"
        );
        LocalDateTime issuedAt = LocalDateTime.of(2026, 9, 1, 0, 0);
        AccountInvitation invitation = invitationRepository.saveAndFlush(
                AccountInvitation.issue(
                        parent,
                        "a".repeat(64),
                        issuedAt.plusDays(3),
                        issuedAt
                )
        );
        Child child = childRepository.saveAndFlush(
                Child.create(parent, "변경 전 학생", ChildStatus.ACTIVE, SwimLevel.UNASSESSED)
        );
        RecurringLesson lesson = lessonRepository.saveAndFlush(RecurringLesson.create(
                LocalDate.of(2026, 9, 1),
                LocalTime.of(17, 0),
                Set.of(DayOfWeek.MONDAY)
        ));
        RecurringLessonParticipation participation = participationRepository.saveAndFlush(
                RecurringLessonParticipation.create(
                        lesson,
                        child.getId(),
                        LocalDate.of(2026, 9, 1),
                        null
                )
        );
        ChildUpdateCommand command = new ChildUpdateCommand(
                "  변경 후 학생  ",
                ChildStatus.INACTIVE,
                SwimLevel.BLACK, "메".repeat(1000)
        );

        // when: 이름·학생 상태·수영 단계 수정 유스케이스를 실행
        childManagementService.update(child.getId(), command);

        // then: 이름은 정규화되고 대표 학부모·초대·수업 참여 관계는 그대로 유지
        ChildProfile updated = childManagementService.find(child.getId());
        assertThat(updated.name()).isEqualTo("변경 후 학생");
        assertThat(updated.status()).isEqualTo(ChildStatus.INACTIVE);
        assertThat(updated.swimLevel()).isEqualTo(SwimLevel.BLACK);
        assertThat(updated.healthNote()).isEqualTo("메".repeat(1000));
        assertThat(updated.toString()).doesNotContain("메".repeat(1000));
        assertThat(updated.representativeParentId()).isEqualTo(parent.getId());
        assertThat(updated.representativeParentName()).isEqualTo("유지 학부모");
        assertThat(updated.representativeParentStatus()).isEqualTo(UserStatus.INVITED);
        assertThat(updated.representativeParentPhone()).isEqualTo("010-5555-6666");
        assertThat(updated.representativeParentEmail()).isEqualTo("unchanged@example.com");
        assertThat(invitationRepository.findAll())
                .singleElement()
                .satisfies(storedInvitation -> {
                    assertThat(storedInvitation.getId()).isEqualTo(invitation.getId());
                    assertThat(storedInvitation.getUserId()).isEqualTo(parent.getId());
                    assertThat(storedInvitation.getTokenHash()).isEqualTo("a".repeat(64));
                    assertThat(storedInvitation.getExpiresAt()).isEqualTo(issuedAt.plusDays(3));
                    assertThat(storedInvitation.getAcceptedAt()).isNull();
                    assertThat(storedInvitation.getRevokedAt()).isNull();
                });
        assertThat(participationRepository.findAll())
                .singleElement()
                .satisfies(storedParticipation -> {
                    assertThat(storedParticipation.getId()).isEqualTo(participation.getId());
                    assertThat(storedParticipation.getRecurringLesson().getId())
                            .isEqualTo(lesson.getId());
                    assertThat(storedParticipation.getChildId()).isEqualTo(child.getId());
                    assertThat(storedParticipation.getStartDate())
                            .isEqualTo(LocalDate.of(2026, 9, 1));
                    assertThat(storedParticipation.getEndDate()).isNull();
                });
        assertThat(command.toString())
                .contains("name=[REDACTED]")
                .doesNotContain("변경 후 학생", "메".repeat(1000));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidUpdateCommands")
    void updateRejectsInvalidFields(
            String scenario,
            ChildUpdateCommand command
    ) {
        // given: 수정 전 값이 저장된 학생과 유효하지 않은 기본정보 수정 명령
        AppUser parent = saveInvitedParent("검증 학부모", null, null);
        Child child = childRepository.saveAndFlush(
                Child.create(parent, "원래 학생", ChildStatus.ACTIVE, SwimLevel.WHITE)
        );

        // when: 서버 유스케이스에 잘못된 이름·메모 또는 누락된 Enum을 직접 전달
        // then: 수정 요청을 거부하고 기존 학생 기본정보를 모두 보존
        assertThatThrownBy(() -> childManagementService.update(child.getId(), command))
                .isInstanceOf(InvalidChildUpdateException.class)
                .hasMessage("학생 수정 정보를 확인해 주세요.");
        Child unchanged = childRepository.findById(child.getId()).orElseThrow();
        assertThat(unchanged.getName()).isEqualTo("원래 학생");
        assertThat(unchanged.getStatus()).isEqualTo(ChildStatus.ACTIVE);
        assertThat(unchanged.getSwimLevel()).isEqualTo(SwimLevel.WHITE);
    }

    @Test
    void findRejectsUnknownChildId() {
        // given: 요청한 ID에 해당하는 학생이 없는 상태

        // when: 존재하지 않는 학생 관리 프로필을 조회
        // then: 상세 존재 여부를 드러내지 않는 학생 관리 전용 예외를 반환
        assertThatThrownBy(() -> childManagementService.find(Long.MAX_VALUE))
                .isInstanceOf(ChildManagementNotFoundException.class)
                .hasMessage("요청한 학생을 찾을 수 없습니다.");
    }

    @Test
    void updateRejectsUnknownChildIdBeforeApplyingCommand() {
        // given: 유효한 수정 명령이 있지만 대상 학생은 없는 상태
        ChildUpdateCommand command = new ChildUpdateCommand(
                "없는 학생",
                ChildStatus.ACTIVE,
                SwimLevel.BLUE, null
        );

        // when: 존재하지 않는 학생 행을 잠가 수정하려고 시도
        // then: 새 학생을 만들지 않고 학생 관리 전용 찾을 수 없음 예외를 반환
        assertThatThrownBy(() -> childManagementService.update(Long.MAX_VALUE, command))
                .isInstanceOf(ChildManagementNotFoundException.class)
                .hasMessage("요청한 학생을 찾을 수 없습니다.");
        assertThat(childRepository.count()).isZero();
    }

    private static Stream<Arguments> invalidUpdateCommands() {
        return Stream.of(
                Arguments.of("명령 누락", null),
                Arguments.of("메모 1,000자 초과",
                        new ChildUpdateCommand("학생", ChildStatus.ACTIVE, SwimLevel.WHITE, "메".repeat(1001))),
                Arguments.of(
                        "이름 누락",
                        new ChildUpdateCommand(null, ChildStatus.ACTIVE, SwimLevel.WHITE, null)
                ),
                Arguments.of(
                        "공백 이름",
                        new ChildUpdateCommand(" \t ", ChildStatus.ACTIVE, SwimLevel.WHITE, null)
                ),
                Arguments.of(
                        "이름 100자 초과",
                        new ChildUpdateCommand(
                                "가".repeat(101),
                                ChildStatus.ACTIVE,
                                SwimLevel.WHITE, null
                        )
                ),
                Arguments.of(
                        "학생 상태 누락",
                        new ChildUpdateCommand("학생", null, SwimLevel.WHITE, null)
                ),
                Arguments.of(
                        "수영 단계 누락",
                        new ChildUpdateCommand("학생", ChildStatus.ACTIVE, null, null)
                )
        );
    }

    private static Stream<Arguments> literalNameQueries() {
        return Stream.of(
                Arguments.of("퍼센트 리터럴", "%", "100% 수영"),
                Arguments.of("밑줄 리터럴", "_", "A_B"),
                Arguments.of("escape 문자 리터럴", "!", "느낌!표")
        );
    }

    private AppUser saveInvitedParent(String name, String phone, String email) {
        return appUserRepository.saveAndFlush(AppUser.createInvitedParent(name, phone, email));
    }

    private AppUser saveActiveParent(
            String loginId,
            String name,
            String phone,
            String email
    ) {
        AppUser parent = AppUser.createInvitedParent(name, phone, email);
        parent.completeInvitation(loginId, "{noop}safe-password");
        return appUserRepository.saveAndFlush(parent);
    }
}
