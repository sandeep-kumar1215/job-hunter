package com.jobhunter.security;

import java.util.List;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

/**
 * Spring Security's view of an AppUser for password logins and "Keep me signed in":
 * username, password hash, enabled flag and the role as an authority ("ROLE_ADMIN" / "ROLE_VISITOR"),
 * plus the password version at login time (see AppUserPrincipal) and whether the account still waits for the
 * admin's approval (then the login opens the "waiting for approval" page, see SecurityConfig.passwordLogins).
 * It extends Spring's own User, which already knows how to forget the hash after the login.
 */
public class AppUserDetails extends User implements AppUserPrincipal {

    private final Long appUserId;
    private final int passwordVersion;
    private final boolean waitingForApproval;

    public AppUserDetails(AppUser user) {
        super(user.getUsername(),
                // Google-only accounts have no password: an empty hash never matches, so a password login fails
                user.getPasswordHash() == null ? "" : user.getPasswordHash(),
                user.isEnabled(), true, true, true,
                List.of(new SimpleGrantedAuthority(user.getRole().authority())));
        this.appUserId = user.getId();
        this.passwordVersion = user.getPasswordVersion();
        this.waitingForApproval = user.getStatus() == AccountStatus.PENDING;
    }

    @Override
    public Long appUserId() {
        return appUserId;
    }

    @Override
    public int passwordVersion() {
        return passwordVersion;
    }

    public boolean isWaitingForApproval() {
        return waitingForApproval;
    }
}
