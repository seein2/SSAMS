package com.ssams.account.application;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AccountInvitation;
import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.repository.ChildRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import({
        TestcontainersConfiguration.class,
        ParentInvitationServiceIntegrationTest.PasswordEncoderTestConfiguration.class
})
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class ParentInvitationServiceIntegrationTest {

    private static final String VALID_PASSWORD = "safe-password-123";
    private static final String INVALID_INVITATION_MESSAGE = "초대 정보를 확인해 주세요.";

    @Autowired
    ParentInvitationService parentInvitationService;

    @MockitoSpyBean
    InvitationTokenService invitationTokenService;

    @Autowired
    AccountInvitationRepository invitationRepository;

    @Autowired
    AppUserRepository appUserRepository;

    @Autowired
    ChildRepository childRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Autowired
    TestPasswordEncoder passwordEncoder;

    @AfterEach
    void cleanDatabase() {
        passwordEncoder.reset();
        invitationRepository.deleteAllInBatch();
        childRepository.deleteAllInBatch();
        appUserRepository.deleteAllInBatch();
    }

    @Test
    void createsCredentiallessInvitedParentAndStoresOnlyTokenHash() {
        // given: 별도 사전 조건 없이 신규 학부모를 등록

        // when: 학부모와 초대를 함께 생성
        IssuedInvitation issued = issueParent(
                "  테스트 학부모  ",
                "  010-1234-5678  ",
                "  parent@example.com  "
        );

        // then: 6자리 초대의 해시만 저장하고 계정 설정용 토큰은 긴 길이를 유지
        AppUser parent = findParent(issued.getParentId());
        AccountInvitation invitation = findOnlyInvitation();

        assertThat(parent.getRole()).isEqualTo(UserRole.PARENT);
        assertThat(parent.getStatus()).isEqualTo(UserStatus.INVITED);
        assertThat(parent.getLoginId()).isNull();
        assertThat(parent.getPasswordHash()).isNull();
        assertThat(parent.getName()).isEqualTo("테스트 학부모");
        assertThat(parent.getPhone()).isEqualTo("010-1234-5678");
        assertThat(parent.getEmail()).isEqualTo("parent@example.com");
        assertThat(parent.getPreferredLang()).isEqualTo("ko");

        assertThat(issued.getInvitationCode()).matches("[A-HJ-NP-Z2-9]{6}");
        assertThat(issued.toString())
                .contains("invitationCode=[REDACTED]")
                .doesNotContain(issued.getInvitationCode());
        assertThat(invitation.getTokenHash())
                .isEqualTo(invitationTokenService.hash(issued.getInvitationCode()))
                .isNotEqualTo(issued.getInvitationCode());
        assertThat(invitation.getAcceptedAt()).isNull();
        assertThat(invitation.getRevokedAt()).isNull();
        assertThat(invitation.getExpiresAt()).isEqualTo(issued.getExpiresAt());

        Integer rawTokenRows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM account_invitation WHERE token_hash = ?",
                Integer.class,
                issued.getInvitationCode()
        );
        assertThat(rawTokenRows).isZero();

        InvitationCompletionGrant grant = parentInvitationService.verifyInvitation(
                issued.getInvitationCode()
        );
        assertThat(grant.getFlowId()).matches("[A-Za-z0-9_-]{43}");
        assertThat(grant.getValidUntil()).isBeforeOrEqualTo(invitation.getExpiresAt());
        assertThat(grant.toString())
                .contains("flowId=[REDACTED]")
                .doesNotContain(issued.getInvitationCode())
                .doesNotContain(invitation.getTokenHash())
                .doesNotContain(grant.getFlowId());
    }

    @Test
    void verificationAcceptsLowercaseCodeWithSurroundingWhitespace() {
        // given: 영문이 포함된 6자리 초대 코드
        doReturn("K7M4PX").when(invitationTokenService).generateInvitationCode();
        IssuedInvitation issued = issueParent();

        // when: 소문자와 앞뒤 공백으로 코드를 확인
        InvitationCompletionGrant grant = parentInvitationService.verifyInvitation("  k7m4px  ");

        // then: 해당 학부모의 계정 설정 권한을 발급
        assertThat(grant.parentId()).isEqualTo(issued.getParentId());
    }

    @Test
    void verificationRejectsLegacyLongCodeEvenWhenStored() {
        // given: 기존 형식의 긴 코드 해시가 저장된 초대
        IssuedInvitation issued = issueParent();
        String legacyCode = "A".repeat(43);
        jdbcTemplate.update("UPDATE account_invitation SET token_hash = ? WHERE user_id = ?",
                invitationTokenService.hash(legacyCode), issued.getParentId());

        // when: 기존 형식의 긴 코드로 확인 요청
        // then: 6자리 형식이 아니므로 거절
        assertInvalidInvitation(() -> parentInvitationService.verifyInvitation(legacyCode));
    }

    @Test
    void initialIssuanceRegeneratesCodeAlreadyStored() {
        // given: 이미 발급된 코드가 난수 생성 결과로 다시 나오는 상황
        doReturn("K7M4PX", "K7M4PX", "N8Q5RY")
                .when(invitationTokenService).generateInvitationCode();
        IssuedInvitation original = issueParent();

        // when: 다른 학부모의 초대를 발급
        IssuedInvitation replacement = issueParent();

        // then: 기존 초대를 유지하고 중복되지 않는 코드를 발급
        assertThat(replacement.getInvitationCode()).isEqualTo("N8Q5RY");
        assertThat(parentInvitationService.verifyInvitation(original.getInvitationCode()).parentId())
                .isEqualTo(original.getParentId());
        assertThat(parentInvitationService.verifyInvitation(replacement.getInvitationCode()).parentId())
                .isEqualTo(replacement.getParentId());
    }

    @Test
    void reissueRegeneratesCodeAlreadyStoredAndRevokesOriginal() {
        // given: 재발급 시 기존 코드가 다시 생성되는 상황
        doReturn("K7M4PX", "K7M4PX", "N8Q5RY")
                .when(invitationTokenService).generateInvitationCode();
        IssuedInvitation original = issueParent();

        // when: 같은 학부모의 초대를 재발급
        IssuedInvitation replacement = parentInvitationService.reissueInvitation(original.getParentId());

        // then: 새 코드만 사용할 수 있고 기존 코드는 폐기
        assertThat(replacement.getInvitationCode()).isEqualTo("N8Q5RY");
        assertInvalidInvitation(() -> parentInvitationService.verifyInvitation(original.getInvitationCode()));
        assertThat(parentInvitationService.verifyInvitation(replacement.getInvitationCode()).parentId())
                .isEqualTo(original.getParentId());
    }

    @Test
    void repeatedCollisionsFailWithoutCreatingAnotherParent() {
        // given: 항상 이미 저장된 코드만 생성되는 상황
        doReturn("K7M4PX").when(invitationTokenService).generateInvitationCode();
        IssuedInvitation original = issueParent();

        // when: 다른 학부모의 초대를 발급
        // then: 무한 반복 없이 실패하고 기존 학부모와 초대만 유지
        assertThatThrownBy(this::issueParent)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("사용 가능한 초대 코드를 생성하지 못했습니다.");
        assertThat(appUserRepository.count()).isEqualTo(1);
        assertThat(invitationRepository.count()).isEqualTo(1);
        assertThat(parentInvitationService.verifyInvitation(original.getInvitationCode()).parentId())
                .isEqualTo(original.getParentId());
    }

    @Test
    void initialIssuanceRequiresStudentRegistrationTransaction() {
        assertThatThrownBy(() -> parentInvitationService.createInvitedParentAndIssue(
                "트랜잭션 없는 학부모",
                null,
                null
        )).isInstanceOf(IllegalTransactionStateException.class);

        assertThat(appUserRepository.findAll()).isEmpty();
        assertThat(invitationRepository.findAll()).isEmpty();
    }

    @Test
    void initialIssuanceRollsBackWithCallerTransaction() {
        assertThatThrownBy(() ->
                transactionTemplate.executeWithoutResult(status -> {
                    parentInvitationService.createInvitedParentAndIssue(
                            "롤백 학부모",
                            null,
                            null
                    );

                    // 최초 발급은 실행됐지만 아직 호출자 트랜잭션이 커밋되지는 않았다.
                    assertThat(appUserRepository.count()).isEqualTo(1L);
                    assertThat(invitationRepository.count()).isEqualTo(1L);

                    // Issue #5의 학생 등록 후속 작업이 실패하는 상황을 재현한다.
                    throw new IllegalStateException("forced student registration failure");
                })
        )
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("forced student registration failure");

        assertThat(appUserRepository.findAll()).isEmpty();
        assertThat(invitationRepository.findAll()).isEmpty();
    }

    @Test
    void verificationRejectsExpiredInvitation() {
        IssuedInvitation issued = issueParent();
        jdbcTemplate.update("""
                UPDATE account_invitation
                SET expires_at = created_at + INTERVAL 1 MICROSECOND
                WHERE user_id = ?
                """, issued.getParentId());

        assertInvalidInvitation(() -> parentInvitationService.verifyInvitation(
                issued.getInvitationCode()
        ));
    }

    @Test
    void verificationRejectsRevokedInvitation() {
        IssuedInvitation issued = issueParent();
        parentInvitationService.revokeInvitations(issued.getParentId());

        assertInvalidInvitation(() -> parentInvitationService.verifyInvitation(
                issued.getInvitationCode()
        ));
    }

    @Test
    void verificationRejectsAcceptedInvitation() {
        IssuedInvitation issued = issueParent();
        complete(issued.getInvitationCode(), "accepted.parent");

        assertInvalidInvitation(() -> parentInvitationService.verifyInvitation(
                issued.getInvitationCode()
        ));
    }

    @Test
    void completesInvitationWithNormalizedLoginIdAndEncodedPassword() {
        IssuedInvitation issued = issueParent();
        InvitationCompletionGrant grant = parentInvitationService.verifyInvitation(
                "  " + issued.getInvitationCode() + "  "
        );

        parentInvitationService.completeInvitation(
                grant,
                grant.getFlowId(),
                "  Parent.Account  ",
                VALID_PASSWORD,
                VALID_PASSWORD
        );

        AppUser parent = findParent(issued.getParentId());
        AccountInvitation invitation = findOnlyInvitation();

        assertThat(parent.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(parent.getLoginId()).isEqualTo("parent.account");
        assertThat(parent.getPreferredLang()).isEqualTo("ko");
        assertThat(parent.getPasswordHash()).isNotEqualTo(VALID_PASSWORD);
        assertThat(passwordEncoder.matches(VALID_PASSWORD, parent.getPasswordHash())).isTrue();
        assertThat(invitation.getAcceptedAt()).isNotNull();
        assertThat(invitation.getRevokedAt()).isNull();
    }

    @Test
    void duplicateLoginIdLeavesParentAndInvitationUnchanged() {
        appUserRepository.saveAndFlush(AppUser.createAdmin(
                "already.used",
                passwordEncoder.encode(VALID_PASSWORD),
                "테스트 관리자"
        ));
        IssuedInvitation issued = issueParent();
        InvitationCompletionGrant grant = parentInvitationService.verifyInvitation(
                issued.getInvitationCode()
        );

        assertThatThrownBy(() -> parentInvitationService.completeInvitation(
                grant,
                grant.getFlowId(),
                "ALREADY.USED",
                VALID_PASSWORD,
                VALID_PASSWORD
        ))
                .isInstanceOf(LoginIdUnavailableException.class)
                .hasMessage("사용할 수 없는 로그인 ID입니다.");

        assertInvitationStillPending(issued.getParentId());
    }

    @Test
    void mismatchedCompletionFlowDoesNotActivateParent() {
        IssuedInvitation issued = issueParent();
        InvitationCompletionGrant grant = parentInvitationService.verifyInvitation(
                issued.getInvitationCode()
        );

        assertInvalidInvitation(() -> parentInvitationService.completeInvitation(
                grant,
                "different-completion-flow",
                "flow.mismatch",
                VALID_PASSWORD,
                VALID_PASSWORD
        ));

        assertInvitationStillPending(issued.getParentId());
    }

    @Test
    void expiredCompletionGrantDoesNotActivateParent() {
        IssuedInvitation issued = issueParent();
        InvitationCompletionGrant verified = parentInvitationService.verifyInvitation(
                issued.getInvitationCode()
        );
        InvitationCompletionGrant expired = new InvitationCompletionGrant(
                "expired-completion-flow",
                verified.invitationId(),
                verified.parentId(),
                LocalDateTime.now(ZoneOffset.UTC).minusSeconds(1)
        );

        assertInvalidInvitation(() -> complete(expired, "expired.grant"));

        assertInvitationStillPending(issued.getParentId());
    }

    @Test
    void expiredInvitationFailsWithGenericErrorAndDoesNotActivateParent() {
        IssuedInvitation issued = issueParent();
        InvitationCompletionGrant grant = parentInvitationService.verifyInvitation(
                issued.getInvitationCode()
        );
        jdbcTemplate.update("""
                UPDATE account_invitation
                SET expires_at = created_at + INTERVAL 1 MICROSECOND
                WHERE user_id = ?
                """, issued.getParentId());

        assertInvalidInvitation(() -> complete(grant, "expired.parent"));

        assertInvitationStillPending(issued.getParentId());
    }

    @Test
    void revokedInvitationFailsWithGenericError() {
        IssuedInvitation issued = issueParent();
        InvitationCompletionGrant grant = parentInvitationService.verifyInvitation(
                issued.getInvitationCode()
        );
        parentInvitationService.revokeInvitations(issued.getParentId());

        assertInvalidInvitation(() -> complete(grant, "revoked.parent"));

        AppUser parent = findParent(issued.getParentId());
        AccountInvitation invitation = findOnlyInvitation();
        assertThat(parent.getStatus()).isEqualTo(UserStatus.INVITED);
        assertThat(parent.getLoginId()).isNull();
        assertThat(parent.getPasswordHash()).isNull();
        assertThat(invitation.getAcceptedAt()).isNull();
        assertThat(invitation.getRevokedAt()).isNotNull();
    }

    @Test
    void reissueRevokesOldCodeAndOnlyReplacementCanBeCompleted() {
        IssuedInvitation original = issueParent();
        InvitationCompletionGrant originalGrant = parentInvitationService.verifyInvitation(
                original.getInvitationCode()
        );
        IssuedInvitation replacement = parentInvitationService.reissueInvitation(
                original.getParentId()
        );

        assertInvalidInvitation(() -> complete(originalGrant, "old.code.parent"));
        complete(replacement.getInvitationCode(), "replacement.parent");

        List<AccountInvitation> invitations = invitationRepository.findAll();
        AccountInvitation oldInvitation = findByRawCode(invitations, original.getInvitationCode());
        AccountInvitation newInvitation = findByRawCode(invitations, replacement.getInvitationCode());

        assertThat(invitations).hasSize(2);
        assertThat(oldInvitation.getRevokedAt()).isNotNull();
        assertThat(oldInvitation.getAcceptedAt()).isNull();
        assertThat(newInvitation.getRevokedAt()).isNull();
        assertThat(newInvitation.getAcceptedAt()).isNotNull();
        assertThat(findParent(original.getParentId()).getStatus()).isEqualTo(UserStatus.ACTIVE);
    }

    @Test
    void acceptedInvitationCannotBeReusedAndReturnsGenericError() {
        IssuedInvitation issued = issueParent();
        InvitationCompletionGrant firstGrant = parentInvitationService.verifyInvitation(
                issued.getInvitationCode()
        );
        InvitationCompletionGrant secondGrant = parentInvitationService.verifyInvitation(
                issued.getInvitationCode()
        );
        complete(firstGrant, "first.parent");

        assertInvalidInvitation(() -> complete(secondGrant, "second.parent"));

        AppUser parent = findParent(issued.getParentId());
        AccountInvitation invitation = findOnlyInvitation();
        assertThat(parent.getLoginId()).isEqualTo("first.parent");
        assertThat(parent.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(invitation.getAcceptedAt()).isNotNull();
        assertThat(invitation.getRevokedAt()).isNull();
    }

    @Test
    void passwordEncoderFailureRollsBackAccountAndInvitationChanges() {
        IssuedInvitation issued = issueParent();
        InvitationCompletionGrant grant = parentInvitationService.verifyInvitation(
                issued.getInvitationCode()
        );
        passwordEncoder.failNextEncoding();

        assertThatThrownBy(() -> complete(grant, "encoder.failure"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("forced password encoding failure");

        assertInvitationStillPending(issued.getParentId());
    }

    @Test
    void concurrentCompletionOfSameInvitationHasExactlyOneSuccess() throws Exception {
        IssuedInvitation issued = issueParent();

        // 두 요청 모두 초대가 사용되기 전에 1단계 검증을 통과시킨다.
        InvitationCompletionGrant firstGrant =
                parentInvitationService.verifyInvitation(issued.getInvitationCode());
        InvitationCompletionGrant secondGrant =
                parentInvitationService.verifyInvitation(issued.getInvitationCode());

        CountDownLatch encodingStarted = new CountDownLatch(1);
        CountDownLatch releaseEncoding = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);

        passwordEncoder.blockNextEncoding(encodingStarted, releaseEncoding);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            Future<Boolean> first = executor.submit(() ->
                    tryComplete(firstGrant, "race.parent.a")
            );

            // 첫 요청이 DB 행을 잠그고 인코딩 지점까지 도달할 때까지 기다린다.
            assertThat(encodingStarted.await(5, TimeUnit.SECONDS)).isTrue();

            Future<Boolean> second = executor.submit(() -> {
                secondStarted.countDown();
                return tryComplete(secondGrant, "race.parent.b");
            });

            assertThat(secondStarted.await(5, TimeUnit.SECONDS)).isTrue();

            // 첫 요청이 잠금을 보유하므로 두 번째 요청은 완료되지 못해야 한다.
            assertThatThrownBy(() -> second.get(300, TimeUnit.MILLISECONDS))
                    .isInstanceOf(TimeoutException.class);

            // 첫 요청을 진행시켜 커밋하고 잠금을 해제한다.
            releaseEncoding.countDown();

            assertThat(first.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(second.get(10, TimeUnit.SECONDS)).isFalse();
        } finally {
            releaseEncoding.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        AppUser parent = findParent(issued.getParentId());
        AccountInvitation invitation = findOnlyInvitation();

        assertThat(parent.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(parent.getLoginId()).isEqualTo("race.parent.a");
        assertThat(parent.getPasswordHash()).isNotNull();
        assertThat(invitation.getAcceptedAt()).isNotNull();
        assertThat(invitation.getRevokedAt()).isNull();
        assertThat(appUserRepository.existsByLoginId("race.parent.b")).isFalse();
    }

    @Test
    void concurrentDifferentInvitationsCannotClaimSameLoginId() throws Exception {
        IssuedInvitation firstInvitation = issueParent();
        IssuedInvitation secondInvitation = issueParent();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            Future<Boolean> first = executor.submit(() -> completeSameLoginConcurrently(
                    ready, start, firstInvitation.getInvitationCode()
            ));
            Future<Boolean> second = executor.submit(() -> completeSameLoginConcurrently(
                    ready, start, secondInvitation.getInvitationCode()
            ));

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            assertThat(List.of(
                    first.get(10, TimeUnit.SECONDS),
                    second.get(10, TimeUnit.SECONDS)
            )).containsExactlyInAnyOrder(true, false);
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        List<AppUser> parents = appUserRepository.findAll();
        assertThat(parents).filteredOn(parent -> parent.getStatus() == UserStatus.ACTIVE)
                .singleElement()
                .extracting(AppUser::getLoginId)
                .isEqualTo("shared.parent");
        assertThat(parents).filteredOn(parent -> parent.getStatus() == UserStatus.INVITED)
                .singleElement()
                .satisfies(parent -> {
                    assertThat(parent.getLoginId()).isNull();
                    assertThat(parent.getPasswordHash()).isNull();
                });
        assertThat(invitationRepository.findAll())
                .filteredOn(invitation -> invitation.getAcceptedAt() != null)
                .hasSize(1);
    }

    @Test
    void concurrentAcceptanceAndReissueLeaveOneConsistentOutcome() throws Exception {
        IssuedInvitation issued = issueParent();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            Future<Boolean> acceptance = executor.submit(() -> {
                awaitRaceStart(ready, start);
                try {
                    complete(issued.getInvitationCode(), "accept.reissue");
                    return true;
                } catch (InvalidInvitationException exception) {
                    return false;
                }
            });
            Future<Boolean> reissue = executor.submit(() -> {
                awaitRaceStart(ready, start);
                try {
                    parentInvitationService.reissueInvitation(issued.getParentId());
                    return true;
                } catch (InvalidInvitationTargetException exception) {
                    return false;
                }
            });

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(List.of(
                    acceptance.get(10, TimeUnit.SECONDS),
                    reissue.get(10, TimeUnit.SECONDS)
            )).containsExactlyInAnyOrder(true, false);
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        AppUser parent = findParent(issued.getParentId());
        List<AccountInvitation> invitations = invitationRepository.findAll();
        if (parent.getStatus() == UserStatus.ACTIVE) {
            assertThat(invitations).singleElement().satisfies(invitation -> {
                assertThat(invitation.getAcceptedAt()).isNotNull();
                assertThat(invitation.getRevokedAt()).isNull();
            });
        } else {
            assertThat(parent.getStatus()).isEqualTo(UserStatus.INVITED);
            assertThat(invitations).hasSize(2);
            assertThat(findByRawCode(invitations, issued.getInvitationCode()).getRevokedAt())
                    .isNotNull();
            assertThat(invitations)
                    .filteredOn(invitation -> invitation.getRevokedAt() == null)
                    .singleElement()
                    .satisfies(invitation -> assertThat(invitation.getAcceptedAt()).isNull());
        }
    }

    @Test
    void concurrentAcceptanceAndRevocationLeaveOneTerminalState() throws Exception {
        IssuedInvitation issued = issueParent();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            Future<Boolean> acceptance = executor.submit(() -> {
                awaitRaceStart(ready, start);
                try {
                    complete(issued.getInvitationCode(), "accept.revoke");
                    return true;
                } catch (InvalidInvitationException exception) {
                    return false;
                }
            });
            Future<Boolean> revocation = executor.submit(() -> {
                awaitRaceStart(ready, start);
                try {
                    parentInvitationService.revokeInvitations(issued.getParentId());
                    return true;
                } catch (InvalidInvitationTargetException exception) {
                    return false;
                }
            });

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(List.of(
                    acceptance.get(10, TimeUnit.SECONDS),
                    revocation.get(10, TimeUnit.SECONDS)
            )).containsExactlyInAnyOrder(true, false);
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }

        AppUser parent = findParent(issued.getParentId());
        AccountInvitation invitation = findOnlyInvitation();
        assertThat(invitation.getAcceptedAt() != null)
                .isNotEqualTo(invitation.getRevokedAt() != null);
        if (parent.getStatus() == UserStatus.ACTIVE) {
            assertThat(invitation.getAcceptedAt()).isNotNull();
        } else {
            assertThat(parent.getStatus()).isEqualTo(UserStatus.INVITED);
            assertThat(invitation.getRevokedAt()).isNotNull();
        }
    }

    private boolean completeConcurrently(
            CountDownLatch ready,
            CountDownLatch start,
            String invitationCode,
            String loginId
    ) throws InterruptedException {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("concurrent test did not start in time");
        }
        try {
            complete(invitationCode, loginId);
            return true;
        } catch (InvalidInvitationException exception) {
            assertThat(exception).hasMessage(INVALID_INVITATION_MESSAGE);
            return false;
        }
    }

    private boolean completeSameLoginConcurrently(
            CountDownLatch ready,
            CountDownLatch start,
            String invitationCode
    ) throws InterruptedException {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("concurrent test did not start in time");
        }
        try {
            complete(invitationCode, "shared.parent");
            return true;
        } catch (LoginIdUnavailableException exception) {
            return false;
        }
    }

    private void awaitRaceStart(CountDownLatch ready, CountDownLatch start)
            throws InterruptedException {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("concurrent test did not start in time");
        }
    }

    private IssuedInvitation issueParent() {
        return issueParent("테스트 학부모", null, null);
    }

    private IssuedInvitation issueParent(String name, String phone, String email) {
        return transactionTemplate.execute(status ->
                parentInvitationService.createInvitedParentAndIssue(name, phone, email)
        );
    }

    private void complete(String invitationCode, String loginId) {
        InvitationCompletionGrant grant = parentInvitationService.verifyInvitation(invitationCode);
        complete(grant, loginId);
    }

    private void complete(InvitationCompletionGrant grant, String loginId) {
        parentInvitationService.completeInvitation(
                grant,
                grant.getFlowId(),
                loginId,
                VALID_PASSWORD,
                VALID_PASSWORD
        );
    }

    private void assertInvitationStillPending(Long parentId) {
        AppUser parent = findParent(parentId);
        AccountInvitation invitation = findOnlyInvitation();
        assertThat(parent.getStatus()).isEqualTo(UserStatus.INVITED);
        assertThat(parent.getLoginId()).isNull();
        assertThat(parent.getPasswordHash()).isNull();
        assertThat(invitation.getAcceptedAt()).isNull();
    }

    private void assertInvalidInvitation(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(InvalidInvitationException.class)
                .hasMessage(INVALID_INVITATION_MESSAGE);
    }

    private AppUser findParent(Long parentId) {
        return appUserRepository.findById(parentId).orElseThrow();
    }

    private AccountInvitation findOnlyInvitation() {
        return invitationRepository.findAll().getFirst();
    }

    private AccountInvitation findByRawCode(
            List<AccountInvitation> invitations,
            String rawCode
    ) {
        String tokenHash = invitationTokenService.hash(rawCode);
        return invitations.stream()
                .filter(invitation -> invitation.getTokenHash().equals(tokenHash))
                .findFirst()
                .orElseThrow();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class PasswordEncoderTestConfiguration {

        @Bean
        @Primary
        TestPasswordEncoder testPasswordEncoder() {
            return new TestPasswordEncoder();
        }
    }

    static final class TestPasswordEncoder implements PasswordEncoder {

        private final PasswordEncoder delegate =
                PasswordEncoderFactories.createDelegatingPasswordEncoder();
        private final AtomicBoolean failNext = new AtomicBoolean();
        private final AtomicBoolean blockNext = new AtomicBoolean();
        private volatile CountDownLatch encodingStarted;
        private volatile CountDownLatch releaseEncoding;

        void failNextEncoding() {
            failNext.set(true);
        }

        void reset() {
            CountDownLatch release = releaseEncoding;
            if (release != null) {
                release.countDown();
            }
            failNext.set(false);
            blockNext.set(false);
            encodingStarted = null;
            releaseEncoding = null;
        }

        void blockNextEncoding(
                CountDownLatch encodingStarted,
                CountDownLatch releaseEncoding
        ) {
            this.encodingStarted = encodingStarted;
            this.releaseEncoding = releaseEncoding;
            blockNext.set(true);
        }

        @Override
        public String encode(CharSequence rawPassword) {
            if (blockNext.compareAndSet(true, false)) {
                CountDownLatch started = encodingStarted;
                CountDownLatch release = releaseEncoding;
                if (started == null || release == null) {
                    throw new IllegalStateException("blocking password encoder is not configured");
                }
                started.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("password encoding was not released");
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("password encoding was interrupted", exception);
                }
            }

            if (failNext.compareAndSet(true, false)) {
                throw new IllegalStateException("forced password encoding failure");
            }
            return delegate.encode(rawPassword);
        }

        @Override
        public boolean matches(CharSequence rawPassword, String encodedPassword) {
            return delegate.matches(rawPassword, encodedPassword);
        }

        @Override
        public boolean upgradeEncoding(String encodedPassword) {
            return delegate.upgradeEncoding(encodedPassword);
        }
    }

    private boolean tryComplete(
            InvitationCompletionGrant grant,
            String loginId
    ) {
        try {
            complete(grant, loginId);
            return true;
        } catch (InvalidInvitationException exception) {
            assertThat(exception).hasMessage(INVALID_INVITATION_MESSAGE);
            return false;
        }
    }
}
