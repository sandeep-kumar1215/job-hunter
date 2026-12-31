package com.jobhunter.security.twostep;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.regex.Pattern;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.protection.PasswordRecheck;
import com.jobhunter.security.protection.TooManyAttemptsException;
import com.jobhunter.security.sessions.ClientInfo;
import com.jobhunter.security.sessions.SecurityEventType;
import com.jobhunter.security.sessions.SecurityEvents;
import com.jobhunter.security.sessions.SignInHistory;
import com.jobhunter.security.sessions.SignInResult;
import com.jobhunter.util.SecretBox;

/**
 * The rules of 2-step verification (TOTP, RFC 6238, with any free authenticator app):
 * - setup: a new secret key, shown as a QR code and as text; it is saved (encrypted with SecretBox) only when a code
 *   from the app proves that the phone has it; then 10 one-time recovery codes are made (only hashes are kept);
 * - a code counts for its 30 seconds and one step before or after (the phone's clock may be a little off), and
 *   only once: the account remembers the last step used, so an old or a repeated code never works;
 * - every wrong code counts, wherever it was typed: after 10 within 15 minutes no code of that account is checked,
 *   neither at sign-in nor on Account & security, so a session cannot guess its way to new recovery codes;
 * - turning it off and new recovery codes need the password (limited like at the login form, PasswordRecheck) and a
 *   code; the admin cannot turn it off at all, because 2-step verification is required for admins.
 * Problems are IllegalArgumentException (HTTP 400), IllegalStateException (409) or TooManyAttemptsException (429).
 */
@Service
public class TwoStepService {

    public static final String ISSUER = "Job Hunter";
    public static final int RECOVERY_CODE_COUNT = 10;
    /** After this many wrong codes within WRONG_CODE_WINDOW (sign-in and Account & security together) no code is checked. */
    public static final int MAX_WRONG_CODES = 10;
    public static final Duration WRONG_CODE_WINDOW = Duration.ofMinutes(15);
    /** Recovery codes such as "k7qm2-xv9pd": 10 letters from 31 that cannot be mixed up (about 50 bits). */
    private static final String RECOVERY_LETTERS = "abcdefghjkmnpqrstuvwxyz23456789";
    private static final int RECOVERY_CODE_LENGTH = 10;
    private static final int RECOVERY_GROUP = 5;
    /** A code of the step just before or after the current one also counts. */
    private static final int ALLOWED_CLOCK_STEPS = 1;
    private static final Pattern APP_CODE = Pattern.compile("\\d{" + Totp.CODE_DIGITS + "}");
    static final String WRONG_CODE = "That code is not correct: type the newest 6-digit code from your authenticator app";
    static final String WAIT_AFTER_WRONG_CODES = "Too many wrong codes for this account: wait "
            + WRONG_CODE_WINDOW.toMinutes() + " minutes, then try again";

    /** How a typed code was accepted, or not. */
    public enum CodeCheck {
        APP_CODE, RECOVERY_CODE, WRONG,
        /** Not checked at all: the account had MAX_WRONG_CODES wrong codes within WRONG_CODE_WINDOW. */
        TOO_MANY_WRONG_CODES;

        public boolean isRight() {
            return this == APP_CODE || this == RECOVERY_CODE;
        }
    }

    /** What Account & security shows. required: an admin must keep it on. */
    public record Status(boolean on, boolean required, long recoveryCodesLeft) {}

    private final AppUserRepository userRepo;
    private final RecoveryCodeRepository recoveryCodes;
    private final TrustedBrowserRepository trustedBrowsers;
    private final PasswordEncoder passwordEncoder;
    private final PasswordRecheck passwordRecheck;
    private final SignInHistory history;
    private final SecurityEvents securityEvents;
    private final TransactionTemplate transaction;
    /**
     * One code check at a time, from its count of wrong codes to its result: two requests with the same code must
     * not both pass before either is saved, and guesses sent at the same moment must all be counted.
     */
    private final Object codeLock = new Object();
    private final SecureRandom random = new SecureRandom();

    public TwoStepService(AppUserRepository userRepo, RecoveryCodeRepository recoveryCodes,
                          TrustedBrowserRepository trustedBrowsers, PasswordEncoder passwordEncoder,
                          PasswordRecheck passwordRecheck, SignInHistory history, SecurityEvents securityEvents,
                          PlatformTransactionManager transactionManager) {
        this.userRepo = userRepo;
        this.recoveryCodes = recoveryCodes;
        this.trustedBrowsers = trustedBrowsers;
        this.passwordEncoder = passwordEncoder;
        this.passwordRecheck = passwordRecheck;
        this.history = history;
        this.securityEvents = securityEvents;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------------ the rules about who needs what

    public static boolean isOn(AppUser user) {
        return user.isTotpEnabled() && user.getTotpSecretEnc() != null;
    }

    /** An admin without 2-step verification must set it up before he can use the app (SignInSteps). */
    public static boolean mustSetUp(AppUser user) {
        return user.isAdmin() && !isOn(user);
    }

    public Status status(Long userId) {
        AppUser user = existingUser(userId);
        return new Status(isOn(user), user.isAdmin(), isOn(user) ? recoveryCodes.countByUserIdAndUsedAtIsNull(userId) : 0);
    }

    // ------------------------------------------------------------------ setup

    /**
     * Account & security -> Set up (or move to a new phone): asks for the password again, and for a code when 2-step
     * verification is already on. Returns a new secret key, saved only by confirmSetup.
     */
    public String startSetup(Long userId, String password, String code) {
        AppUser user = existingUser(userId);
        checkPassword(user, password);
        if (isOn(user)) requireRightCode(userId, code);
        return newSecretKey();
    }

    /** 20 random bytes in Base32, e.g. "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP". */
    public String newSecretKey() {
        byte[] secret = new byte[Totp.SECRET_BYTES];
        random.nextBytes(secret);
        return Base32.encode(secret);
    }

    /** The otpauth:// link that the QR code holds; authenticator apps read the account name and the key from it. */
    public static String otpauthLink(String username, String secretKey) {
        String label = encode(ISSUER + ":" + username);
        return "otpauth://totp/" + label + "?secret=" + secretKey + "&issuer=" + encode(ISSUER)
                + "&algorithm=SHA1&digits=" + Totp.CODE_DIGITS + "&period=" + Totp.STEP_SECONDS;
    }

    /**
     * The code proves that the app has the key: 2-step verification is on from now. Returns the 10 recovery codes,
     * the only time anybody sees them. Browsers trusted with an older key must type a code again.
     */
    public List<String> confirmSetup(Long userId, String secretKey, String code) {
        synchronized (codeLock) {
            return transaction.execute(status -> saveSetup(userId, secretKey, code));
        }
    }

    private List<String> saveSetup(Long userId, String secretKey, String code) {
        AppUser user = existingUser(userId);
        long step = matchingStep(Base32.decode(secretKey), clean(code), 0);
        if (step < 0) throw new IllegalArgumentException(WRONG_CODE);
        boolean movedToNewApp = isOn(user);
        user.setTotpSecretEnc(SecretBox.encrypt(secretKey));
        user.setTotpEnabled(true);
        user.setTotpLastStep(step);
        trustedBrowsers.deleteByUserId(userId);
        List<String> codes = replaceRecoveryCodes(userId);
        securityEvents.record(SecurityEventType.TWO_STEP_ENABLED, userId,
                movedToNewApp ? "Moved to a new authenticator app" : "2-step verification turned on");
        return codes;
    }

    // ------------------------------------------------------------------ checking a code

    /** At sign-in (SignInSteps): a code from the app (6 digits) or one of the recovery codes. See countedCheck. */
    public CodeCheck checkCode(Long userId, String typed) {
        return countedCheck(userId, typed, "Wrong 2-step code");
    }

    /**
     * Every code check, at sign-in and on Account & security. A right code is used up. A wrong one goes to the
     * account's sign-in history (which counts them) and to the security log; after MAX_WRONG_CODES within
     * WRONG_CODE_WINDOW no code of the account is checked, wherever it is typed. All of it happens while codeLock is
     * held, so guesses sent at the same moment are counted one after the other.
     */
    private CodeCheck countedCheck(Long userId, String typed, String whereWrong) {
        synchronized (codeLock) {
            Instant since = Instant.now().minus(WRONG_CODE_WINDOW);
            if (history.countSince(userId, SignInResult.TWO_STEP_FAILED, since) >= MAX_WRONG_CODES) {
                return CodeCheck.TOO_MANY_WRONG_CODES;
            }
            CodeCheck check = transaction.execute(status -> check(userId, typed));
            if (check == CodeCheck.WRONG) recordWrongCode(userId, whereWrong);
            return check;
        }
    }

    /** Account & security: the right code goes on; else HTTP 400 (wrong) or 429 (too many wrong codes). */
    private void requireRightCode(Long userId, String typed) {
        CodeCheck check = countedCheck(userId, typed, "Wrong 2-step code on Account & security");
        if (check == CodeCheck.TOO_MANY_WRONG_CODES) throw new TooManyAttemptsException(WAIT_AFTER_WRONG_CODES);
        if (!check.isRight()) throw new IllegalArgumentException(WRONG_CODE);
    }

    private void recordWrongCode(Long userId, String detail) {
        ClientInfo client = ClientInfo.current();
        history.record(userId, SignInResult.TWO_STEP_FAILED, client);
        securityEvents.record(SecurityEventType.TWO_STEP_FAILED, userId, null, detail, client);
    }

    private CodeCheck check(Long userId, String typed) {
        AppUser user = existingUser(userId);
        String clean = clean(typed);
        if (!isOn(user) || clean.isEmpty()) return CodeCheck.WRONG;
        if (APP_CODE.matcher(clean).matches()) {
            long step = matchingStep(Base32.decode(SecretBox.decrypt(user.getTotpSecretEnc())), clean, user.getTotpLastStep());
            if (step < 0) return CodeCheck.WRONG;
            user.setTotpLastStep(step);
            return CodeCheck.APP_CODE;
        }
        return useRecoveryCode(userId, clean) ? CodeCheck.RECOVERY_CODE : CodeCheck.WRONG;
    }

    /** The step whose code this is (now, or one step before or after), or -1. Steps up to lastUsedStep never count. */
    private static long matchingStep(byte[] secret, String code, long lastUsedStep) {
        if (!APP_CODE.matcher(code).matches()) return -1;
        long now = Totp.stepAt(Instant.now());
        for (long step = now - ALLOWED_CLOCK_STEPS; step <= now + ALLOWED_CLOCK_STEPS; step++) {
            if (step > lastUsedStep && Totp.sameCode(Totp.code(secret, step), code)) return step;
        }
        return -1;
    }

    private boolean useRecoveryCode(Long userId, String clean) {
        if (clean.length() != RECOVERY_CODE_LENGTH) return false;
        for (RecoveryCode code : recoveryCodes.findByUserIdAndUsedAtIsNull(userId)) {
            if (passwordEncoder.matches(clean, code.getCodeHash())) {
                code.setUsedAt(Instant.now());
                recoveryCodes.save(code);
                long left = recoveryCodes.countByUserIdAndUsedAtIsNull(userId);
                securityEvents.record(SecurityEventType.RECOVERY_CODE_USED, userId, left + " recovery codes left");
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ turning off, new recovery codes

    public void turnOff(Long userId, String password, String code) {
        AppUser user = existingUser(userId);
        if (user.isAdmin()) throw new IllegalStateException("2-step verification is required for admins: it cannot be turned off");
        if (!isOn(user)) throw new IllegalStateException("2-step verification is already off");
        checkPassword(user, password);
        requireRightCode(userId, code);
        transaction.executeWithoutResult(status -> {
            AppUser fresh = existingUser(userId);
            fresh.setTotpEnabled(false);
            fresh.setTotpSecretEnc(null);
            fresh.setTotpLastStep(0);
            recoveryCodes.deleteByUserId(userId);
            trustedBrowsers.deleteByUserId(userId);
            securityEvents.record(SecurityEventType.TWO_STEP_DISABLED, userId, "2-step verification turned off");
        });
    }

    /** 10 new recovery codes; the old ones stop working. */
    public List<String> newRecoveryCodes(Long userId, String password, String code) {
        AppUser user = existingUser(userId);
        if (!isOn(user)) throw new IllegalStateException("Turn on 2-step verification first");
        checkPassword(user, password);
        requireRightCode(userId, code);
        return transaction.execute(status -> {
            List<String> codes = replaceRecoveryCodes(userId);
            securityEvents.record(SecurityEventType.RECOVERY_CODES_RENEWED, userId, "New recovery codes");
            return codes;
        });
    }

    // ------------------------------------------------------------------ helpers

    private List<String> replaceRecoveryCodes(Long userId) {
        recoveryCodes.deleteByUserId(userId);
        List<String> shown = new ArrayList<>();
        Instant now = Instant.now();
        for (int i = 0; i < RECOVERY_CODE_COUNT; i++) {
            String code = newRecoveryCode();
            recoveryCodes.save(new RecoveryCode(userId, passwordEncoder.encode(clean(code)), now));
            shown.add(code);
        }
        return shown;
    }

    private String newRecoveryCode() {
        StringBuilder code = new StringBuilder();
        for (int position = 0; position < RECOVERY_CODE_LENGTH; position++) {
            if (position > 0 && position % RECOVERY_GROUP == 0) code.append('-');
            code.append(RECOVERY_LETTERS.charAt(random.nextInt(RECOVERY_LETTERS.length())));
        }
        return code.toString();
    }

    /** "123 456" and "K7QM2-XV9PD" are typed by people: spaces, dashes and capitals do not matter. */
    private static String clean(String typed) {
        if (typed == null) return "";
        return typed.replace(" ", "").replace("-", "").trim().toLowerCase(Locale.ROOT);
    }

    /** Accounts without a password (made through Google) have nothing to type here. Guessing is limited (PasswordRecheck). */
    private void checkPassword(AppUser user, String password) {
        if (!user.hasPassword()) return;
        if (password == null || password.isEmpty()) throw new IllegalArgumentException("Type your password");
        if (!passwordRecheck.matches(user, password)) {
            throw new IllegalArgumentException("Your password is not correct");
        }
    }

    private AppUser existingUser(Long userId) {
        return userRepo.findById(userId).orElseThrow(() -> new NoSuchElementException("No user with id " + userId));
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
