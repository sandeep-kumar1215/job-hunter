package com.jobhunter.security.sessions;

import java.io.IOException;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.web.filter.OncePerRequestFilter;

import com.jobhunter.security.AppUserPrincipal;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

/**
 * Keeps SignedInDevices up to date on every request of a signed-in user: a known session gets a new "last active"
 * time; a login it sees first (a "Keep me signed in" cookie that opened this session just now) is added with its
 * browser and address. Sign-ins through the login form, the 2-step code or the sign-up are listed when they complete
 * (SignInSteps, SessionLogin), before any further request. A session that was signed out from elsewhere
 * (Devices -> Sign out, Sign out everywhere, a copied "Keep me signed in" cookie) ends here, and the request goes on
 * as "not signed in" (401 for the API, the sign-in page for pages), like in AccountCheckFilter.
 * It works in memory only: no database query per request. Part of the security filter chain (see SecurityConfig).
 */
public class DeviceSessionFilter extends OncePerRequestFilter {

    private final SignedInDevices devices;

    public DeviceSessionFilter(SignedInDevices devices) {
        this.devices = devices;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        HttpSession session = request.getSession(false);
        if (session != null) followSession(request, session);
        chain.doFilter(request, response);
    }

    private void followSession(HttpServletRequest request, HttpSession session) {
        SessionInformation known = devices.getSessionInformation(session.getId());
        if (known != null && known.isExpired()) {
            devices.removeSessionInformation(session.getId());
            SecurityContextHolder.clearContext();
            session.invalidate();
            return;
        }
        AppUserPrincipal principal = signedInPrincipal();
        if (principal == null) return;
        if (known == null) {
            devices.registerSignIn(request, principal);
        } else if (isSameLogin(known, principal)) {
            known.refreshLastRequest();
        } else {
            // This session's login was renewed (a password change): same device, new login
            devices.registerRenewedLogin(request, principal);
        }
    }

    private static boolean isSameLogin(SessionInformation known, AppUserPrincipal principal) {
        return known.getPrincipal() instanceof AppUserPrincipal before
                && before.appUserId().equals(principal.appUserId())
                && before.passwordVersion() == principal.passwordVersion();
    }

    private static AppUserPrincipal signedInPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication instanceof AnonymousAuthenticationToken || !authentication.isAuthenticated()) {
            return null;
        }
        return authentication.getPrincipal() instanceof AppUserPrincipal principal ? principal : null;
    }
}
