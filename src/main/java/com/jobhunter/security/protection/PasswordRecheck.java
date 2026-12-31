package com.jobhunter.security.protection;

import java.time.Instant;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.sessions.ClientInfo;
import com.jobhunter.security.sessions.SecurityEventType;
import com.jobhunter.security.sessions.SecurityEvents;
import com.jobhunter.security.sessions.SignInHistory;
import com.jobhunter.security.sessions.SignInResult;

/**
 * The password that a signed-in user types again before a sensitive change: a new password (My account), or setting
 * up, moving or turning off 2-step verification and new recovery codes (Account & security). Whoever holds a session
 * (a computer left signed in, a copied cookie) must not be able to guess it there without end, so it is limited like
 * at the login form, with the same counts per account (LoginThrottle): 5 wrong passwords within 15 minutes, here and
 * at the login form together, pause the account for 15 minutes, and while it is paused no password is checked here
 * either. Passwords sent at the same moment all count. There is no bot puzzle here: a session is needed anyway.
 * Each wrong password and each pause goes to the account's sign-in history and to the admin's security log, in a
 * transaction of its own, so it stays when the change that asked for the password is undone.
 * Used by AppUserService (My account) and TwoStepService (Account & security).
 */
@Component
public class PasswordRecheck {

    static final String PAUSED = "Too many wrong passwords: this account is paused for " + LoginThrottle.PAUSE.toMinutes()
            + " minutes. Try again later, or ask the admin to unlock it";
    private static final String WRONG_PASSWORD = "Wrong password typed again on My account or Account & security";

    private final LoginThrottle throttle;
    private final PasswordEncoder passwordEncoder;
    private final SignInHistory history;
    private final SecurityEvents securityEvents;
    private final TransactionTemplate ownTransaction;

    public PasswordRecheck(LoginThrottle throttle, PasswordEncoder passwordEncoder, SignInHistory history,
                           SecurityEvents securityEvents, PlatformTransactionManager transactionManager) {
        this.throttle = throttle;
        this.passwordEncoder = passwordEncoder;
        this.history = history;
        this.securityEvents = securityEvents;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * True when typed is the account's password. Refused with TooManyAttemptsException (HTTP 429) while the account
     * is paused, and for the wrong password that starts the pause.
     */
    public boolean matches(AppUser account, String typed) {
        Instant now = Instant.now();
        LoginThrottle.Attempt attempt = throttle.startAttempt(account.getId(), now);
        try {
            if (attempt.isRefused()) throw new TooManyAttemptsException(PAUSED);
            if (passwordEncoder.matches(typed, account.getPasswordHash())) {
                throttle.recordSuccess(account.getId());
                return true;
            }
            countWrongPassword(account.getId(), now);
            return false;
        } finally {
            throttle.finish(attempt);
        }
    }

    private void countWrongPassword(Long accountId, Instant now) {
        boolean pauseStarts = throttle.recordFailure(accountId, now);
        ClientInfo client = ClientInfo.current();
        ownTransaction.executeWithoutResult(status -> {
            history.record(accountId, SignInResult.WRONG_PASSWORD, client);
            securityEvents.record(SecurityEventType.SIGN_IN_FAILED, accountId, null, WRONG_PASSWORD, client);
            if (pauseStarts) {
                history.record(accountId, SignInResult.PAUSED, client);
                securityEvents.record(SecurityEventType.ACCOUNT_PAUSED, accountId, null, LoginThrottle.PAUSE_AFTER_FAILURES
                        + " wrong passwords: sign-in paused for " + LoginThrottle.PAUSE.toMinutes() + " minutes", client);
            }
        });
        if (pauseStarts) throw new TooManyAttemptsException(PAUSED);
    }
}
