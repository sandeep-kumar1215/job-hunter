package com.jobhunter.security;

import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.stereotype.Component;

/**
 * Notes the time of every successful login (password, "Keep me signed in" cookie or Google),
 * shown to the admin in the users list. Spring Security publishes the event after each login.
 */
@Component
public class LoginListener {

    private final AppUserService users;

    public LoginListener(AppUserService users) {
        this.users = users;
    }

    @EventListener
    public void onLogin(AuthenticationSuccessEvent event) {
        if (event.getAuthentication().getPrincipal() instanceof AppUserPrincipal principal) {
            users.recordLogin(principal.appUserId());
        }
    }
}
