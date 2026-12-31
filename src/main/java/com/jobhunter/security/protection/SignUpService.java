package com.jobhunter.security.protection;

import java.time.Instant;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.security.AccountStatus;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserService;
import com.jobhunter.security.AppUserService.NewVisitor;
import com.jobhunter.security.sessions.SecurityEventType;
import com.jobhunter.security.sessions.SecurityEvents;

/**
 * Sign-up (POST /api/register), step by step:
 * 1. the admin account must exist, and the sign-up mode must allow it (INVITE_ONLY needs an invite, CLOSED lets
 *    nobody in);
 * 2. the bot checks that need no typing: at most 5 sign-ups per hour from one network address, and the honeypot;
 * 3. the fields: the tick for the Terms and Privacy notice, the name, the e-mail and the password rules;
 * 4. the bot puzzle and the time the form was open (SignUpGuard);
 * 5. the account: ACTIVE at once through an invite, otherwise PENDING until the admin approves it; the admin's
 *    security log gets a SIGN_UP event.
 * When the e-mail already has an account, nothing is created but the answer is the same as for a new request,
 * so the form never tells who is registered (only an invited person, whom the admin chose, is told).
 */
@Service
public class SignUpService {

    public static final String ADMIN_MISSING = "The admin account does not exist yet: open /setup first";
    public static final String SIGN_UP_CLOSED = "Sign-up is closed right now. Please try again later.";
    public static final String INVITE_NEEDED = "Job Hunter is invite-only right now: ask the admin for an invite link.";
    public static final String INVITE_NOT_VALID = "This invite link does not work any more: it was used, taken back "
            + "or has expired. Ask the admin for a new one.";
    public static final String TERMS_NOT_ACCEPTED = "Please tick the box to accept the Terms and the Privacy notice.";
    public static final String EMAIL_TAKEN_WITH_INVITE = "This e-mail address already has an account: sign in "
            + "instead, or ask the admin to reset your password.";

    /** What the sign-up page sends (AuthController.RegisterRequest), plus the honeypot and the solved puzzle. */
    public record SignUpForm(String displayName, String email, String password, boolean acceptedTerms,
                             String honeypot, String puzzle, String puzzleAnswer, String inviteSecret) {
        @Override
        public String toString() {   // debug logs print records: never the password or the invite's secret
            return "SignUpForm[displayName=" + displayName + ", email=" + email + ", password=(hidden), acceptedTerms="
                    + acceptedTerms + ", invite=" + (inviteSecret == null ? "none" : "(hidden)") + "]";
        }
    }

    /** activeAccount: the new account to sign in at once (invited); null when the request waits for the admin. */
    public record SignUpResult(AppUser activeAccount) {
        public boolean isWaitingForApproval() {
            return activeAccount == null;
        }
    }

    private final AppUserService users;
    private final SignUpSettings settings;
    private final SignUpGuard guard;
    private final InviteService invites;
    private final SecurityEvents securityEvents;

    public SignUpService(AppUserService users, SignUpSettings settings, SignUpGuard guard, InviteService invites,
                         SecurityEvents securityEvents) {
        this.users = users;
        this.settings = settings;
        this.guard = guard;
        this.invites = invites;
        this.securityEvents = securityEvents;
    }

    @Transactional
    public SignUpResult signUp(SignUpForm form, String address, Instant now) {
        // The first account must be the admin, otherwise the owner could never finish the setup
        if (!users.isSetupDone()) throw new IllegalStateException(ADMIN_MISSING);
        Invite invite = inviteFor(form.inviteSecret(), now);
        guard.checkAddressAndHoneypot(address, form.honeypot(), now);
        if (!form.acceptedTerms()) throw new IllegalArgumentException(TERMS_NOT_ACCEPTED);
        NewVisitor visitor = users.checkNewVisitor(form.displayName(), form.email(), form.password());
        guard.checkPuzzleAndSpeed(form.puzzle(), form.puzzleAnswer(), now);
        guard.countSignUp(address, now);
        return invite == null ? askForApproval(visitor) : joinThroughInvite(visitor, invite, now);
    }

    /** For the invite page: when this link stops working; empty when it does not work (or sign-up is closed). */
    public Optional<Instant> inviteExpiry(String inviteSecret, Instant now) {
        if (settings.mode() == SignUpMode.CLOSED) return Optional.empty();
        return invites.findOpen(inviteSecret, now).map(Invite::getExpiresAt);
    }

    /** The open invite of this secret; null when none was given and the mode lets everybody ask for an account. */
    private Invite inviteFor(String inviteSecret, Instant now) {
        SignUpMode mode = settings.mode();
        if (mode == SignUpMode.CLOSED) throw new SignUpClosedException(SIGN_UP_CLOSED);
        if (inviteSecret == null || inviteSecret.isBlank()) {
            if (!mode.isOpenToEveryone()) throw new SignUpClosedException(INVITE_NEEDED);
            return null;
        }
        return invites.findOpen(inviteSecret, now).orElseThrow(() -> new IllegalStateException(INVITE_NOT_VALID));
    }

    /** A request for the admin; a known e-mail changes nothing, and the answer is the same (see the class comment). */
    private SignUpResult askForApproval(NewVisitor visitor) {
        users.signUpVisitor(visitor, AccountStatus.PENDING)
                .ifPresent(account -> securityEvents.record(SecurityEventType.SIGN_UP, account.getId(),
                        "Signed up: waiting for the admin's approval"));
        return new SignUpResult(null);
    }

    private SignUpResult joinThroughInvite(NewVisitor visitor, Invite invite, Instant now) {
        AppUser account = users.signUpVisitor(visitor, AccountStatus.ACTIVE)
                .orElseThrow(() -> new IllegalStateException(EMAIL_TAKEN_WITH_INVITE));
        invites.claim(invite, account.getId(), now);
        securityEvents.record(SecurityEventType.SIGN_UP, account.getId(), "Signed up through an invite link");
        return new SignUpResult(account);
    }
}
