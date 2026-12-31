package com.jobhunter.security;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.security.protection.PasswordPolicy;
import com.jobhunter.security.protection.PasswordRecheck;
import com.jobhunter.security.protection.SignUpClosedException;
import com.jobhunter.security.protection.SignUpMode;
import com.jobhunter.security.protection.SignUpService;
import com.jobhunter.security.protection.SignUpSettings;

/**
 * The rules for accounts: the first start's admin setup, visitor sign-up, "Continue with Google",
 * My account (a user's own name, e-mail and password), and the admin's changes to other accounts
 * (role, enabled, password reset).
 * Problems are reported as IllegalArgumentException (bad input, HTTP 400) or IllegalStateException
 * (not allowed right now, HTTP 409); this class never deals with HTTP itself.
 */
@Service
public class AppUserService {

    static final int MAX_USERNAME_LENGTH = 40;
    static final int MAX_DISPLAY_NAME_LENGTH = 80;
    static final int MAX_EMAIL_LENGTH = 200;
    /** Room left for a number when a Google user's name is already taken ("priya" -> "priya2"). */
    private static final int USERNAME_NUMBER_ROOM = 4;
    private static final Pattern USERNAME = Pattern.compile("[a-z0-9._-]{3,40}");
    private static final Pattern NOT_ALLOWED_IN_USERNAME = Pattern.compile("[^a-z0-9._-]");
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");
    /**
     * Temporary passwords from the admin's reset, e.g. "kq7v-m2xc-9hpz-r4tb": 16 characters picked at random from 31
     * that cannot be mixed up when read out (no i, l, o, 0, 1), which is about 79 bits, in groups of 4.
     */
    private static final String TEMPORARY_PASSWORD_LETTERS = "abcdefghjkmnpqrstuvwxyz23456789";
    private static final int TEMPORARY_PASSWORD_LENGTH = 16;
    private static final int TEMPORARY_PASSWORD_GROUP = 4;

    /** What the sign-up form gives, checked and cleaned by checkNewVisitor. */
    public record NewVisitor(String displayName, String email, String password) {
        @Override
        public String toString() {   // debug logs print records: never the password
            return "NewVisitor[displayName=" + displayName + ", email=" + email + ", password=" + AuthController.HIDDEN + "]";
        }
    }

    private final AppUserRepository repo;
    private final PasswordEncoder passwordEncoder;
    private final PasswordRecheck passwordRecheck;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transaction;
    private final SignUpSettings signUpSettings;
    /** Lets only one first-start setup run at a time (see createFirstAdmin). */
    private final Object firstAdminLock = new Object();
    private final SecureRandom random = new SecureRandom();

    // Accounts are disabled, never deleted: once one exists the app never goes back to "no accounts".
    // Remembering that answer saves a database query on every page request.
    private volatile boolean setupDone;

    public AppUserService(AppUserRepository repo, PasswordEncoder passwordEncoder, PasswordRecheck passwordRecheck,
                          ApplicationEventPublisher events, PlatformTransactionManager transactionManager,
                          SignUpSettings signUpSettings) {
        this.repo = repo;
        this.passwordEncoder = passwordEncoder;
        this.passwordRecheck = passwordRecheck;
        this.events = events;
        this.transaction = new TransactionTemplate(transactionManager);
        this.signUpSettings = signUpSettings;
    }

    /** False only on the very first start, before the admin account was created on the setup page. */
    public boolean isSetupDone() {
        if (!setupDone) setupDone = repo.count() > 0;
        return setupDone;
    }

    /**
     * Creates the ADMIN on the first start (setup page). Allowed only while no account exists at all.
     * Two setup requests at the same moment (a double click, or somebody racing the owner) must not both pass the
     * "no account yet" check. So one request at a time gets in, and it keeps the lock until its transaction has
     * committed: the next request then sees the admin and is refused. (A lock in memory is enough while the app
     * runs as one instance; several instances would need a database lock.)
     */
    public AppUser createFirstAdmin(String username, String displayName, String password) {
        synchronized (firstAdminLock) {
            return transaction.execute(status -> saveFirstAdmin(username, displayName, password));
        }
    }

    private AppUser saveFirstAdmin(String username, String displayName, String password) {
        if (repo.count() > 0) throw new IllegalStateException("The admin account already exists: log in instead");
        AppUser admin = newAccount(username, displayName, null, password, UserRole.ADMIN);
        repo.saveAndFlush(admin);
        // Other parts of the app now move the old single-user data (job statuses, skills, contacts, ...) to the admin
        events.publishEvent(new FirstAdminCreatedEvent(admin.getId()));
        return admin;
    }

    /**
     * An ACTIVE VISITOR with a chosen username and an optional e-mail, for tests and tools. The sign-up page
     * goes through SignUpService (approval, invites, bot checks), which uses checkNewVisitor and signUpVisitor.
     */
    @Transactional
    public AppUser registerVisitor(String username, String displayName, String email, String password) {
        // The first account must be the admin, otherwise the owner could never finish the setup
        if (repo.count() == 0) throw new IllegalStateException(SignUpService.ADMIN_MISSING);
        return repo.save(newAccount(username, displayName, email, password, UserRole.VISITOR));
    }

    /**
     * Checks the sign-up form's fields: a name, an e-mail address (it is used to sign in and names the account)
     * and the password rules (PasswordPolicy). Throws with a clear message; returns the cleaned values.
     */
    public NewVisitor checkNewVisitor(String displayName, String email, String password) {
        String name = displayName == null ? "" : displayName.trim();
        if (name.isEmpty()) throw new IllegalArgumentException("Type your full name");
        String cleanName = cleanDisplayName(name, name);
        String cleanEmail = checkSignUpEmail(email);
        checkPassword(password);
        return new NewVisitor(cleanName, cleanEmail, password);
    }

    /**
     * Sign-up: a new VISITOR, PENDING until the admin approves it or ACTIVE through an invite. The username is made
     * from the e-mail ("priya.sharma", or "priya.sharma2" when taken).
     * Empty when the e-mail already has an account: nothing changes, and the caller answers as for a new account,
     * so the sign-up form never tells who is registered. The password is hashed in both cases, so both answers
     * also take the same time (BCrypt is the slow part).
     */
    @Transactional
    public Optional<AppUser> signUpVisitor(NewVisitor visitor, AccountStatus status) {
        String passwordHash = passwordEncoder.encode(visitor.password());
        if (repo.findByEmailIgnoreCase(visitor.email()).isPresent()) return Optional.empty();
        AppUser user = new AppUser();
        user.setUsername(freeUsernameFrom(visitor.email()));
        user.setDisplayName(visitor.displayName());
        user.setEmail(visitor.email());
        user.setPasswordHash(passwordHash);
        user.setRole(UserRole.VISITOR);
        user.setStatus(status);
        user.setCreatedAt(Instant.now());
        return Optional.of(repo.save(user));
    }

    /**
     * "Continue with Google": finds the account by Google's id, else links the account with the same e-mail
     * (only when Google says the e-mail is verified, so nobody can take over an account with a fake address,
     * and never through an e-mail typed in My account, see dropUnprovenEmail), else creates a VISITOR named after
     * the e-mail, if the admin's sign-up mode allows new accounts (see saveNewGoogleVisitor).
     */
    @Transactional
    public AppUser signInWithGoogle(String googleSubject, String email, boolean emailVerified, String fullName) {
        Optional<AppUser> known = repo.findByGoogleSubject(googleSubject);
        if (known.isPresent()) return known.get();
        if (repo.count() == 0) throw new IllegalStateException("The admin account does not exist yet: open /setup first");

        String verifiedEmail = emailVerified && email != null ? email.trim().toLowerCase(Locale.ROOT) : null;
        if (verifiedEmail != null) {
            Optional<AppUser> sameEmail = repo.findByEmailIgnoreCase(verifiedEmail);
            if (sameEmail.isPresent()) {
                AppUser holder = sameEmail.get();
                if (!holder.isEmailChangedByHand()) return linkGoogle(holder, googleSubject);
                dropUnprovenEmail(holder);
            }
        }
        return saveNewGoogleVisitor(googleSubject, verifiedEmail, fullName);
    }

    /** The first admin (lowest id): owner of data that background jobs create. Null only before the first setup. */
    public AppUser admin() {
        return repo.findFirstByRoleOrderByIdAsc(UserRole.ADMIN).orElse(null);
    }

    public Optional<AppUser> findById(Long id) {
        return id == null ? Optional.empty() : repo.findById(id);
    }

    public List<AppUser> listUsers() {
        return repo.findAllByOrderByIdAsc();
    }

    /**
     * The admin changes another account's role and/or enabled flag (null = keep).
     * An admin cannot demote or disable himself, and at least one enabled admin always remains.
     */
    @Transactional
    public AppUser updateUser(Long actingAdminId, Long userId, UserRole newRole, Boolean newEnabled) {
        AppUser user = existingUser(userId);
        boolean demoting = user.isAdmin() && newRole != null && newRole != UserRole.ADMIN;
        boolean disabling = user.isEnabled() && Boolean.FALSE.equals(newEnabled);

        if (user.getId().equals(actingAdminId) && demoting) {
            throw new IllegalArgumentException("You cannot remove your own admin rights: ask another admin");
        }
        if (user.getId().equals(actingAdminId) && disabling) {
            throw new IllegalArgumentException("You cannot disable your own account");
        }
        boolean losesAnEnabledAdmin = user.isAdmin() && user.isEnabled() && (demoting || disabling);
        if (losesAnEnabledAdmin && repo.countByRoleAndEnabledTrue(UserRole.ADMIN) <= 1) {
            throw new IllegalArgumentException("At least one enabled admin must remain");
        }
        if (newRole != null) user.setRole(newRole);
        if (newEnabled != null) user.setEnabled(newEnabled);
        return user;
    }

    @Transactional
    public void recordLogin(Long userId) {
        findById(userId).ifPresent(user -> user.setLastLoginAt(Instant.now()));
    }

    /** For PasswordChangeFilter: true while an admin's reset waits for the user's own new password. */
    public boolean mustChangePassword(Long userId) {
        return findById(userId).map(AppUser::mustChangePassword).orElse(false);
    }

    // ------------------------------------------------------------------ My account

    /** My account: a new display name (empty = the username) and e-mail (empty = no e-mail). */
    @Transactional
    public AppUser updateOwnAccount(Long userId, String displayName, String email) {
        AppUser user = existingUser(userId);
        String cleanEmail = checkEmail(email);
        user.setDisplayName(cleanDisplayName(displayName, user.getUsername()));
        if (!Objects.equals(cleanEmail, user.getEmail())) changeEmail(user, cleanEmail);
        return user;
    }

    /**
     * My account: a new password. The current password is asked, so somebody at a computer that was left signed in
     * cannot lock the owner out; an account without one (made through "Continue with Google") sets its first here.
     * After the admin's reset, the "current" password is the temporary one, and this ends the reset.
     * The account's logins on other devices end (passwordVersion), and so do their "Keep me signed in" cookies,
     * which contain a hash of the old password.
     * The current password is checked before the change's own transaction: guessing it is limited and every wrong
     * one is recorded (PasswordRecheck), and a guess that waits for its answer holds no database connection.
     */
    public AppUser changeOwnPassword(Long userId, String currentPassword, String newPassword) {
        AppUser current = existingUser(userId);
        if (current.hasPassword()) checkCurrentPassword(current, currentPassword);
        return transaction.execute(status -> saveNewPassword(userId, newPassword));
    }

    private AppUser saveNewPassword(Long userId, String newPassword) {
        AppUser user = existingUser(userId);
        checkPassword(newPassword);
        if (user.hasPassword() && passwordEncoder.matches(newPassword, user.getPasswordHash())) {
            throw new IllegalArgumentException("Choose a new password that is different from the current one");
        }
        replacePassword(user, passwordEncoder.encode(newPassword));
        user.setMustChangePassword(false);
        return user;
    }

    // ------------------------------------------------------------------ the admin's password reset

    /**
     * Admin -> Users -> Reset password, for a user who forgot his password. The app sends no e-mails, so the admin
     * passes the temporary password on himself. Only its BCrypt hash is stored, so nobody can show it again later.
     * The user is signed out everywhere and must choose his own password right after his next login
     * (PasswordChangeFilter). An admin changes his own password in My account, which asks for the current one.
     */
    @Transactional
    public String resetPassword(Long actingAdminId, Long userId) {
        AppUser user = existingUser(userId);
        if (user.getId().equals(actingAdminId)) {
            throw new IllegalArgumentException("You cannot reset your own password here: change it in My account");
        }
        String temporaryPassword = newTemporaryPassword();
        // The same rules as for every password (PasswordPolicy); 16 random letters pass them, so this hardly ever repeats
        while (PasswordPolicy.problemWith(temporaryPassword) != null) temporaryPassword = newTemporaryPassword();
        replacePassword(user, passwordEncoder.encode(temporaryPassword));
        user.setMustChangePassword(true);
        return temporaryPassword;
    }

    /** "kq7v-m2xc-9hpz-r4tb" (see TEMPORARY_PASSWORD_LETTERS). */
    String newTemporaryPassword() {
        StringBuilder password = new StringBuilder();
        for (int position = 0; position < TEMPORARY_PASSWORD_LENGTH; position++) {
            if (position > 0 && position % TEMPORARY_PASSWORD_GROUP == 0) password.append('-');
            password.append(TEMPORARY_PASSWORD_LETTERS.charAt(random.nextInt(TEMPORARY_PASSWORD_LETTERS.length())));
        }
        return password.toString();
    }

    // ------------------------------------------------------------------ password and e-mail helpers

    private AppUser existingUser(Long userId) {
        return repo.findById(userId).orElseThrow(() -> new NoSuchElementException("No user with id " + userId));
    }

    /** Guessing it is limited like at the login form, with the same counts (PasswordRecheck). */
    private void checkCurrentPassword(AppUser user, String currentPassword) {
        if (currentPassword == null || currentPassword.isEmpty()) {
            throw new IllegalArgumentException("Type your current password");
        }
        if (!passwordRecheck.matches(user, currentPassword)) {
            throw new IllegalArgumentException("Your current password is not correct");
        }
    }

    /**
     * Every password change goes through here, also the Google link that removes a password (newHash null).
     * The higher version ends every login that started before the change (AccountCheckFilter).
     */
    private void replacePassword(AppUser user, String newHash) {
        user.setPasswordHash(newHash);
        user.setPasswordVersion(user.getPasswordVersion() + 1);
    }

    /**
     * An e-mail typed in My account is stored, but nobody has checked that it belongs to this person. So it is
     * marked "changed by hand", and Google never links an account through it: otherwise a typo, or somebody typing
     * another person's address, would let that person's "Continue with Google" land in this account (with its data
     * and its role), or block that person (e-mails are unique). See dropUnprovenEmail.
     */
    private void changeEmail(AppUser user, String newEmail) {
        if (newEmail != null && repo.findByEmailIgnoreCase(newEmail).isPresent()) {
            throw new IllegalArgumentException("Another account already uses this e-mail");
        }
        user.setEmail(newEmail);
        user.setEmailChangedByHand(newEmail != null);
    }

    // ------------------------------------------------------------------ checks shared by setup and sign-up

    private AppUser newAccount(String username, String displayName, String email, String password, UserRole role) {
        String cleanUsername = checkUsername(username);
        String cleanEmail = checkEmail(email);
        checkPassword(password);
        if (repo.existsByUsername(cleanUsername)) {
            throw new IllegalArgumentException("The username \"" + cleanUsername + "\" is taken: choose another one");
        }
        if (cleanEmail != null && repo.findByEmailIgnoreCase(cleanEmail).isPresent()) {
            throw new IllegalArgumentException("An account with this e-mail already exists: log in instead");
        }
        AppUser user = new AppUser();
        user.setUsername(cleanUsername);
        user.setDisplayName(cleanDisplayName(displayName, cleanUsername));
        user.setEmail(cleanEmail);
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setRole(role);
        user.setCreatedAt(Instant.now());
        return user;
    }

    static String checkUsername(String username) {
        String clean = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        if (!USERNAME.matcher(clean).matches()) {
            throw new IllegalArgumentException("Username must be 3-40 characters: letters, digits, dot (.), dash (-) or underscore (_)");
        }
        return clean;
    }

    /** Null when no e-mail was given (it is optional). */
    static String checkEmail(String email) {
        if (email == null || email.isBlank()) return null;
        String clean = email.trim().toLowerCase(Locale.ROOT);
        if (clean.length() > MAX_EMAIL_LENGTH || !EMAIL.matcher(clean).matches()) {
            throw new IllegalArgumentException("Enter a valid e-mail address, or leave it empty");
        }
        return clean;
    }

    /** The sign-up form's e-mail: required, because the person signs in with it. */
    static String checkSignUpEmail(String email) {
        if (email == null || email.isBlank()) throw new IllegalArgumentException("Type your e-mail address: you sign in with it");
        String clean = email.trim().toLowerCase(Locale.ROOT);
        if (clean.length() > MAX_EMAIL_LENGTH || !EMAIL.matcher(clean).matches()) {
            throw new IllegalArgumentException("Enter a valid e-mail address, for example priya@example.com");
        }
        return clean;
    }

    /** The password rules live in one place, PasswordPolicy: at least 12 characters, at most 72 bytes, not common. */
    static void checkPassword(String password) {
        PasswordPolicy.check(password);
    }

    static String cleanDisplayName(String displayName, String fallback) {
        String clean = displayName == null ? "" : displayName.trim();
        if (clean.isEmpty()) return fallback;
        if (clean.length() > MAX_DISPLAY_NAME_LENGTH) {
            throw new IllegalArgumentException("Display name must be at most " + MAX_DISPLAY_NAME_LENGTH + " characters");
        }
        return clean;
    }

    // ------------------------------------------------------------------ Google helpers

    /**
     * Links Google to the account with the same e-mail. Nobody checked the e-mail typed at sign-up, but Google has
     * just proved who owns it. So the account's password is dropped: otherwise somebody could sign up with your
     * e-mail first, wait until you "Continue with Google", and then read your data with his own password
     * ("pre-account takeover"). His open password logins end too (AccountCheckFilter); from now on the account
     * signs in with Google.
     */
    private AppUser linkGoogle(AppUser user, String googleSubject) {
        if (user.getGoogleSubject() != null) {
            throw new IllegalStateException("This e-mail already belongs to an account linked to another Google account");
        }
        user.setGoogleSubject(googleSubject);
        replacePassword(user, null);
        return user;
    }

    /**
     * Google has just proved that this e-mail belongs to the person signing in, but another account typed it in
     * My account (a typo, or somebody else's address): the proof beats the claim. That account keeps working with
     * its password, only without the e-mail, and the Google user gets a new account of his own with it.
     * Flushed at once: the new account's INSERT, with the same unique e-mail, would otherwise reach the database
     * before this UPDATE.
     */
    private void dropUnprovenEmail(AppUser holder) {
        holder.setEmail(null);
        holder.setEmailChangedByHand(false);
        repo.saveAndFlush(holder);
    }

    /**
     * A new account through Google follows the admin's sign-up mode like the sign-up form: none when CLOSED or
     * INVITE_ONLY (an invite works through the sign-up form only), ACTIVE at once in OPEN_WITH_EMAIL when Google
     * has proven the e-mail, otherwise PENDING until the admin approves it.
     */
    private AppUser saveNewGoogleVisitor(String googleSubject, String verifiedEmail, String fullName) {
        SignUpMode mode = signUpSettings.mode();
        if (mode == SignUpMode.CLOSED) throw new SignUpClosedException(SignUpService.SIGN_UP_CLOSED);
        if (!mode.isOpenToEveryone()) throw new SignUpClosedException(SignUpService.INVITE_NEEDED);
        boolean emailProven = mode == SignUpMode.OPEN_WITH_EMAIL && verifiedEmail != null;
        AppUser user = new AppUser();
        user.setUsername(freeUsernameFrom(verifiedEmail));
        user.setDisplayName(cleanDisplayName(fullName, user.getUsername()));
        user.setEmail(verifiedEmail);
        user.setGoogleSubject(googleSubject);
        user.setRole(UserRole.VISITOR);
        user.setStatus(emailProven ? AccountStatus.ACTIVE : AccountStatus.PENDING);
        user.setCreatedAt(Instant.now());
        return repo.save(user);
    }

    /** Turns "Priya.Sharma+jobs@gmail.com" into a free username such as "priya.sharma" (or "priya.sharma2"). */
    String freeUsernameFrom(String email) {
        String localPart = email == null ? "" : email.split("@", 2)[0].split("\\+", 2)[0];
        String base = NOT_ALLOWED_IN_USERNAME.matcher(localPart.toLowerCase(Locale.ROOT)).replaceAll("");
        if (base.length() < 3) base = "user" + base;
        base = base.substring(0, Math.min(base.length(), MAX_USERNAME_LENGTH - USERNAME_NUMBER_ROOM));
        String candidate = base;
        for (int number = 2; repo.existsByUsername(candidate); number++) {
            candidate = base + number;
        }
        return candidate;
    }
}
