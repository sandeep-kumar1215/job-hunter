package com.jobhunter.security;

import java.io.IOException;
import java.util.Set;

import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The first start: until the admin account exists, every page is sent to /setup.
 * Afterwards the setup page is closed and sends people to /login instead.
 * API calls are left to the normal URL rules (nobody can be logged in yet, so they get 401;
 * POST /api/setup itself is public). Part of the security filter chain (see SecurityConfig).
 */
public class FirstStartFilter extends OncePerRequestFilter {

    /**
     * What the setup page needs before any account exists, and the Privacy and Terms pages it links to (with the
     * stylesheet they share with every page, layout.html).
     */
    private static final Set<String> SETUP_FILES = Set.of("/setup", "/setup.html", "/auth.css", "/auth.js", "/theme.js", "/favicon.svg", "/error",
            "/privacy", "/terms", "/account.css");
    /** The stylesheets and icons of the Privacy and Terms pages (css/app.css, img/contact-icons.svg, ...). */
    private static final String[] SETUP_FOLDERS = {"/css/", "/img/"};

    private final AppUserService users;

    public FirstStartFilter(AppUserService users) {
        this.users = users;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        boolean isSetupPage = path.equals("/setup") || path.equals("/setup.html");

        if (users.isSetupDone()) {
            if (isSetupPage) {
                response.sendRedirect(request.getContextPath() + "/login");
                return;
            }
        } else if (!path.startsWith("/api/") && !isOpenBeforeSetup(path)) {
            response.sendRedirect(request.getContextPath() + "/setup");
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean isOpenBeforeSetup(String path) {
        if (SETUP_FILES.contains(path)) return true;
        for (String folder : SETUP_FOLDERS) {
            if (path.startsWith(folder)) return true;
        }
        return false;
    }
}
