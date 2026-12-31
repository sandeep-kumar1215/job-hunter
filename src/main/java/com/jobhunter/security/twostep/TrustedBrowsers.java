package com.jobhunter.security.twostep;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.jobhunter.security.sessions.ClientInfo;
import com.jobhunter.security.sessions.Hashes;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * "Trust this browser for 30 days" at the 2-step step: the browser gets a cookie with a long random token, and the
 * database keeps its hash (TrustedBrowser). Then the password alone signs in on this browser, until the 30 days end
 * or the user removes the browser (Devices, "Sign out everywhere", a new authenticator app, 2-step off).
 * The cookie is HttpOnly (page scripts cannot read it) and SameSite=Lax, like the session cookie.
 */
@Component
public class TrustedBrowsers {

    static final String COOKIE = "jh-trusted-browser";
    static final Duration TRUST_TIME = Duration.ofDays(30);
    private static final int TOKEN_BYTES = 32;

    private final TrustedBrowserRepository repo;
    private final SecureRandom random = new SecureRandom();

    public TrustedBrowsers(TrustedBrowserRepository repo) {
        this.repo = repo;
    }

    public void trust(Long userId, HttpServletRequest request, HttpServletResponse response) {
        byte[] randomBytes = new byte[TOKEN_BYTES];
        random.nextBytes(randomBytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
        Instant now = Instant.now();
        repo.save(new TrustedBrowser(userId, Hashes.sha256Hex(token), ClientInfo.of(request).device(), now, now.plus(TRUST_TIME)));

        Cookie cookie = new Cookie(COOKIE, token);
        cookie.setHttpOnly(true);
        cookie.setSecure(request.isSecure());
        cookie.setPath("/");
        cookie.setMaxAge((int) TRUST_TIME.toSeconds());
        cookie.setAttribute("SameSite", "Lax");
        response.addCookie(cookie);
    }

    /** True when this browser carries a trust cookie of this account that has not ended. */
    public boolean isTrusted(Long userId, HttpServletRequest request) {
        String token = cookieValue(request);
        if (token == null) return false;
        Optional<TrustedBrowser> found = repo.findByTokenHash(Hashes.sha256Hex(token));
        return found.isPresent() && found.get().getUserId().equals(userId) && found.get().getExpiresAt().isAfter(Instant.now());
    }

    private static String cookieValue(HttpServletRequest request) {
        if (request.getCookies() == null) return null;
        for (Cookie cookie : request.getCookies()) {
            if (COOKIE.equals(cookie.getName()) && !cookie.getValue().isEmpty()) return cookie.getValue();
        }
        return null;
    }
}
