package com.ssams.child.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.application.InvitationTokenService;
import com.ssams.account.application.IssuedInvitation;
import com.ssams.account.domain.AccountInvitation;
import com.ssams.account.domain.AppUser;
import com.ssams.child.domain.Child;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.repository.ChildRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class ChildRegistrationServiceIntegrationTest {

    private static final String CHILD_INSERT_FAILURE_CONSTRAINT =
            "child_registration_test_reject_insert";

    @Autowired
    ChildRegistrationService childRegistrationService;

    @Autowired
    InvitationTokenService invitationTokenService;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    AccountInvitationRepository invitationRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @AfterEach
    void cleanDatabase() {
        dropChildInsertFailureConstraint();
        invitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @Test
    void eligibleParentsIncludeOnlyInvitedAndActiveParentsOrderedByNameThenId() {
        // given: 역할과 상태, 연락처가 서로 다른 계정들
        AppUser firstBeta = saveInvitedParent("Beta", "010-1111-1111", null);
        AppUser alpha = saveActiveParent(
                "eligible-alpha",
                "Alpha",
                null,
                "alpha@example.com"
        );
        AppUser secondBeta = saveInvitedParent("Beta", null, "beta@example.com");

        saveSuspendedParent("excluded-suspended", "Aardvark");
        saveWithdrawnParent("excluded-withdrawn", "Aardvark");
        appUserRepository.saveAndFlush(
                AppUser.createAdmin("excluded-admin", "{noop}password", "Aardvark")
        );
        appUserRepository.saveAndFlush(
                AppUser.createCoach("excluded-coach", "{noop}password", "Aardvark")
        );

        // when: 학생 등록에 사용할 수 있는 학부모 선택지를 조회
        List<ParentSelectionOption> options = childRegistrationService.findEligibleParents();

        // then: 초대 대기·활성 학부모만 정렬되고 화면에 필요한 대표 연락처만 반환
        assertThat(options)
                .extracting(ParentSelectionOption::id)
                .containsExactly(alpha.getId(), firstBeta.getId(), secondBeta.getId());
        assertThat(options)
                .extracting(ParentSelectionOption::name)
                .containsExactly("Alpha", "Beta", "Beta");
        assertThat(options)
                .extracting(ParentSelectionOption::status)
                .containsExactly(UserStatus.ACTIVE, UserStatus.INVITED, UserStatus.INVITED);
        assertThat(options.getFirst().contact()).isEqualTo("alpha@example.com");
        assertThat(options.get(1).contact()).isEqualTo("010-1111-1111");
    }

    @Test
    void existingInvitedParentCanReceiveAdditionalChildrenWithoutNewInvitation() {
        ChildRegistrationResult firstRegistration = childRegistrationService.register(
                newParentCommand("첫째", "초대 학부모", "010-1234-5678", "invite@example.com")
        );
        AccountInvitation originalInvitation = invitationRepository.findAll().getFirst();

        ChildRegistrationResult secondRegistration = childRegistrationService.register(
                existingParentCommand("둘째", firstRegistration.getParentId(), null, null)
        );

        assertThat(firstRegistration.isInvitationIssued()).isTrue();
        assertThat(secondRegistration.isInvitationIssued()).isFalse();
        assertThat(secondRegistration.getIssuedInvitation()).isNull();
        assertThat(secondRegistration.getParentId()).isEqualTo(firstRegistration.getParentId());
        assertThat(invitationRepository.findAll())
                .singleElement()
                .extracting(AccountInvitation::getTokenHash)
                .isEqualTo(originalInvitation.getTokenHash());
        assertThat(childRepository.findAllByParent_Id(firstRegistration.getParentId()))
                .extracting(Child::getName)
                .containsExactlyInAnyOrder("첫째", "둘째");
    }

    @Test
    void existingActiveParentCanReceiveMultipleChildrenWithoutInvitation() {
        AppUser parent = saveActiveParent(
                "active-parent",
                "활성 학부모",
                "010-2222-3333",
                "active@example.com"
        );

        ChildRegistrationResult first = childRegistrationService.register(
                existingParentCommand("기초반 학생", parent.getId(), null, null)
        );
        ChildRegistrationResult second = childRegistrationService.register(
                existingParentCommand(
                        "상급반 학생",
                        parent.getId(),
                        ChildStatus.INACTIVE,
                        SwimLevel.BLUE
                )
        );

        assertThat(first.isInvitationIssued()).isFalse();
        assertThat(second.isInvitationIssued()).isFalse();
        assertThat(invitationRepository.findAll()).isEmpty();
        assertThat(childRepository.findAllByParent_Id(parent.getId()))
                .hasSize(2)
                .extracting(Child::getName)
                .containsExactlyInAnyOrder("기초반 학생", "상급반 학생");

        Child customizedChild = childRepository.findById(second.getChildId()).orElseThrow();
        assertThat(customizedChild.getStatus()).isEqualTo(ChildStatus.INACTIVE);
        assertThat(customizedChild.getSwimLevel()).isEqualTo(SwimLevel.BLUE);
    }

    @Test
    void omittedChildStatusAndSwimLevelDefaultToActiveAndUnassessed() {
        AppUser parent = saveInvitedParent("기본값 학부모", null, null);

        ChildRegistrationResult result = childRegistrationService.register(
                existingParentCommand("  기본값 학생  ", parent.getId(), null, null)
        );

        Child child = childRepository.findById(result.getChildId()).orElseThrow();
        assertThat(child.getName()).isEqualTo("기본값 학생");
        assertThat(child.getStatus()).isEqualTo(ChildStatus.ACTIVE);
        assertThat(child.getSwimLevel()).isEqualTo(SwimLevel.UNASSESSED);
    }

    @Test
    void existingParentRegistrationRejectsMissingWrongRoleAndInactiveTargets() {
        AppUser admin = appUserRepository.saveAndFlush(
                AppUser.createAdmin("target-admin", "{noop}password", "관리자")
        );
        AppUser coach = appUserRepository.saveAndFlush(
                AppUser.createCoach("target-coach", "{noop}password", "강사")
        );
        AppUser suspended = saveSuspendedParent("target-suspended", "정지 학부모");
        AppUser withdrawn = saveWithdrawnParent("target-withdrawn", "탈퇴 학부모");

        assertInvalidRepresentativeParent(Long.MAX_VALUE);
        assertInvalidRepresentativeParent(admin.getId());
        assertInvalidRepresentativeParent(coach.getId());
        assertInvalidRepresentativeParent(suspended.getId());
        assertInvalidRepresentativeParent(withdrawn.getId());

        assertThat(childRepository.findAll()).isEmpty();
        assertThat(invitationRepository.findAll()).isEmpty();
    }

    @Test
    void representativeParentInputRequiresExactlyOneExistingOrNewParentSelection() {
        AppUser existingParent = saveInvitedParent("선택 학부모", null, null);

        assertInvalidRegistration(new ChildRegistrationCommand(
                "학생",
                null,
                null,
                ParentSelectionMode.EXISTING,
                existingParent.getId(),
                "새 학부모",
                null,
                null
        ));
        assertInvalidRegistration(new ChildRegistrationCommand(
                "학생",
                null,
                null,
                ParentSelectionMode.EXISTING,
                null,
                null,
                null,
                null
        ));
        assertInvalidRegistration(new ChildRegistrationCommand(
                "학생",
                null,
                null,
                ParentSelectionMode.NEW,
                existingParent.getId(),
                "새 학부모",
                null,
                null
        ));
        assertInvalidRegistration(new ChildRegistrationCommand(
                "학생",
                null,
                null,
                ParentSelectionMode.NEW,
                null,
                null,
                null,
                null
        ));
        assertInvalidRegistration(new ChildRegistrationCommand(
                "학생",
                null,
                null,
                null,
                null,
                null,
                null,
                null
        ));

        assertThat(childRepository.findAll()).isEmpty();
        assertThat(invitationRepository.findAll()).isEmpty();
        assertThat(appUserRepository.findAll())
                .extracting(AppUser::getId)
                .containsExactly(existingParent.getId());
    }

    @Test
    void newParentRegistrationPersistsChildCredentiallessParentAndOnlyTokenHash() {
        // given: 별도 사전 조건 없이 신규 학생과 학부모를 등록

        // when: 신규 학부모로 학생 등록
        ChildRegistrationResult result = childRegistrationService.register(
                newParentCommand(
                        "  신규 학생  ",
                        "  신규 학부모  ",
                        "  010-9999-8888  ",
                        "  new-parent@example.com  "
                )
        );

        // then: 학생과 초대 대기 학부모를 저장하고 6자리 초대의 해시만 보관
        AppUser parent = appUserRepository.findById(result.getParentId()).orElseThrow();
        Child child = childRepository.findById(result.getChildId()).orElseThrow();
        AccountInvitation invitation = invitationRepository.findAll().getFirst();
        IssuedInvitation issuedInvitation = result.getIssuedInvitation();

        assertThat(result.isInvitationIssued()).isTrue();
        assertThat(issuedInvitation).isNotNull();
        assertThat(result.getChildName()).isEqualTo("신규 학생");
        assertThat(result.getParentName()).isEqualTo("신규 학부모");

        assertThat(parent.getRole()).isEqualTo(UserRole.PARENT);
        assertThat(parent.getStatus()).isEqualTo(UserStatus.INVITED);
        assertThat(parent.getLoginId()).isNull();
        assertThat(parent.getPasswordHash()).isNull();
        assertThat(parent.getName()).isEqualTo("신규 학부모");
        assertThat(parent.getPhone()).isEqualTo("010-9999-8888");
        assertThat(parent.getEmail()).isEqualTo("new-parent@example.com");

        assertThat(child.getParent().getId()).isEqualTo(parent.getId());
        assertThat(child.getName()).isEqualTo("신규 학생");
        assertThat(child.getStatus()).isEqualTo(ChildStatus.ACTIVE);
        assertThat(child.getSwimLevel()).isEqualTo(SwimLevel.UNASSESSED);

        String rawCode = issuedInvitation.getInvitationCode();
        assertThat(rawCode).matches("[A-HJ-NP-Z2-9]{6}");
        assertThat(invitation.getUserId()).isEqualTo(parent.getId());
        assertThat(invitation.getTokenHash())
                .isEqualTo(invitationTokenService.hash(rawCode))
                .isNotEqualTo(rawCode);
        assertThat(invitation.getAcceptedAt()).isNull();
        assertThat(invitation.getRevokedAt()).isNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM account_invitation WHERE token_hash = ?",
                Integer.class,
                rawCode
        )).isZero();
        assertThat(result.toString()).doesNotContain(rawCode, parent.getName(), child.getName());
        assertThat(appUserRepository.count()).isEqualTo(1L);
        assertThat(childRepository.count()).isEqualTo(1L);
        assertThat(invitationRepository.count()).isEqualTo(1L);
    }

    @Test
    void childInsertFailureRollsBackNewParentInvitationAndChild() {
        createChildInsertFailureConstraint();

        try {
            assertThatThrownBy(() -> childRegistrationService.register(
                    newParentCommand(
                            "forced-child-insert-failure",
                            "롤백 학부모",
                            "010-0000-0000",
                            "rollback@example.com"
                    )
            )).isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining(CHILD_INSERT_FAILURE_CONSTRAINT);
        } finally {
            dropChildInsertFailureConstraint();
        }

        assertThat(childRepository.findAll()).isEmpty();
        assertThat(invitationRepository.findAll()).isEmpty();
        assertThat(appUserRepository.findAll()).isEmpty();
    }

    private void assertInvalidRepresentativeParent(Long parentId) {
        assertThatThrownBy(() -> childRegistrationService.register(
                existingParentCommand("등록 불가 학생", parentId, null, null)
        )).isInstanceOf(InvalidRepresentativeParentException.class)
                .hasMessage("선택한 대표 학부모를 사용할 수 없습니다.");
    }

    private void assertInvalidRegistration(ChildRegistrationCommand command) {
        assertThatThrownBy(() -> childRegistrationService.register(command))
                .isInstanceOf(InvalidChildRegistrationInputException.class)
                .hasMessage("학생 등록 정보를 확인해 주세요.");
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

    private AppUser saveSuspendedParent(String loginId, String name) {
        AppUser parent = saveActiveParent(loginId, name, null, null);
        parent.suspend();
        return appUserRepository.saveAndFlush(parent);
    }

    private AppUser saveWithdrawnParent(String loginId, String name) {
        AppUser parent = saveActiveParent(loginId, name, null, null);
        parent.withdraw();
        return appUserRepository.saveAndFlush(parent);
    }

    private static ChildRegistrationCommand existingParentCommand(
            String childName,
            Long parentId,
            ChildStatus childStatus,
            SwimLevel swimLevel
    ) {
        return new ChildRegistrationCommand(
                childName,
                childStatus,
                swimLevel,
                ParentSelectionMode.EXISTING,
                parentId,
                null,
                null,
                null
        );
    }

    private static ChildRegistrationCommand newParentCommand(
            String childName,
            String parentName,
            String parentPhone,
            String parentEmail
    ) {
        return new ChildRegistrationCommand(
                childName,
                null,
                null,
                ParentSelectionMode.NEW,
                null,
                parentName,
                parentPhone,
                parentEmail
        );
    }

    private void createChildInsertFailureConstraint() {
        dropChildInsertFailureConstraint();
        jdbcTemplate.execute("""
                ALTER TABLE child
                ADD CONSTRAINT child_registration_test_reject_insert
                CHECK (name <> 'forced-child-insert-failure')
                """);
    }

    private void dropChildInsertFailureConstraint() {
        Integer constraintCount = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM information_schema.table_constraints
                WHERE constraint_schema = DATABASE()
                  AND table_name = 'child'
                  AND constraint_name = ?
                """, Integer.class, CHILD_INSERT_FAILURE_CONSTRAINT);
        if (constraintCount != null && constraintCount > 0) {
            jdbcTemplate.execute(
                    "ALTER TABLE child DROP CHECK " + CHILD_INSERT_FAILURE_CONSTRAINT
            );
        }
    }
}
