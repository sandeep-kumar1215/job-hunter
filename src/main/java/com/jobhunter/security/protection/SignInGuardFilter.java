package com.jobhunter.security.protection;

import java.io.IOException;
import java.time.Instant;

import org.springframework.http.HttpMethod;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Runs just before Spring Security checks a password from the login form (POST /login) and sends the attempt back
 * to the login page, without checking the password, when (see LoginThrottle):
 * - the network address had too many wrong passwords (?error=wait);
 * - the account is paused after 5 wrong passwords (?error=paused), even when the password is right this time;
 * - the account had 3 wrong passwords and the bot puzzle is not solved (?error=check).
 * The login page always solves the puzzle in the background, so a person never sees the last one.
 * Logins still being checked count as wrong passwords until their answer is known (LoginThrottle.startAttempt), so
 * a script that sends many at the same moment gets no more password checks than one that sends them one by one.
 * Part of the security filter chain, after the CSRF check (SecurityConfig).
 */
public class SignInGuardFilter extends OncePerRequestFilter {

    public static final String ADDRESS_BUSY = "/login?error=wait";
    public static final String PAUSED = "/login?error=paused";
    public static final String PUZZLE_NEEDED = "/login?error=check";
    /** The login form's fields: the user name or e-mail, and the solved puzzle (auth.js). */
    public static final String LOGIN_FIELD = UsernamePasswordAuthenticationFilter.SPRING_SECURITY_FORM_USERNAME_KEY;
    public static final String PUZZLE_FIELD = "puzzle";
    public static final String PUZZLE_ANSWER_FIELD = "puzzleAnswer";
    /**
     * The request attribute with the moment (System.nanoTime) this sign-in arrived: LoginFailureHandler answers the
     * wrong password that starts a pause no earlier than a fixed time after it, for every typed name alike.
     */
    public static final String STARTED_AT = SignInGuardFilter.class.getName() + ".startedAt";

    private static final RequestMatcher LOGIN_FORM = PathPatternRequestMatcher.pathPattern(HttpMethod.POST, "/login");

    private final LoginThrottle throttle;
    private final PuzzleService puzzles;

    public SignInGuardFilter(LoginThrottle throttle, PuzzleService puzzles) {
        this.throttle = throttle;
        this.puzzles = puzzles;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !LOGIN_FORM.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        request.setAttribute(STARTED_AT, System.nanoTime());
        Instant now = Instant.now();
        LoginThrottle.Attempt attempt = throttle.startAttempt(request.getParameter(LOGIN_FIELD), request.getRemoteAddr(), now);
        try {
            String refusal = refusalFor(attempt, request, now);
            if (refusal == null) {
                chain.doFilter(request, response);   // the password check: a wrong one is counted before finish
            } else {
                response.sendRedirect(request.getContextPath() + refusal);
            }
        } finally {
            throttle.finish(attempt);
        }
    }

    /** Where this attempt goes instead of the password check; null when the password may be checked. */
    private String refusalFor(LoginThrottle.Attempt attempt, HttpServletRequest request, Instant now) {
        return switch (attempt.verdict()) {
            case ADDRESS_WAITS -> ADDRESS_BUSY;
            case ACCOUNT_PAUSED -> PAUSED;
            case PUZZLE_FIRST -> isPuzzleSolved(request, now) ? null : PUZZLE_NEEDED;
            case CHECK_PASSWORD -> null;
        };
    }

    private boolean isPuzzleSolved(HttpServletRequest request, Instant now) {
        String challenge = request.getParameter(PUZZLE_FIELD);
        String answer = request.getParameter(PUZZLE_ANSWER_FIELD);
        return puzzles.checkAnswer(challenge, answer, now).isPresent();
    }
}
