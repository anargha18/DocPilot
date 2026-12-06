package com.docpilot.api.security;

import java.nio.charset.StandardCharsets;

/**
 * Password rules for new accounts: 12 to 72 bytes. Length beats composition rules (NIST SP 800-63B); the upper bound
 * is BCrypt's input limit, beyond which bytes would be silently ignored.
 */
public final class PasswordPolicy {

    public static final int MIN_LENGTH = 12;
    public static final int MAX_BYTES = 72;

    private PasswordPolicy() {
    }

    /** @throws IllegalArgumentException (HTTP 400) if the password breaks the policy */
    public static void validate(String password) {
        if (password == null || password.codePointCount(0, password.length()) < MIN_LENGTH) {
            throw new IllegalArgumentException("Password must be at least " + MIN_LENGTH + " characters long");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new IllegalArgumentException("Password must be at most " + MAX_BYTES + " bytes long");
        }
        if (password.isBlank()) {
            throw new IllegalArgumentException("Password must not be blank");
        }
    }
}
