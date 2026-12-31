package com.jobhunter.security;

import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Who is making the current request. Every per-user query asks this class for the user id,
 * so data ownership is decided in one place (URL rules live in SecurityConfig).
 */
@Component
public class CurrentUser {

    private final AppUserService users;

    public CurrentUser(AppUserService users) {
        this.users = users;
    }

    /** The logged-in user's id; HTTP 401 when nobody is logged in. */
    public Long id() {
        AppUserPrincipal principal = principalOrNull();
        if (principal == null) throw notLoggedIn();
        return principal.appUserId();
    }

    /** The logged-in user's account, fresh from the database. */
    public AppUser user() {
        return users.findById(id()).orElseThrow(CurrentUser::notLoggedIn);
    }

    public boolean isAdmin() {
        Authentication authentication = signedInAuthentication();
        if (authentication == null) throw notLoggedIn();
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            if (UserRole.ADMIN.authority().equals(authority.getAuthority())) return true;
        }
        return false;
    }

    /**
     * For code that also runs in background jobs without a request (refresh, mail check):
     * the logged-in user's id, otherwise the admin's id. Null only before the first setup created the admin.
     */
    public Long idOrAdmin() {
        AppUserPrincipal principal = principalOrNull();
        if (principal != null) return principal.appUserId();
        AppUser admin = users.admin();
        return admin == null ? null : admin.getId();
    }

    /**
     * Whose data a read request shows: an admin may pass ?userId= to view another user's data ("view as");
     * for a visitor the parameter is ignored and he always gets his own.
     */
    public Long viewUserId(Long requestedUserId) {
        if (requestedUserId != null && isAdmin()) return requestedUserId;
        return id();
    }

    private static AppUserPrincipal principalOrNull() {
        Authentication authentication = signedInAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AppUserPrincipal principal) {
            return principal;
        }
        return null;
    }

    /** The current login, or null for nobody / an anonymous visitor of the login page. */
    private static Authentication signedInAuthentication() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication instanceof AnonymousAuthenticationToken || !authentication.isAuthenticated()) {
            return null;
        }
        return authentication;
    }

    private static ResponseStatusException notLoggedIn() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please log in");
    }
}
