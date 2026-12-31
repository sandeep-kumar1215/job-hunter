package com.jobhunter.security;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

import java.io.IOException;

import org.springframework.http.HttpMethod;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * After the admin reset a password, the user must choose his own new one before he can do anything else:
 * the temporary password was shown to the admin and maybe sent through a chat, so it must not stay in use.
 * Until then the dashboard sends him to /change-password, and API calls answer 403 with a message that says so;
 * only the calls of the change-password page itself are let through.
 * It reads the account (not the login), so it works for every way of signing in: password, "Keep me signed in"
 * and Google. Part of the security filter chain (see SecurityConfig).
 */
public class PasswordChangeFilter extends OncePerRequestFilter {

    static final String CHANGE_PASSWORD_PAGE = "/change-password";

    /**
     * The app's pages (web/pages): they would only show errors, so they send the user to the change-password page
     * instead. The public pages (Privacy, Terms, Help) stay readable.
     */
    private static final RequestMatcher DASHBOARD = new OrRequestMatcher(pathPattern("/"), pathPattern("/index.html"),
            pathPattern("/home"), pathPattern("/jobs"), pathPattern("/jobs/**"), pathPattern("/saved"),
            pathPattern("/applications"), pathPattern("/companies"), pathPattern("/hr-directory"),
            pathPattern("/contacts"), pathPattern("/profile"), pathPattern("/account"), pathPattern("/account/**"),
            pathPattern("/admin"), pathPattern("/admin/**"));
    /**
     * What the change-password page calls; everything else waits for the new password. The admin's contact details
     * for its footer are public anyway (web/SiteContactController), so they give away nothing.
     */
    private static final RequestMatcher STILL_ALLOWED = new OrRequestMatcher(
            pathPattern(HttpMethod.GET, "/api/me"),
            pathPattern(HttpMethod.GET, "/api/account"),
            pathPattern(HttpMethod.POST, "/api/account/password"),
            pathPattern(HttpMethod.GET, "/api/site/contact"));

    private final AppUserService users;

    public PasswordChangeFilter(AppUserService users) {
        this.users = users;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // Only the dashboard and the API: static files and the account pages need no database query
        return !DASHBOARD.matches(request) && !SecurityConfig.API_REQUESTS.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (STILL_ALLOWED.matches(request) || !mustChangePassword(request)) {
            chain.doFilter(request, response);
        } else if (SecurityConfig.API_REQUESTS.matches(request)) {
            JsonSecurityErrors.write(response, HttpServletResponse.SC_FORBIDDEN, JsonSecurityErrors.CHOOSE_NEW_PASSWORD);
        } else {
            response.sendRedirect(request.getContextPath() + CHANGE_PASSWORD_PAGE);
        }
    }

    /** True when somebody is signed in and his account waits for a new password. */
    private boolean mustChangePassword(HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof AppUserPrincipal principal)) {
            return false;
        }
        // The account AccountCheckFilter has already read for this request, if any (SignedInAccount)
        return SignedInAccount.of(request, users, principal.appUserId()).map(AppUser::mustChangePassword).orElse(false);
    }
}
