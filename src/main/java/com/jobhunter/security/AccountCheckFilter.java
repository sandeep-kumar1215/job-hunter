package com.jobhunter.security;

import java.io.IOException;
import java.util.Optional;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

/**
 * Makes the admin's changes count at once. A login session remembers the role it started with, so without this
 * check a disabled user (or a demoted admin) would keep his old rights until the session ends.
 * On every API call and every page of a logged-in user the account is read again; if it is disabled, its role
 * changed, its password changed after this login began (another device, or the admin's reset), or a password
 * login's account now signs in with Google only, the session is ended and the request continues as "not logged in"
 * (an API call gets 401, a page sends the browser to /login).
 * Static files (app.css, logo.svg) are not checked, so they stay fast.
 */
public class AccountCheckFilter extends OncePerRequestFilter {

    private final AppUserService users;

    public AccountCheckFilter(AppUserService users) {
        this.users = users;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // The same matcher as the URL rules in SecurityConfig. A plain text check of the address would miss
        // spellings that Spring still sends to the API, such as /%61pi/admin/users ("%61" is an encoded "a").
        if (SecurityConfig.API_REQUESTS.matches(request)) return false;
        return isStaticFile(request);
    }

    /**
     * A file such as /css/app.css or /favicon.svg: its name has a dot. Pages (/jobs, /jobs/42, /admin/users) have
     * none. (Spring Security's firewall refuses an encoded dot or a ";" in the address, so a page cannot pass as a file.)
     */
    private static boolean isStaticFile(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.substring(path.lastIndexOf('/') + 1).contains(".");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AppUserPrincipal principal
                && !isStillValid(request, principal, authentication)) {
            SecurityContextHolder.clearContext();
            HttpSession session = request.getSession(false);
            if (session != null) session.invalidate();
        }
        chain.doFilter(request, response);
    }

    private boolean isStillValid(HttpServletRequest request, AppUserPrincipal principal, Authentication authentication) {
        // One lookup per request, shared with PasswordChangeFilter (SignedInAccount)
        Optional<AppUser> found = SignedInAccount.of(request, users, principal.appUserId());
        if (found.isEmpty() || !found.get().isEnabled()) return false;
        AppUser account = found.get();
        // The password changed after this login began: only the browser that changed it was signed in again
        if (principal.passwordVersion() != account.getPasswordVersion()) return false;
        // A password login (AppUserDetails) whose account now signs in with Google only: Google proved that the
        // e-mail belongs to somebody else than the person who set the password (see AppUserService.linkGoogle)
        if (principal instanceof AppUserDetails && isGoogleOnly(account)) return false;
        return hasRole(authentication, account.getRole());
    }

    private static boolean isGoogleOnly(AppUser account) {
        return account.getGoogleSubject() != null && account.getPasswordHash() == null;
    }

    private static boolean hasRole(Authentication authentication, UserRole role) {
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            if (role.authority().equals(authority.getAuthority())) return true;
        }
        return false;
    }
}
