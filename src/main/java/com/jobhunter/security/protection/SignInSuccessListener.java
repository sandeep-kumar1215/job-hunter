package com.jobhunter.security.protection;

import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import com.jobhunter.security.AppUserPrincipal;

/**
 * After the right password at the login form, the account's earlier wrong passwords are forgotten (LoginThrottle).
 * Only the password form counts: a "Keep me signed in" cookie or Google says nothing about guesses at the password.
 * Spring Security publishes the event after every successful login.
 */
@Component
public class SignInSuccessListener {

    private final LoginThrottle throttle;

    public SignInSuccessListener(LoginThrottle throttle) {
        this.throttle = throttle;
    }

    @EventListener
    public void onSignIn(AuthenticationSuccessEvent event) {
        Authentication authentication = event.getAuthentication();
        if (authentication instanceof UsernamePasswordAuthenticationToken
                && authentication.getPrincipal() instanceof AppUserPrincipal principal) {
            throttle.recordSuccess(principal.appUserId());
        }
    }
}
