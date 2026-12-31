package com.jobhunter.security.protection;

import java.util.Locale;

/**
 * Who may create an account. The admin picks one in Admin → Settings; APPROVAL is the default.
 * - APPROVAL: anybody may ask for an account; it waits (PENDING) until the admin approves it.
 * - OPEN_WITH_EMAIL: anybody may sign up once the e-mail address is proven. The app cannot send e-mail yet, so a
 *   password sign-up waits for the admin as in APPROVAL; "Continue with Google" works at once, because Google has
 *   proven the address.
 * - INVITE_ONLY: only people with a one-time invite link from the admin.
 * - CLOSED: no new accounts at all, invites included (e.g. during maintenance).
 * An invite link works in every mode but CLOSED, and its account is active at once: the admin chose the person.
 */
public enum SignUpMode {
    APPROVAL, OPEN_WITH_EMAIL, INVITE_ONLY, CLOSED;

    public static final SignUpMode DEFAULT = APPROVAL;

    /** True when anybody may ask for an account without an invite. */
    public boolean isOpenToEveryone() {
        return this == APPROVAL || this == OPEN_WITH_EMAIL;
    }

    /** Reads "approval" / "INVITE_ONLY" from a request; a clear message for anything else. */
    public static SignUpMode parse(String text) {
        if (text != null) {
            for (SignUpMode mode : values()) {
                if (mode.name().equals(text.trim().toUpperCase(Locale.ROOT))) return mode;
            }
        }
        throw new IllegalArgumentException("Sign-up mode must be APPROVAL, OPEN_WITH_EMAIL, INVITE_ONLY or CLOSED");
    }
}
