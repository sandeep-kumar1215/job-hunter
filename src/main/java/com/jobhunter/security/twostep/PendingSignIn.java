package com.jobhunter.security.twostep;

import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;

import org.springframework.security.core.Authentication;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * A sign-in between the password (or Google) and the 2-step code, kept in the browser's session: nobody is signed
 * in yet. It remembers the login that the right code will finish, whether "Keep me signed in" was ticked, and how
 * many wrong codes were typed. It lasts 10 minutes; after 5 wrong codes the password must be typed again.
 * setupRequired: an admin without 2-step verification, who must set it up first (setupKey: the new key).
 */
public final class PendingSignIn implements Serializable {

    private static final long serialVersionUID = 1L;
    static final String SESSION_ATTRIBUTE = "jobhunter.pendingSignIn";
    static final Duration TIME_TO_FINISH = Duration.ofMinutes(10);
    static final int MAX_WRONG_CODES = 5;

    private final Long userId;
    private final Authentication authentication;
    private final boolean keepSignedIn;
    private final boolean google;
    private final boolean setupRequired;
    private final Instant startedAt;
    private int wrongCodes;
    private String setupKey;

    PendingSignIn(Long userId, Authentication authentication, boolean keepSignedIn, boolean google, boolean setupRequired) {
        this.userId = userId;
        this.authentication = authentication;
        this.keepSignedIn = keepSignedIn;
        this.google = google;
        this.setupRequired = setupRequired;
        this.startedAt = Instant.now();
    }

    /** The sign-in waiting in this browser's session, or null (none, or older than 10 minutes). */
    static PendingSignIn of(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) return null;
        Object saved = session.getAttribute(SESSION_ATTRIBUTE);
        if (!(saved instanceof PendingSignIn pending)) return null;
        if (pending.startedAt.plus(TIME_TO_FINISH).isBefore(Instant.now())) {
            session.removeAttribute(SESSION_ATTRIBUTE);
            return null;
        }
        return pending;
    }

    void saveIn(HttpServletRequest request) {
        request.getSession().setAttribute(SESSION_ATTRIBUTE, this);
    }

    static void forget(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) session.removeAttribute(SESSION_ATTRIBUTE);
    }

    /** Counts one more wrong code; true when that was the last one allowed. */
    boolean countWrongCode() {
        wrongCodes++;
        return wrongCodes >= MAX_WRONG_CODES;
    }

    int attemptsLeft() {
        return Math.max(0, MAX_WRONG_CODES - wrongCodes);
    }

    Long userId() { return userId; }
    Authentication authentication() { return authentication; }
    boolean keepSignedIn() { return keepSignedIn; }
    boolean isGoogle() { return google; }
    boolean isSetupRequired() { return setupRequired; }
    String setupKey() { return setupKey; }
    void setSetupKey(String key) { this.setupKey = key; }
}
