package com.duofolk.user.account;

import java.util.Locale;
import java.util.regex.Pattern;

public final class RegistrationRules {
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    private RegistrationRules() {}

    public static String normalizeEmail(String email) {
        if (email == null || !EMAIL.matcher(email.trim()).matches()) {
            throw new IllegalArgumentException("email is invalid");
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }

    public static String normalizeNickname(String nickname) {
        if (nickname == null) {
            throw new IllegalArgumentException("nickname is required");
        }
        String value = nickname.trim();
        if (value.isEmpty()
                || value.codePointCount(0, value.length()) > 32
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("nickname must contain 1..32 non-control characters");
        }
        return value;
    }

    public static void validatePassword(String password) {
        if (password == null
                || password.codePointCount(0, password.length()) < 8
                || password.codePointCount(0, password.length()) > 128) {
            throw new IllegalArgumentException("password must contain 8..128 characters");
        }
    }
}
