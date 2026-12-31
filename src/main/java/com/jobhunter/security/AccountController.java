package com.jobhunter.security;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.security.sessions.SecurityEventType;
import com.jobhunter.security.sessions.SecurityEvents;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * My account: the logged-in user's own details and password. Always his own account, also while the admin uses
 * "View as" (there is no ?userId= here). The rules live in AppUserService; any logged-in user may call these
 * (SecurityConfig), and the change-password page may call them even while a reset waits (PasswordChangeFilter).
 */
@RestController
@RequestMapping("/api/account")
public class AccountController {

    /** What the account page shows. No password hash, of course: only whether there is a password. */
    public record AccountView(Long id, String username, String displayName, String email, String role,
                              boolean googleLinked, boolean hasPassword, boolean mustChangePassword) {
        static AccountView of(AppUser user) {
            return new AccountView(user.getId(), user.getUsername(), user.getDisplayName(), user.getEmail(),
                    user.getRole().name(), user.getGoogleSubject() != null, user.hasPassword(),
                    user.mustChangePassword());
        }
    }

    /** An empty display name means the username; an empty e-mail removes it. */
    public record AccountChange(String displayName, String email) {}

    /** currentPassword may be empty for an account without a password yet (made through Google). */
    public record PasswordChange(String currentPassword, String newPassword) {
        // Like the sign-up request: the toString() that debug logging prints never shows a password
        @Override
        public String toString() {
            return "PasswordChange[currentPassword=" + AuthController.HIDDEN + ", newPassword=" + AuthController.HIDDEN + "]";
        }
    }

    private final AppUserService users;
    private final CurrentUser currentUser;
    private final SessionLogin sessionLogin;
    private final SecurityEvents securityEvents;

    public AccountController(AppUserService users, CurrentUser currentUser, SessionLogin sessionLogin,
                             SecurityEvents securityEvents) {
        this.users = users;
        this.currentUser = currentUser;
        this.sessionLogin = sessionLogin;
        this.securityEvents = securityEvents;
    }

    @GetMapping
    public AccountView account() {
        return AccountView.of(currentUser.user());
    }

    @PutMapping
    public AccountView update(@RequestBody AccountChange change) {
        return AccountView.of(users.updateOwnAccount(currentUser.id(), change.displayName(), change.email()));
    }

    /** The other devices are signed out; this browser stays signed in with the new password (SessionLogin.renewLogin). */
    @PostMapping("/password")
    public AccountView changePassword(@RequestBody PasswordChange change, HttpServletRequest request,
                                      HttpServletResponse response) {
        AppUser user = users.changeOwnPassword(currentUser.id(), change.currentPassword(), change.newPassword());
        sessionLogin.renewLogin(user, request, response);
        securityEvents.record(SecurityEventType.PASSWORD_CHANGED, user.getId(), "Changed in My account; other devices signed out");
        return AccountView.of(user);
    }
}
