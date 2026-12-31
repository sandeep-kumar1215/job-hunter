package com.jobhunter.security;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Component;

import com.jobhunter.security.sessions.ClientInfo;
import com.jobhunter.security.sessions.SignInHistory;
import com.jobhunter.security.sessions.SignInResult;
import com.jobhunter.security.sessions.SignedInDevices;
import com.jobhunter.security.twostep.TwoStepSetupFilter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Signs a user in from our own code, right after sign-up or the first start's setup,
 * so he does not have to type his new password again. Does what Spring's form login does after a good password.
 * After a password change it renews the login of the browser that made the change, so that one stays signed in.
 * Either way the session is in Devices at once (SignedInDevices), so "Sign out everywhere" reaches it.
 */
@Component
public class SessionLogin {

    private final SecurityContextRepository contextRepository = new HttpSessionSecurityContextRepository();
    private final AppUserService users;
    private final SignInHistory history;
    private final SignedInDevices devices;

    public SessionLogin(AppUserService users, SignInHistory history, SignedInDevices devices) {
        this.users = users;
        this.history = history;
        this.devices = devices;
    }

    public void logIn(AppUser user, HttpServletRequest request, HttpServletResponse response) {
        devices.registerSignIn(request, signIn(user, request, response));
        users.recordLogin(user.getId());
        // Account & security lists it like any other sign-in (the first start's admin, an invited sign-up)
        history.record(user.getId(), SignInResult.SUCCESS, ClientInfo.of(request));
        // The first start's new admin: 2-step verification is required, so its setup comes before anything else
        TwoStepSetupFilter.requireSetupIfNeeded(user, request);
    }

    /**
     * After a password change in My account: this browser's login starts again from the account as it is now,
     * with the new password version, so AccountCheckFilter keeps it while it ends the logins of other devices.
     */
    public void renewLogin(AppUser user, HttpServletRequest request, HttpServletResponse response) {
        devices.registerRenewedLogin(request, signIn(user, request, response));
    }

    /** The session's login becomes this account as it is now; returns the new login's principal. */
    private AppUserDetails signIn(AppUser user, HttpServletRequest request, HttpServletResponse response) {
        AppUserDetails details = new AppUserDetails(user);
        details.eraseCredentials(); // the session never needs the password hash
        Authentication authentication = UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities());

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        // A new session id at login, so an attacker cannot plant a session id he already knows (session fixation)
        if (request.getSession(false) != null) request.changeSessionId();
        contextRepository.saveContext(context, request, response);
        return details;
    }
}
