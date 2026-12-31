package com.jobhunter.security.sessions;

import java.time.Instant;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.authentication.rememberme.CookieTheftException;
import org.springframework.security.web.authentication.rememberme.InvalidCookieException;
import org.springframework.security.web.authentication.rememberme.PersistentTokenBasedRememberMeServices;
import org.springframework.security.web.authentication.rememberme.RememberMeAuthenticationException;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserPrincipal;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.twostep.TwoStepService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * "Keep me signed in", revocable device by device: Spring Security's persistent tokens
 * (PersistentTokenBasedRememberMeServices). The cookie holds a series (one per device) and a token that changes at
 * every use; both are in the persistent_logins table, so a device can be signed out by deleting its row.
 * What this app adds to Spring's behaviour:
 * - a token is made only when the whole sign-in is complete, after the 2-step code (SignInSteps calls
 *   rememberThisBrowser), never right after the password;
 * - a password change ends older tokens (their password version no longer matches), like it ends sessions;
 * - an admin who still has to set up 2-step verification must sign in with his password (and then set it up);
 * - a cookie used twice means somebody copied it: Spring ends every token, this class also signs out every session
 *   of the account and writes it to the security log;
 * - signing out ends this browser's token only, not those of the account's other devices.
 * Made in SecurityConfig, which owns the key and the cookie settings.
 */
public class RevocableRememberMe extends PersistentTokenBasedRememberMeServices {

    /** The session remembers its "Keep me signed in" series, so "Sign out" on its device ends the token too. */
    public static final String SERIES_ATTRIBUTE = "jobhunter.rememberMeSeries";

    private final RememberMeTokenRepository tokens;
    private final AppUserRepository users;
    private final DeviceService devices;
    private final SignInHistory history;
    private final SecurityEvents securityEvents;

    public RevocableRememberMe(String key, UserDetailsService userDetails, JpaRememberMeTokens tokenStore,
                               RememberMeTokenRepository tokens, AppUserRepository users, DeviceService devices,
                               SignInHistory history, SecurityEvents securityEvents) {
        super(key, userDetails, tokenStore);
        this.tokens = tokens;
        this.users = users;
        this.devices = devices;
        this.history = history;
        this.securityEvents = securityEvents;
    }

    /** True when the sign-in form had "Keep me signed in" ticked. */
    public boolean isRequestedIn(HttpServletRequest request) {
        return rememberMeRequested(request, getParameter());
    }

    /** Spring calls this right after the password; the token is made later, by rememberThisBrowser. */
    @Override
    protected void onLoginSuccess(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        // nothing here on purpose: with 2-step verification the sign-in is not complete yet
    }

    /** Makes this browser's token and cookie, once the whole sign-in is complete (SignInSteps). */
    public void rememberThisBrowser(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        if (!(authentication.getPrincipal() instanceof AppUserPrincipal principal)) return;
        AppUser user = users.findById(principal.appUserId()).orElse(null);
        if (user == null) return;
        String series = generateSeriesData();
        String token = generateTokenData();
        tokens.save(new RememberMeToken(series, user.getUsername(), token, user.getId(), principal.passwordVersion(),
                ClientInfo.of(request), Instant.now()));
        setCookie(new String[] {series, token}, getTokenValiditySeconds(), request, response);
        request.getSession().setAttribute(SERIES_ATTRIBUTE, series);
    }

    /** A request with the cookie and no session: Spring checks the token (and theft); this class checks the account. */
    @Override
    protected UserDetails processAutoLoginCookie(String[] cookieTokens, HttpServletRequest request,
                                                 HttpServletResponse response) {
        RememberMeToken saved = cookieTokens.length == 2 ? tokens.findById(cookieTokens[0]).orElse(null) : null;
        if (saved != null) refuseIfEnded(saved);
        UserDetails user;
        try {
            user = super.processAutoLoginCookie(cookieTokens, request, response);
        } catch (CookieTheftException theft) {
            signOutEverywhereAfterTheft(saved, request);
            throw new RememberMeAuthenticationException("This 'Keep me signed in' cookie was used twice: "
                    + "every device of the account was signed out");
        }
        request.getSession().setAttribute(SERIES_ATTRIBUTE, saved.getSeries());
        history.record(saved.getUserId(), SignInResult.KEEP_SIGNED_IN, ClientInfo.of(request));
        return user;
    }

    /** Sign out: ends this browser's token only (Spring's own logout would end the tokens of every device). */
    @Override
    public void logout(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        String series = seriesInCookie(request);
        cancelCookie(request, response);
        if (series != null) tokens.deleteSeries(series);
    }

    /**
     * A token made before the last password change, of a disabled account, or of an admin without 2-step.
     * The browser may send several requests with it at once: each one ends the token (deleteSeries: once is enough,
     * a second time is no error) and goes on as a request of somebody who is not signed in.
     */
    private void refuseIfEnded(RememberMeToken saved) {
        AppUser user = users.findById(saved.getUserId()).orElse(null);
        boolean ended = user == null || !user.isEnabled() || user.getPasswordVersion() != saved.getPasswordVersion()
                || TwoStepService.mustSetUp(user);
        if (ended) {
            tokens.deleteSeries(saved.getSeries());
            throw new RememberMeAuthenticationException("This 'Keep me signed in' cookie has ended: sign in again");
        }
    }

    private void signOutEverywhereAfterTheft(RememberMeToken saved, HttpServletRequest request) {
        if (saved == null) return;
        devices.signOutEverywhere(saved.getUserId());
        securityEvents.record(SecurityEventType.REMEMBER_ME_THEFT, saved.getUserId(), null,
                "A 'Keep me signed in' cookie was used twice (it was probably copied): every device was signed out",
                ClientInfo.of(request));
    }

    /** The series in this browser's "Keep me signed in" cookie, or null. */
    private String seriesInCookie(HttpServletRequest request) {
        String cookie = extractRememberMeCookie(request);
        if (cookie == null || cookie.isEmpty()) return null;
        try {
            String[] parts = decodeCookie(cookie);
            return parts.length == 2 ? parts[0] : null;
        } catch (InvalidCookieException e) {
            return null;
        }
    }
}
