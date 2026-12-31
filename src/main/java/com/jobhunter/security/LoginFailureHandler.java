package com.jobhunter.security;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;

import com.jobhunter.security.protection.AccountPendingException;
import com.jobhunter.security.protection.LoginThrottle;
import com.jobhunter.security.protection.SignInGuardFilter;
import com.jobhunter.security.sessions.ClientInfo;
import com.jobhunter.security.sessions.SecurityEventType;
import com.jobhunter.security.sessions.SecurityEvents;
import com.jobhunter.security.sessions.SignInHistory;
import com.jobhunter.security.sessions.SignInResult;
import com.jobhunter.util.RefusalLog;
import com.jobhunter.util.Text;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Where a failed login goes (password form and "Continue with Google"): back to the login page with a short code,
 * which the page turns into a clear message (auth.js). Only these fixed codes are ever put in the address, never a
 * text from the request, so nobody can make the login page show a message of his own.
 * A wrong username and a wrong password get the same code, so the page never tells which user names exist;
 * "disabled" and "waiting for approval" are only said after the right password (see SecurityConfig.passwordLogins).
 * Every wrong password is counted (LoginThrottle): the fifth within 15 minutes pauses the account, and says so;
 * the pause is written to the account's sign-in history and to the admin's security log. The pause looks the same
 * for a name without an account: the same code (so the same words on the page, auth.js) and the same answer time.
 */
public class LoginFailureHandler implements AuthenticationFailureHandler {

    static final String WRONG_LOGIN = "/login?error";
    static final String DISABLED = "/login?error=disabled";
    static final String GOOGLE_FAILED = "/login?error=google";
    static final String GOOGLE_REFUSED = "/login?error=google-refused";
    static final String GOOGLE_SIGN_UP_CLOSED = "/login?error=google-closed";
    /** The "waiting for approval" page, for a sign-up request that the admin has not approved yet. */
    static final String PENDING = "/pending";
    static final String UNKNOWN_USER_NAME = "unknown user name";
    /**
     * The answer to the wrong password that starts a pause is sent this long after the sign-in arrived, whoever it
     * was for (see waitForTheSamePauseAnswerTime): longer than a password check plus the records of the pause.
     */
    static final Duration PAUSE_ANSWER_TIME = Duration.ofMillis(500);

    private static final Logger log = LoggerFactory.getLogger(LoginFailureHandler.class);

    private final LoginThrottle throttle;
    private final AppUserRepository accounts;
    private final SecurityEvents securityEvents;
    private final SignInHistory history;

    public LoginFailureHandler(LoginThrottle throttle, AppUserRepository accounts, SecurityEvents securityEvents,
                               SignInHistory history) {
        this.throttle = throttle;
        this.accounts = accounts;
        this.securityEvents = securityEvents;
        this.history = history;
    }

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
                                        AuthenticationException exception) throws IOException {
        logRefusal(request, exception);
        String page = pageFor(exception);
        if (exception instanceof BadCredentialsException && startsPause(request)) {
            page = SignInGuardFilter.PAUSED;
            recordPause(request);
            waitForTheSamePauseAnswerTime(request);
        }
        response.sendRedirect(request.getContextPath() + page);
    }

    /**
     * The answer that starts a pause leaves no earlier than PAUSE_ANSWER_TIME after the sign-in arrived
     * (SignInGuardFilter.STARTED_AT). A real account writes one more row here (its sign-in history) than a name
     * without an account; the same answer time for both means the clock cannot tell them apart, as the words cannot.
     */
    private static void waitForTheSamePauseAnswerTime(HttpServletRequest request) {
        if (!(request.getAttribute(SignInGuardFilter.STARTED_AT) instanceof Long startedAt)) return;
        long leftMillis = PAUSE_ANSWER_TIME.toMillis() - Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
        if (leftMillis <= 0) return;
        try {
            Thread.sleep(leftMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A new pause goes to the account's sign-in history and to the admin's security log (security/sessions). */
    private void recordPause(HttpServletRequest request) {
        Long accountId = accountFor(request.getParameter(SignInGuardFilter.LOGIN_FIELD)).map(AppUser::getId).orElse(null);
        ClientInfo client = ClientInfo.of(request);
        history.record(accountId, SignInResult.PAUSED, client);
        securityEvents.record(SecurityEventType.ACCOUNT_PAUSED, accountId, null, LoginThrottle.PAUSE_AFTER_FAILURES
                + " wrong passwords: sign-in paused for " + LoginThrottle.PAUSE.toMinutes() + " minutes", client);
    }

    /** The login page address (with its message code) for this failure. */
    static String pageFor(AuthenticationException exception) {
        if (exception instanceof AccountPendingException) return PENDING;
        if (exception instanceof DisabledException) return DISABLED;
        if (exception instanceof OAuth2AuthenticationException google) return pageForGoogle(google.getError().getErrorCode());
        return WRONG_LOGIN;
    }

    /** Counts this wrong password; true when it is the one that pauses the account. */
    private boolean startsPause(HttpServletRequest request) {
        String typedLogin = request.getParameter(SignInGuardFilter.LOGIN_FIELD);
        return throttle.recordFailure(typedLogin, request.getRemoteAddr(), Instant.now());
    }

    /**
     * One INFO line, so that "POST /login 302" in the request log has its reason: for the password form the account
     * (never the password), for Google the reason ("access_denied" when the person pressed Cancel at Google, or
     * GoogleUserService's own code such as "account_disabled").
     */
    private void logRefusal(HttpServletRequest request, AuthenticationException exception) {
        if (exception instanceof OAuth2AuthenticationException google) {
            log.info("Refused Google sign-in: {}", RefusalLog.oneLine(googleReason(google)));
            return;
        }
        log.info("Refused login for {}: {}", accountForLog(request.getParameter(SignInGuardFilter.LOGIN_FIELD)),
                exception.getMessage());
    }

    /**
     * The user name of the account that was typed (by user name or e-mail), or "unknown user name". The typed text
     * itself is never written: people sometimes type their password into the user-name box by mistake.
     */
    private String accountForLog(String typedLogin) {
        return accountFor(typedLogin).map(account -> "user name \"" + account.getUsername() + "\"").orElse(UNKNOWN_USER_NAME);
    }

    /** The account the typed user name or e-mail belongs to, as at sign-in. */
    private Optional<AppUser> accountFor(String typedLogin) {
        String typed = typedLogin == null ? "" : typedLogin.trim().toLowerCase(Locale.ROOT);
        return accounts.findByUsername(typed).or(() -> accounts.findByEmailIgnoreCase(typed));
    }

    /** Google's or the app's error code, with its description when there is one: "account_disabled: ...". */
    static String googleReason(OAuth2AuthenticationException e) {
        OAuth2Error error = e.getError();
        String detail = Text.firstNonBlank(error.getDescription(), e.getMessage());
        boolean onlyTheCode = detail.isEmpty() || detail.equals(error.getErrorCode());
        return onlyTheCode ? error.getErrorCode() : error.getErrorCode() + ": " + detail;
    }

    /** GoogleUserService names our own refusals; anything else (cancelled at Google, expired, ...) just failed. */
    private static String pageForGoogle(String errorCode) {
        if (GoogleUserService.ACCOUNT_PENDING.equals(errorCode)) return PENDING;
        if (GoogleUserService.ACCOUNT_DISABLED.equals(errorCode)) return DISABLED;
        if (GoogleUserService.ACCOUNT_NOT_ALLOWED.equals(errorCode)) return GOOGLE_REFUSED;
        if (GoogleUserService.SIGN_UP_CLOSED.equals(errorCode)) return GOOGLE_SIGN_UP_CLOSED;
        return GOOGLE_FAILED;
    }
}
