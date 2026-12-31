package com.jobhunter.security.protection;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;

/**
 * Slows down password guessing, at the login form and where a signed-in user types his password again
 * (PasswordRecheck). SignInGuardFilter and PasswordRecheck ask it before a password is checked (startAttempt);
 * LoginFailureHandler and PasswordRecheck tell it about every wrong password.
 * - Per account: after 3 wrong passwords the bot puzzle is needed; after 5 within 15 minutes the account is paused
 *   for 15 minutes, and then even the right password is refused.
 * - Per network address: after 20 wrong passwords within 15 minutes that address must wait.
 * A check that may go ahead takes its place in the counts at once and keeps it until it is over (finish): until its
 * answer is known it counts as a mistake. So requests sent at the same moment cannot all slip through before the
 * first wrong password is counted. A right password gives its place back; a wrong one has become a counted mistake.
 * The account is found from what was typed (user name or e-mail), so both count together. Names that belong to no
 * account are counted the same way, so a pause never tells whether an account exists.
 * Kept in memory: a restart forgets the counts, which is fine for one app on one PC (an attacker cannot restart it).
 * The counts are read and changed only while this object is locked (synchronized), so every decision sees the others.
 */
@Component
public class LoginThrottle {

    public static final int PUZZLE_AFTER_FAILURES = 3;
    public static final int PAUSE_AFTER_FAILURES = 5;
    public static final Duration FAILURE_WINDOW = Duration.ofMinutes(15);
    public static final Duration PAUSE = Duration.ofMinutes(15);
    public static final int MAX_FAILURES_PER_ADDRESS = 20;
    /**
     * The longest typed name kept as it is: the longest e-mail address an account can have (AppUserService). Longer
     * names belong to no account, so they all count under one key and are never looked up: a flood of long made-up
     * names cannot fill the memory.
     */
    public static final int MAX_KEPT_NAME_LENGTH = 200;
    private static final String TOO_LONG_NAME_KEY = "name:(longer than " + MAX_KEPT_NAME_LENGTH + " characters)";
    private static final Pattern SPACES = Pattern.compile("\\s+");

    /** What startAttempt decided about one password check. */
    public enum Verdict {
        CHECK_PASSWORD,
        /** Check it only with a solved bot puzzle (the login form; PasswordRecheck needs a session instead). */
        PUZZLE_FIRST,
        /** Refused: too many wrong passwords from this network address. */
        ADDRESS_WAITS,
        /** Refused: the account is paused, or the checks already running would use up what it has left. */
        ACCOUNT_PAUSED
    }

    /** One password check. Unless it is refused, it holds a place in the counts until finish(attempt). */
    public record Attempt(String accountKey, String address, Verdict verdict) {
        public boolean isRefused() {
            return verdict == Verdict.ADDRESS_WAITS || verdict == Verdict.ACCOUNT_PAUSED;
        }
    }

    private final AttemptCounter accountFailures = new AttemptCounter(FAILURE_WINDOW);
    private final AttemptCounter addressFailures = new AttemptCounter(FAILURE_WINDOW);
    /** Paused accounts (and typed names) and the end of their pause. */
    private final Map<String, Instant> pausedUntil = new HashMap<>();
    /** The password checks going on right now, per account (or typed name) and per network address. */
    private final Map<String, Integer> accountChecksRunning = new HashMap<>();
    private final Map<String, Integer> addressChecksRunning = new HashMap<>();
    private final AppUserRepository accounts;

    public LoginThrottle(AppUserRepository accounts) {
        this.accounts = accounts;
    }

    /** The login form (SignInGuardFilter), before Spring checks the password. */
    public Attempt startAttempt(String typedLogin, String address, Instant now) {
        return start(keyFor(typedLogin), address, now);    // the database lookup happens outside the lock
    }

    /** The password typed again by a signed-in user (PasswordRecheck): the account's limits, not the address's. */
    public Attempt startAttempt(Long accountId, Instant now) {
        return start(accountKey(accountId), null, now);
    }

    /** The check is over, whatever its answer: it gives its place back (a wrong password was counted already). */
    public synchronized void finish(Attempt attempt) {
        if (attempt.isRefused()) return;
        giveBack(accountChecksRunning, attempt.accountKey());
        if (attempt.address() != null) giveBack(addressChecksRunning, attempt.address());
    }

    public boolean isPaused(String typedLogin, Instant now) {
        return pauseEnd(keyFor(typedLogin), now).isPresent();
    }

    /** A wrong password at the login form (or an unknown name). True when this failure starts a pause. */
    public boolean recordFailure(String typedLogin, String address, Instant now) {
        return countFailure(keyFor(typedLogin), address, now);
    }

    /** A wrong password typed again by a signed-in user (PasswordRecheck). True when this failure starts a pause. */
    public boolean recordFailure(Long accountId, Instant now) {
        return countFailure(accountKey(accountId), null, now);
    }

    /** The right password: the account's earlier mistakes are forgotten (the address's are not). */
    public synchronized void recordSuccess(Long accountId) {
        accountFailures.forget(accountKey(accountId));
    }

    /** For the admin: when the pause of this account ends; empty when it is not paused. */
    public Optional<Instant> pausedUntil(Long accountId, Instant now) {
        return pauseEnd(accountKey(accountId), now);
    }

    /** The admin's "Unlock": the pause ends now and the mistakes are forgotten. */
    public synchronized void unpause(Long accountId) {
        pausedUntil.remove(accountKey(accountId));
        accountFailures.forget(accountKey(accountId));
    }

    /** Forgets every count and pause (used by the tests, so one test's mistakes never slow down the next). */
    public synchronized void forgetEverything() {
        pausedUntil.clear();
        accountFailures.forgetAll();
        addressFailures.forgetAll();
        accountChecksRunning.clear();
        addressChecksRunning.clear();
    }

    /**
     * The decision and, unless it is a refusal, the place in the counts, in one step. Checks still running count as
     * mistakes: if they all turn out wrong, this one must not be one too many. address null: no address limit.
     */
    private synchronized Attempt start(String accountKey, String address, Instant now) {
        if (address != null) {
            int addressMistakes = addressFailures.count(address, now) + running(addressChecksRunning, address);
            if (addressMistakes >= MAX_FAILURES_PER_ADDRESS) return new Attempt(accountKey, address, Verdict.ADDRESS_WAITS);
        }
        int mistakes = accountFailures.count(accountKey, now) + running(accountChecksRunning, accountKey);
        if (pauseEnd(accountKey, now).isPresent() || mistakes >= PAUSE_AFTER_FAILURES) {
            return new Attempt(accountKey, address, Verdict.ACCOUNT_PAUSED);
        }
        accountChecksRunning.merge(accountKey, 1, Integer::sum);
        if (address != null) addressChecksRunning.merge(address, 1, Integer::sum);
        Verdict verdict = mistakes >= PUZZLE_AFTER_FAILURES ? Verdict.PUZZLE_FIRST : Verdict.CHECK_PASSWORD;
        return new Attempt(accountKey, address, verdict);
    }

    private synchronized boolean countFailure(String key, String address, Instant now) {
        if (address != null) addressFailures.record(address, now);
        accountFailures.record(key, now);
        if (accountFailures.count(key, now) < PAUSE_AFTER_FAILURES) return false;
        pausedUntil.put(key, now.plus(PAUSE));
        accountFailures.forget(key);   // after the pause the person gets a fresh start
        return true;
    }

    private synchronized Optional<Instant> pauseEnd(String key, Instant now) {
        Instant end = pausedUntil.get(key);
        if (end == null) return Optional.empty();
        if (!end.isAfter(now)) {
            pausedUntil.remove(key);
            return Optional.empty();
        }
        return Optional.of(end);
    }

    private static int running(Map<String, Integer> checksRunning, String key) {
        return checksRunning.getOrDefault(key, 0);
    }

    private static void giveBack(Map<String, Integer> checksRunning, String key) {
        int left = running(checksRunning, key) - 1;
        if (left <= 0) checksRunning.remove(key);
        else checksRunning.put(key, left);
    }

    /**
     * "account:7" for a known account (by user name or e-mail), else "name:" and the typed text, in lower case and
     * with single spaces ("  Some  Body " and "some body" are the same name).
     */
    private String keyFor(String typedLogin) {
        String typed = typedLogin == null ? "" : SPACES.matcher(typedLogin.trim()).replaceAll(" ").toLowerCase(Locale.ROOT);
        if (typed.length() > MAX_KEPT_NAME_LENGTH) return TOO_LONG_NAME_KEY;
        Optional<AppUser> account = accounts.findByUsername(typed).or(() -> accounts.findByEmailIgnoreCase(typed));
        return account.map(found -> accountKey(found.getId())).orElse("name:" + typed);
    }

    private static String accountKey(Long accountId) {
        return "account:" + accountId;
    }
}
