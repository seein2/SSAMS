package com.ssams.account.application;

import com.ssams.account.repository.AccountInvitationRepository;
import com.ssams.global.i18n.SupportedLanguage;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

@Service
public class ParentInvitationService {

    private static final Pattern INVITATION_CODE =
            Pattern.compile("[A-HJ-NP-Z2-9]{6}");
    private static final Pattern LOGIN_ID =
            Pattern.compile("[a-z0-9._-]{4,50}");
    private static final int MIN_PASSWORD_CODE_POINTS = 10;
    private static final int MAX_BCRYPT_BYTES = 72;
    private static final Duration MAX_INVITATION_TTL = Duration.ofDays(7);
    private static final Duration MAX_COMPLETION_GRANT_TTL = Duration.ofMinutes(30);

    private final ParentInvitationTransactionService transactionService;
    private final InvitationTokenService tokenService;
    private final AccountInvitationRepository invitationRepository;
    private final Clock clock;
    private final Duration invitationTtl;
    private final Duration completionGrantTtl;

    public ParentInvitationService(
            ParentInvitationTransactionService transactionService,
            InvitationTokenService tokenService,
            AccountInvitationRepository invitationRepository,
            Clock clock,
            @Value("${ssams.invitation.ttl:PT72H}") Duration invitationTtl,
            @Value("${ssams.invitation.completion-grant-ttl:PT10M}") Duration completionGrantTtl
    ) {
        this.transactionService = transactionService;
        this.tokenService = tokenService;
        this.invitationRepository = invitationRepository;
        this.clock = clock;
        this.invitationTtl = requirePositiveDuration(
                invitationTtl,
                MAX_INVITATION_TTL,
                "invitationTtl"
        );
        this.completionGrantTtl = requirePositiveDuration(
                completionGrantTtl,
                MAX_COMPLETION_GRANT_TTL,
                "completionGrantTtl"
        );
    }

    /**
     * Issue #5의 학생 등록 트랜잭션에서 재사용할 내부 계정 생성 유스케이스다.
     * 별도의 학부모 생성 HTTP 엔드포인트는 제공하지 않는다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public IssuedInvitation createInvitedParentAndIssue(
            String name,
            String phone,
            String email
    ) {
        String normalizedName = normalizeRequired(name, 100, "name");
        String normalizedPhone = normalizeOptional(phone, 30, "phone");
        String normalizedEmail = normalizeOptional(email, 254, "email");
        String rawCode = generateUnusedInvitationCode();

        ParentInvitationTransactionService.IssuanceReceipt receipt =
                transactionService.createInvitedParentAndIssue(
                        normalizedName,
                        normalizedPhone,
                        normalizedEmail,
                        tokenService.hash(rawCode),
                        invitationTtl
                );

        return new IssuedInvitation(receipt.parentId(), rawCode, receipt.expiresAt());
    }

    public IssuedInvitation reissueInvitation(long parentId) {
        String rawCode = generateUnusedInvitationCode();

        ParentInvitationTransactionService.IssuanceReceipt receipt =
                transactionService.reissueInvitation(
                        parentId,
                        tokenService.hash(rawCode),
                        invitationTtl
                );

        return new IssuedInvitation(receipt.parentId(), rawCode, receipt.expiresAt());
    }

    public void revokeInvitations(long parentId) {
        transactionService.revokeInvitations(parentId);
    }

    public InvitationCompletionGrant verifyInvitation(String invitationCode) {
        String normalizedCode = normalizeInvitationCode(invitationCode);
        ParentInvitationTransactionService.VerificationReceipt receipt =
                transactionService.verifyInvitation(
                        tokenService.hash(normalizedCode),
                        completionGrantTtl
                );

        return new InvitationCompletionGrant(
                tokenService.generateRawToken(),
                receipt.invitationId(),
                receipt.parentId(),
                receipt.validUntil()
        );
    }

    public boolean isCompletionGrantUsable(InvitationCompletionGrant grant) {
        return grant != null && grant.isUsableAt(now());
    }

    public boolean matchesCompletionFlow(
            InvitationCompletionGrant grant,
            String flowId
    ) {
        return grant != null && grant.matchesFlowId(flowId);
    }

    public void completeInvitation(
            InvitationCompletionGrant grant,
            String flowId,
            String loginId,
            String password,
            String passwordConfirmation
    ) {
        completeInvitation(
                grant,
                flowId,
                loginId,
                password,
                passwordConfirmation,
                null
        );
    }

    public void completeInvitation(
            InvitationCompletionGrant grant,
            String flowId,
            String loginId,
            String password,
            String passwordConfirmation,
            SupportedLanguage preferredLanguage
    ) {
        requireUsableGrant(grant, flowId);
        String normalizedLoginId = normalizeLoginId(loginId);
        String validatedPassword = validatePassword(password, passwordConfirmation);

        try {
            transactionService.completeInvitation(
                    grant.parentId(),
                    grant.invitationId(),
                    grant.getValidUntil(),
                    normalizedLoginId,
                    validatedPassword,
                    preferredLanguage == null ? null : preferredLanguage.code()
            );
        } catch (DataIntegrityViolationException exception) {
            if (isLoginIdUniqueViolation(exception)) {
                throw new LoginIdUnavailableException();
            }
            throw exception;
        }
    }

    private String generateUnusedInvitationCode() {
        for (int attempt = 0; attempt < 10; attempt++) {
            String code = tokenService.generateInvitationCode();
            if (invitationRepository.findReferenceByTokenHash(tokenService.hash(code)).isEmpty()) {
                return code;
            }
        }
        throw new IllegalStateException("사용 가능한 초대 코드를 생성하지 못했습니다.");
    }

    private void requireUsableGrant(InvitationCompletionGrant grant, String flowId) {
        if (grant == null || !grant.matchesFlowId(flowId) || !grant.isUsableAt(now())) {
            throw new InvalidInvitationException();
        }
    }

    private static String normalizeInvitationCode(String invitationCode) {
        if (invitationCode == null) {
            throw new InvalidInvitationException();
        }
        String normalized = invitationCode.strip().toUpperCase(Locale.ROOT);
        if (!INVITATION_CODE.matcher(normalized).matches()) {
            throw new InvalidInvitationException();
        }
        return normalized;
    }

    private static String normalizeLoginId(String loginId) {
        if (loginId == null) {
            throw new LoginIdUnavailableException();
        }
        String normalized = loginId.strip().toLowerCase(Locale.ROOT);
        if (!LOGIN_ID.matcher(normalized).matches()) {
            throw new LoginIdUnavailableException();
        }
        return normalized;
    }

    private static String validatePassword(String password, String confirmation) {
        if (password == null || confirmation == null
                || password.isBlank()
                || !password.equals(confirmation)) {
            throw new InvalidInvitationInputException();
        }
        int codePoints = password.codePointCount(0, password.length());
        int utf8Bytes = password.getBytes(StandardCharsets.UTF_8).length;
        if (codePoints < MIN_PASSWORD_CODE_POINTS || utf8Bytes > MAX_BCRYPT_BYTES) {
            throw new InvalidInvitationInputException();
        }
        return password;
    }

    private static String normalizeRequired(String value, int maxLength, String fieldName) {
        Objects.requireNonNull(value, fieldName + " must not be null");
        String normalized = value.strip();
        if (normalized.isEmpty() || normalized.length() > maxLength) {
            throw new IllegalArgumentException(fieldName + " length is invalid");
        }
        return normalized;
    }

    private static String normalizeOptional(String value, int maxLength, String fieldName) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.strip();
        if (normalized.length() > maxLength) {
            throw new IllegalArgumentException(fieldName + " length is invalid");
        }
        return normalized;
    }

    private static Duration requirePositiveDuration(
            Duration duration,
            Duration maximum,
            String propertyName
    ) {
        Objects.requireNonNull(duration, propertyName + " must not be null");
        if (duration.isZero() || duration.isNegative() || duration.compareTo(maximum) > 0) {
            throw new IllegalArgumentException(
                    propertyName + " must be greater than zero and at most " + maximum
            );
        }
        return duration;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static boolean isLoginIdUniqueViolation(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof ConstraintViolationException violation
                    && "uk_app_user_login_id".equalsIgnoreCase(violation.getConstraintName())) {
                return true;
            }
            String message = current.getMessage();
            if (message != null && message.contains("uk_app_user_login_id")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
