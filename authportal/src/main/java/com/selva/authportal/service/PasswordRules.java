package com.selva.authportal.service;

import com.selva.authportal.exception.InvalidSubmissionException;

import java.nio.charset.StandardCharsets;

/** Rules shared by every place a password is set. */
final class PasswordRules {

    private PasswordRules() {
    }

    static void check(String password) {
        if (password == null || password.isBlank() || password.length() < 8) {
            throw new InvalidSubmissionException("Password must be at least 8 characters long.");
        }
        // BCrypt cannot use more than 72 bytes.
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new InvalidSubmissionException("Password is too long. Use at most 72 characters.");
        }
    }
}
