package com.jobhunter.security.sessions;

/** What the admin's security log (Admin -> Security) records. */
public enum SecurityEventType {
    SIGN_IN_FAILED,
    ACCOUNT_PAUSED,
    PASSWORD_CHANGED,
    PASSWORD_RESET,
    ROLE_CHANGED,
    ACCOUNT_DISABLED,
    ACCOUNT_ENABLED,
    ACCOUNT_APPROVED,
    ACCOUNT_REJECTED,
    INVITE_CREATED,
    INVITE_REVOKED,
    SIGN_UP,
    TWO_STEP_ENABLED,
    TWO_STEP_DISABLED,
    TWO_STEP_FAILED,
    RECOVERY_CODE_USED,
    RECOVERY_CODES_RENEWED,
    DEVICE_SIGNED_OUT,
    SIGNED_OUT_EVERYWHERE,
    /** A "Keep me signed in" cookie was used twice: somebody copied it, so every device was signed out. */
    REMEMBER_ME_THEFT
}
