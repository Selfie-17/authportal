package com.selva.authportal.exception;

/** The password was right, but the owner of the email address has not confirmed it yet. */
public class PasswordConfirmationRequiredException extends RuntimeException {

    public PasswordConfirmationRequiredException() {
        super("Please confirm your password before using it. Choose \"Forgot password?\" to do this by email, "
                + "or sign in with Google.");
    }
}
