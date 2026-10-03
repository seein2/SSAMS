package com.ssams.account.domain;

import java.nio.charset.StandardCharsets;

public final class PasswordPolicy {
    private PasswordPolicy() {
    }

    public static boolean isValid(String password) {
        return password != null && !password.isBlank()
                && password.codePointCount(0, password.length()) >= 10
                && isWithinByteLimit(password);
    }

    public static boolean isWithinByteLimit(String password) {
        return password != null && password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }
}
