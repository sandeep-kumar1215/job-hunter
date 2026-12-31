package com.jobhunter.security;

import java.time.Instant;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.security.protection.SignUpService;
import com.jobhunter.security.protection.SignUpService.SignUpForm;
import com.jobhunter.security.protection.SignUpService.SignUpResult;
import com.jobhunter.security.protection.SignUpSettings;
import com.jobhunter.util.RefusalLog;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Accounts API for the pages: who am I, sign up, first-start setup, and which login buttons to show.
 * The password login itself (POST /login) and logout (POST /logout) are handled by Spring Security.
 */
@RestController
public class AuthController {

    public record MeResponse(Long id, String username, String displayName, String email, String role, boolean google) {
        static MeResponse of(AppUser user) {
            return new MeResponse(user.getId(), user.getUsername(), user.getDisplayName(), user.getEmail(),
                    user.getRole().name(), user.getGoogleSubject() != null);
        }
    }

    // A record's toString() prints every field, and Spring MVC's debug logging prints request bodies with it:
    // these two hide the password, so it can never end up in a log file.

    /**
     * The sign-up form. The username is made from the e-mail. acceptedTerms: the tick for the Terms and Privacy notice
     * (missing = not ticked); website: the hidden honeypot field (empty for people); puzzle and puzzleAnswer: the bot
     * puzzle the page solved; invite: the secret of an invite link, if any.
     */
    public record RegisterRequest(String displayName, String email, String password, Boolean acceptedTerms,
                                  String website, String puzzle, String puzzleAnswer, String invite) {
        @Override
        public String toString() {
            return "RegisterRequest[displayName=" + displayName + ", email=" + email + ", password=" + HIDDEN
                    + ", acceptedTerms=" + acceptedTerms + ", invite=" + (invite == null ? "none" : HIDDEN) + "]";
        }
    }

    /** setupCode: the one-time code of an online server (SetupCode); not asked on a laptop. */
    public record SetupRequest(String username, String displayName, String password, String setupCode) {
        @Override
        public String toString() {
            return "SetupRequest[username=" + username + ", displayName=" + displayName + ", password=" + HIDDEN
                    + ", setupCode=" + HIDDEN + "]";
        }
    }

    /** Also used by AccountController and AdminUsersController for their requests and answers with a password. */
    static final String HIDDEN = "(hidden)";

    /**
     * The answer to a sign-up. status PENDING: the request waits for the admin (also when the e-mail was already
     * registered, see SignUpService); ACTIVE: invited, signed in at once, account set.
     */
    public record SignUpAnswer(String status, String message, MeResponse account) {}

    static final String REQUEST_SENT = "Thank you! Your request was sent to the admin. "
            + "You can sign in as soon as it is approved.";
    static final String WELCOME = "Welcome to Job Hunter! Your account is ready.";

    /** Which login buttons the pages show, and the sign-up mode (APPROVAL, OPEN_WITH_EMAIL, INVITE_ONLY, CLOSED). */
    public record AuthOptions(boolean google, String signUpMode, boolean setupCodeRequired) {}

    private final AppUserService users;
    private final CurrentUser currentUser;
    private final SessionLogin sessionLogin;
    private final GoogleUserService google;
    private final SignUpService signUps;
    private final SignUpSettings signUpSettings;
    private final SetupCode setupCode;

    public AuthController(AppUserService users, CurrentUser currentUser, SessionLogin sessionLogin, GoogleUserService google,
                          SignUpService signUps, SignUpSettings signUpSettings, SetupCode setupCode) {
        this.users = users;
        this.currentUser = currentUser;
        this.sessionLogin = sessionLogin;
        this.google = google;
        this.signUps = signUps;
        this.signUpSettings = signUpSettings;
        this.setupCode = setupCode;
    }

    @GetMapping("/api/me")
    public MeResponse me() {
        return MeResponse.of(currentUser.user());
    }

    /**
     * Sign-up (the rules are in SignUpService): a request that waits for the admin, or, through an invite link,
     * a VISITOR who is signed in straight away.
     */
    @PostMapping("/api/register")
    @ResponseStatus(HttpStatus.CREATED)
    public SignUpAnswer register(@RequestBody RegisterRequest body, HttpServletRequest request, HttpServletResponse response) {
        SignUpForm form = new SignUpForm(body.displayName(), body.email(), body.password(), Boolean.TRUE.equals(body.acceptedTerms()),
                body.website(), body.puzzle(), body.puzzleAnswer(), body.invite());
        SignUpResult result = signUps.signUp(form, request.getRemoteAddr(), Instant.now());
        if (result.isWaitingForApproval()) return new SignUpAnswer(AccountStatus.PENDING.name(), REQUEST_SENT, null);

        sessionLogin.logIn(result.activeAccount(), request, response);
        return new SignUpAnswer(AccountStatus.ACTIVE.name(), WELCOME, MeResponse.of(result.activeAccount()));
    }

    /** First start only: creates the ADMIN and logs him in. Refused (409) once any account exists. */
    @PostMapping("/api/setup")
    public ResponseEntity<?> setup(@RequestBody SetupRequest body, HttpServletRequest request, HttpServletResponse response) {
        // An online server: only the one who can read the server's log may create the admin (SetupCode)
        if (setupCode.required() && !setupCode.matches(body.setupCode())) {
            RefusalLog.write(request, HttpStatus.FORBIDDEN, "wrong setup code");
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", WRONG_SETUP_CODE));
        }
        AppUser admin = users.createFirstAdmin(body.username(), body.displayName(), body.password());
        setupCode.used();
        sessionLogin.logIn(admin, request, response);
        return ResponseEntity.status(HttpStatus.CREATED).body(MeResponse.of(admin));
    }

    /** What the setup page shows for a missing or wrong setup code. */
    static final String WRONG_SETUP_CODE = "The setup code is missing or wrong. It is in the server's log (the line"
            + " \"FIRST START\") and in setup-code.txt in the private folder.";

    /** Which login buttons the login page shows, and how the sign-up page behaves. Also sets the CSRF cookie. */
    @GetMapping("/api/auth/options")
    public AuthOptions options() {
        return new AuthOptions(google.isConfigured(), signUpSettings.mode().name(), setupCode.required());
    }
}
