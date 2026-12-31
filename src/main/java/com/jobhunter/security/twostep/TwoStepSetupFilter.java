package com.jobhunter.security.twostep;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

import java.io.IOException;

import org.springframework.http.HttpMethod;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserPrincipal;
import com.jobhunter.security.AppUserService;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

/**
 * 2-step verification is required for the admin. A password or Google sign-in of an admin without it never gets
 * signed in before the setup (SignInSteps). Only the first start's setup signs the new admin in at once
 * (SessionLogin): that session is marked, and until the account has 2-step verification every page of the app sends
 * him to Account & security, and every API call answers 403, except what that page needs (like PasswordChangeFilter).
 * Sessions without the mark pay nothing: no database query.
 */
public class TwoStepSetupFilter extends OncePerRequestFilter {

    /** The session attribute of a signed-in admin who must set up 2-step verification first. */
    public static final String SETUP_REQUIRED = "jobhunter.twoStepSetupRequired";
    static final String SETUP_PAGE = "/account/security";
    static final String SET_UP_FIRST = "2-step verification is required for admins: set it up first at " + SETUP_PAGE;

    /** What Account & security calls; everything else waits for the setup. */
    private static final RequestMatcher STILL_ALLOWED = new OrRequestMatcher(
            pathPattern(HttpMethod.GET, "/api/me"),
            pathPattern(HttpMethod.GET, "/api/status"),
            pathPattern(HttpMethod.GET, "/api/account"),
            pathPattern(HttpMethod.POST, "/api/account/password"),
            pathPattern("/api/account/two-step"),
            pathPattern("/api/account/two-step/**"),
            pathPattern(HttpMethod.GET, "/api/account/devices"),
            pathPattern(HttpMethod.GET, "/api/account/sign-ins"),
            pathPattern(HttpMethod.GET, "/api/account/last-sign-in"));

    private final AppUserService users;
    /** The app's pages (SecurityConfig's page lists); they send the admin to the setup instead. */
    private final RequestMatcher pages;
    private final RequestMatcher api;

    public TwoStepSetupFilter(AppUserService users, RequestMatcher pages, RequestMatcher api) {
        this.users = users;
        this.pages = pages;
        this.api = api;
    }

    /** Marks this session when the account signed in is an admin without 2-step verification. */
    public static void requireSetupIfNeeded(AppUser user, HttpServletRequest request) {
        if (TwoStepService.mustSetUp(user)) request.getSession().setAttribute(SETUP_REQUIRED, Boolean.TRUE);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return session == null || session.getAttribute(SETUP_REQUIRED) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (STILL_ALLOWED.matches(request) || !mustSetUpNow(request)) {
            chain.doFilter(request, response);
        } else if (api.matches(request)) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json");
            response.setCharacterEncoding("UTF-8");
            response.getWriter().write("{\"error\":\"" + SET_UP_FIRST + "\"}");
        } else if (pages.matches(request)) {
            response.sendRedirect(request.getContextPath() + SETUP_PAGE);
        } else {
            chain.doFilter(request, response);
        }
    }

    /** True while the marked session's account still has no 2-step verification; the mark goes once it has. */
    private boolean mustSetUpNow(HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof AppUserPrincipal principal)) return false;
        AppUser user = users.findById(principal.appUserId()).orElse(null);
        if (user != null && TwoStepService.mustSetUp(user)) return true;
        request.getSession().removeAttribute(SETUP_REQUIRED);
        return false;
    }
}
