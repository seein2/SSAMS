package com.ssams.member.service;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

@Service
public class ParentInvitationService {

    private static final Pattern INVITATION_CODE =
            Pattern.compile("[A-Za-z0-9_-]{40,128}");
    private static final Pattern LOGIN_ID =
            Pattern.compile("[a-z0-9._-]{4,50}");
    private static final int MIN_PASSWORD_CODE_POINTS = 10;
    private static final int MAX_BCRYPT_BYTES = 72;
    private static final Duration MAX_INVITATION_TTL = Duration.ofDays(7);

    private final ParentInvitationTransactionService transactionService;
    private final InvitationTokenService tokenService;
    private final Duration invitationTtl;

    public ParentInvitationService(
            ParentInvitationTransactionService transactionService,
            InvitationTokenService tokenService,
            @Value("${ssams.invitation.ttl:PT72H}") Duration invitationTtl
    ) {
        this.transactionService = transactionService;
        this.tokenService = tokenService;
        this.invitationTtl = requirePositiveTtl(invitationTtl);
    }

    /**
     * Issue #5의 학생 등록 트랜잭션에서 재사용할 내부 계정 생성 유스케이스다.
     * 별도의 학부모 생성 HTTP 엔드포인트는 제공하지 않는다.
     */
    public IssuedInvitation createInvitedParentAndIssue(
            String name,
            String phone,
            String email
    ) {
        String normalizedName = normalizeRequired(name, 100, "name");
        String normalizedPhone = normalizeOptional(phone, 30, "phone");
        String normalizedEmail = normalizeOptional(email, 254, "email");
        String rawCode = tokenService.generateRawToken();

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
        String rawCode = tokenService.generateRawToken();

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

    public void completeInvitation(
            String invitationCode,
            String loginId,
            String password,
            String passwordConfirmation,
            String preferredLanguage
    ) {
        String normalizedCode = normalizeInvitationCode(invitationCode);
        String normalizedLoginId = normalizeLoginId(loginId);
        String validatedPassword = validatePassword(password, passwordConfirmation);
        String normalizedLanguage = normalizePreferredLanguage(preferredLanguage);

        try {
            transactionService.completeInvitation(
                    tokenService.hash(normalizedCode),
                    normalizedLoginId,
                    validatedPassword,
                    normalizedLanguage
            );
        } catch (DataIntegrityViolationException exception) {
            if (isLoginIdUniqueViolation(exception)) {
                throw new LoginIdUnavailableException();
            }
            throw exception;
        }
    }

    private static String normalizeInvitationCode(String invitationCode) {
        if (invitationCode == null) {
            throw new InvalidInvitationException();
        }
        String normalized = invitationCode.strip();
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

    private static String normalizePreferredLanguage(String preferredLanguage) {
        if (preferredLanguage == null) {
            throw new InvalidInvitationInputException();
        }
        String normalized = preferredLanguage.strip().toLowerCase(Locale.ROOT);
        if (!normalized.equals("ko") && !normalized.equals("en")) {
            throw new InvalidInvitationInputException();
        }
        return normalized;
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

    private static Duration requirePositiveTtl(Duration ttl) {
        Objects.requireNonNull(ttl, "invitationTtl must not be null");
        if (ttl.isZero() || ttl.isNegative() || ttl.compareTo(MAX_INVITATION_TTL) > 0) {
            throw new IllegalArgumentException(
                    "invitationTtl must be greater than zero and at most seven days"
            );
        }
        return ttl;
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
