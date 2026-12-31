package com.jobhunter.security.protection;

/**
 * The sign-up mode does not let this person create an account: it is CLOSED, or INVITE_ONLY and there is no
 * invite. An IllegalStateException ("not allowed right now", HTTP 409 for the sign-up form); "Continue with Google"
 * turns it into its own message on the login page (GoogleUserService).
 */
public class SignUpClosedException extends IllegalStateException {

    public SignUpClosedException(String message) {
        super(message);
    }
}
