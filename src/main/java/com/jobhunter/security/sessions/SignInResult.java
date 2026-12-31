package com.jobhunter.security.sessions;

/** How a sign-in attempt ended, as the sign-in history shows it. */
public enum SignInResult {
    /** Password (and, when it is on, the 2-step code). */
    SUCCESS,
    /** "Continue with Google". */
    GOOGLE,
    /** A "Keep me signed in" cookie opened a new session. */
    KEEP_SIGNED_IN,
    /** Password plus one of the recovery codes instead of the authenticator app's code. */
    RECOVERY_CODE,
    WRONG_PASSWORD,
    TWO_STEP_FAILED,
    /** Too many wrong passwords: the account is paused for a while (security/protection). */
    PAUSED,
    DISABLED;

    public boolean isSuccess() {
        return this == SUCCESS || this == GOOGLE || this == KEEP_SIGNED_IN || this == RECOVERY_CODE;
    }
}
