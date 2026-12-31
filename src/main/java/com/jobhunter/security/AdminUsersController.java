package com.jobhunter.security;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.search.PageResult;
import com.jobhunter.security.sessions.SecurityEventType;
import com.jobhunter.security.sessions.SecurityEvents;

/**
 * The admin's list of accounts: see everybody (one page at a time), change a role, disable or enable an account,
 * and reset a forgotten password.
 * Only admins get here: SecurityConfig limits /api/admin/** to the ADMIN role.
 */
@RestController
@RequestMapping("/api/admin/users")
public class AdminUsersController {

    /**
     * status: PENDING (a sign-up request, see AdminAccountsController), ACTIVE or DISABLED.
     * mustChangePassword: the admin reset the password and the user has not chosen his own one yet.
     */
    public record UserView(Long id, String username, String displayName, String email, String role, boolean enabled,
                           String status, boolean google, boolean mustChangePassword, Instant createdAt,
                           Instant lastLoginAt) {
        static UserView of(AppUser user) {
            return new UserView(user.getId(), user.getUsername(), user.getDisplayName(), user.getEmail(),
                    user.getRole().name(), user.isEnabled(), user.getStatus().name(), user.getGoogleSubject() != null,
                    user.mustChangePassword(), user.getCreatedAt(), user.getLastLoginAt());
        }
    }

    /** Both fields are optional: null keeps the current value. */
    public record UserChange(String role, Boolean enabled) {}

    /** The answer to a reset: the only time anybody sees this temporary password. */
    public record PasswordReset(Long userId, String temporaryPassword) {
        // Spring MVC's debug logging prints answers with toString(): the password never ends up in a log file
        @Override
        public String toString() {
            return "PasswordReset[userId=" + userId + ", temporaryPassword=" + AuthController.HIDDEN + "]";
        }
    }

    private final AppUserService users;
    private final CurrentUser currentUser;
    private final SecurityEvents securityEvents;

    public AdminUsersController(AppUserService users, CurrentUser currentUser, SecurityEvents securityEvents) {
        this.users = users;
        this.currentUser = currentUser;
        this.securityEvents = securityEvents;
    }

    /** One page of the accounts, the newest first: the people who just signed up are the ones the admin looks for. */
    @GetMapping
    public PageResult<UserView> list(@RequestParam(defaultValue = "0") int page,
                                     @RequestParam(defaultValue = "" + PageResult.DEFAULT_SIZE) int size) {
        List<AppUser> newestFirst = new ArrayList<>(users.listUsers());   // listUsers(): oldest first
        Collections.reverse(newestFirst);
        return PageResult.ofList(newestFirst, page, size).map(UserView::of);
    }

    @PatchMapping("/{id}")
    public UserView update(@PathVariable Long id, @RequestBody UserChange change) {
        UserRole role = change.role() == null ? null : UserRole.parse(change.role());
        UserView updated = UserView.of(users.updateUser(currentUser.id(), id, role, change.enabled()));
        recordInSecurityLog(id, role, change.enabled());
        return updated;
    }

    /** Reset password (see AppUserService.resetPassword): the admin passes the temporary password on himself. */
    @PostMapping("/{id}/reset-password")
    public PasswordReset resetPassword(@PathVariable Long id) {
        PasswordReset reset = new PasswordReset(id, users.resetPassword(currentUser.id(), id));
        securityEvents.record(SecurityEventType.PASSWORD_RESET, id, "Temporary password made by the admin; signed out everywhere");
        return reset;
    }

    /** The admin's security log (Admin -> Security) notes who changed which account. */
    private void recordInSecurityLog(Long userId, UserRole role, Boolean enabled) {
        if (role != null) securityEvents.record(SecurityEventType.ROLE_CHANGED, userId, "Role set to " + role.name());
        if (Boolean.FALSE.equals(enabled)) securityEvents.record(SecurityEventType.ACCOUNT_DISABLED, userId, "Account disabled");
        if (Boolean.TRUE.equals(enabled)) securityEvents.record(SecurityEventType.ACCOUNT_ENABLED, userId, "Account enabled");
    }
}
