package com.jobhunter.security;

import java.io.IOException;

import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.csrf.CsrfException;

import com.jobhunter.util.RefusalLog;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * How API calls hear "no": 401 when nobody is logged in, 403 when the user may not do this or the CSRF token
 * is missing (and, from PasswordChangeFilter, while a reset password waits to be replaced).
 * The body is a short JSON message such as {"error":"Please log in"} instead of a redirect to the
 * login page, because the dashboard's fetch() calls cannot do anything with an HTML page.
 */
public class JsonSecurityErrors implements AuthenticationEntryPoint, AccessDeniedHandler {

    static final String NOT_LOGGED_IN = "Please log in";
    static final String NOT_ALLOWED = "You are not allowed to do this";
    static final String BAD_CSRF_TOKEN = "Your security token is missing or expired: reload the page";
    static final String CHOOSE_NEW_PASSWORD = "The admin has reset your password: choose a new one first at /change-password";

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException e)
            throws IOException {
        write(response, HttpServletResponse.SC_UNAUTHORIZED, NOT_LOGGED_IN);
    }

    /** A 403 is also written to the log (a 401 is not: it is the normal answer after a session ends, on every poll). */
    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException e)
            throws IOException {
        String message = e instanceof CsrfException ? BAD_CSRF_TOKEN : NOT_ALLOWED;
        RefusalLog.write(request, HttpServletResponse.SC_FORBIDDEN, message);
        write(response, HttpServletResponse.SC_FORBIDDEN, message);
    }

    // The messages are fixed texts without quotes, so they can be put into the JSON as they are
    static void write(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"error\":\"" + message + "\"}");
    }
}
