package com.jobhunter.security;

import java.io.IOException;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * What happens when a signed-in user may not open a job seeker's page (/home, /jobs, ...; see SecurityConfig).
 * The admin runs the platform and does not apply, so he is sent to his own start page /admin instead of an error.
 * Anybody else gets the normal 403 error page.
 */
public class SeekerPageDenied implements AccessDeniedHandler {

    static final String ADMIN_START_PAGE = "/admin";

    private final AccessDeniedHandler errorPage = new AccessDeniedHandlerImpl();

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException denied)
            throws IOException, ServletException {
        if (isAdmin(SecurityContextHolder.getContext().getAuthentication())) {
            response.sendRedirect(request.getContextPath() + ADMIN_START_PAGE);
            return;
        }
        errorPage.handle(request, response, denied);
    }

    private static boolean isAdmin(Authentication authentication) {
        if (authentication == null) return false;
        for (GrantedAuthority authority : authentication.getAuthorities()) {
            if (UserRole.ADMIN.authority().equals(authority.getAuthority())) return true;
        }
        return false;
    }
}
