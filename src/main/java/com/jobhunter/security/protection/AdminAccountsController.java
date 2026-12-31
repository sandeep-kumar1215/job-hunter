package com.jobhunter.security.protection;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.CurrentUser;
import com.jobhunter.security.sessions.ClientInfo;
import com.jobhunter.security.sessions.SecurityEventType;
import com.jobhunter.security.sessions.SecurityEvents;

/**
 * Admin → Users: the sign-up requests (approve / turn down), and lock / unlock. The account list itself, roles
 * and password resets are in AdminUsersController. Only admins get here: SecurityConfig limits /api/admin/** to
 * the ADMIN role. The rules live in AccountApprovalService; errors: SecurityErrorHandler. Every change is written
 * to the admin's security log (Admin → Security), with the admin who made it.
 */
@RestController
@RequestMapping("/api/admin/users")
public class AdminAccountsController {

    /** pausedUntil: the end of a sign-in pause after too many wrong passwords; null when not paused. */
    public record AccountView(Long id, String username, String displayName, String email, String status,
                              Instant createdAt, Instant pausedUntil) {}

    private final AccountApprovalService accounts;
    private final LoginThrottle throttle;
    private final CurrentUser currentUser;
    private final SecurityEvents securityEvents;

    public AdminAccountsController(AccountApprovalService accounts, LoginThrottle throttle, CurrentUser currentUser,
                                   SecurityEvents securityEvents) {
        this.accounts = accounts;
        this.throttle = throttle;
        this.currentUser = currentUser;
        this.securityEvents = securityEvents;
    }

    @GetMapping("/pending")
    public List<AccountView> pending() {
        return views(accounts.pending());
    }

    @GetMapping("/paused")
    public List<AccountView> paused() {
        return views(accounts.paused(Instant.now()));
    }

    @PostMapping("/{id}/approve")
    public AccountView approve(@PathVariable Long id) {
        AccountView approved = view(accounts.approve(id));
        recordInSecurityLog(SecurityEventType.ACCOUNT_APPROVED, id, "Sign-up request approved");
        return approved;
    }

    @PostMapping("/{id}/reject")
    public AccountView reject(@PathVariable Long id) {
        AccountView turnedDown = view(accounts.reject(id));
        recordInSecurityLog(SecurityEventType.ACCOUNT_REJECTED, id, "Sign-up request turned down");
        return turnedDown;
    }

    @PostMapping("/{id}/lock")
    public AccountView lock(@PathVariable Long id) {
        AccountView locked = view(accounts.lock(currentUser.id(), id));
        recordInSecurityLog(SecurityEventType.ACCOUNT_DISABLED, id, "Account locked by the admin");
        return locked;
    }

    @PostMapping("/{id}/unlock")
    public AccountView unlock(@PathVariable Long id) {
        AccountView unlocked = view(accounts.unlock(currentUser.id(), id));
        recordInSecurityLog(SecurityEventType.ACCOUNT_ENABLED, id, "Account unlocked by the admin (any sign-in pause ended)");
        return unlocked;
    }

    /** The admin's security log (security/sessions/SecurityEvents): what happened to which account, by which admin. */
    private void recordInSecurityLog(SecurityEventType type, Long userId, String detail) {
        securityEvents.record(type, userId, currentUser.id(), detail, ClientInfo.current());
    }

    private List<AccountView> views(List<AppUser> users) {
        List<AccountView> views = new ArrayList<>();
        for (AppUser user : users) views.add(view(user));
        return views;
    }

    private AccountView view(AppUser user) {
        Instant pausedUntil = throttle.pausedUntil(user.getId(), Instant.now()).orElse(null);
        return new AccountView(user.getId(), user.getUsername(), user.getDisplayName(), user.getEmail(),
                user.getStatus().name(), user.getCreatedAt(), pausedUntil);
    }
}
