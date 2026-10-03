package com.ssams.account.application;

import com.ssams.account.domain.AppUser;
import com.ssams.account.domain.PasswordPolicy;
import com.ssams.account.domain.UserRole;
import com.ssams.account.domain.UserStatus;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.child.repository.ChildRepository;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.Serializable;
import java.security.SecureRandom;

@Service
public class AccountPasswordService {
    private static final String RESET_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    private final AppUserRepository users;
    private final ChildRepository children;
    private final PasswordEncoder encoder;
    private final SecureRandom random = new SecureRandom();

    public AccountPasswordService(AppUserRepository users, ChildRepository children, PasswordEncoder encoder) {
        this.users = users;
        this.children = children;
        this.encoder = encoder;
    }

    @Transactional
    public void changePassword(long userId, String currentPassword, String newPassword) {
        AppUser user = activeAccount(userId);
        if (!PasswordPolicy.isWithinByteLimit(currentPassword)
                || !encoder.matches(currentPassword, user.getPasswordHash())) {
            throw new PasswordChangeRejected("currentPassword", "password.current.invalid");
        }
        if (!PasswordPolicy.isValid(newPassword)) {
            throw new PasswordChangeRejected("newPassword", "password.new.invalid");
        }
        if (encoder.matches(newPassword, user.getPasswordHash())) {
            throw new PasswordChangeRejected("newPassword", "password.new.reused");
        }
        user.changePassword(encoder.encode(newPassword));
    }

    @Transactional
    public ResetPassword resetParentPassword(long parentId, long childId) {
        // 학생과 계정을 잠가 학생 조회 및 비밀번호 검증·저장을 동일 트랜잭션에서 처리한다.
        var child = children.findByIdForUpdate(childId)
                .orElseThrow(() -> new AccessDeniedException("Parent account is unavailable"));
        if (child.getParent().getId() != parentId) {
            throw new AccessDeniedException("Parent account is unavailable");
        }
        AppUser parent = activeAccount(parentId);
        if (parent.getRole() != UserRole.PARENT) {
            throw new AccessDeniedException("Parent account is unavailable");
        }
        StringBuilder password = new StringBuilder("Reset-");
        for (int i = 0; i < 12; i++) {
            password.append(RESET_ALPHABET.charAt(random.nextInt(RESET_ALPHABET.length())));
        }
        String rawPassword = password.toString();
        parent.changePassword(encoder.encode(rawPassword));
        return new ResetPassword(parentId, childId, parent.getName(), parent.getLoginId(), rawPassword);
    }

    private AppUser activeAccount(long userId) {
        return users.findByIdForUpdate(userId)
                .filter(user -> user.getStatus() == UserStatus.ACTIVE)
                .orElseThrow(() -> new AccessDeniedException("Active account is required"));
    }

    public static final class PasswordChangeRejected extends RuntimeException {
        private final String field;
        private final String code;

        private PasswordChangeRejected(String field, String code) {
            super(code);
            this.field = field;
            this.code = code;
        }

        public String field() { return field; }
        public String code() { return code; }
    }

    public record ResetPassword(long parentId, long childId, String parentName, String loginId,
                                String password) implements Serializable {
        @Override
        public String toString() {
            return "ResetPassword{parentId=" + parentId + ", sensitiveFields=[REDACTED]}";
        }
    }
}
