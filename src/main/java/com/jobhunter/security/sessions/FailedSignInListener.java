package com.jobhunter.security.sessions;

import java.util.Locale;

import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.event.AbstractAuthenticationFailureEvent;
import org.springframework.stereotype.Component;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;

/**
 * Writes failed password sign-ins to the account's sign-in history and to the admin's security log. Spring Security
 * publishes an event for each failure; the typed name finds the account (username or e-mail, as at sign-in).
 * A name that belongs to no account is logged for the admin only, without the typed text (it may be a password
 * typed into the wrong field).
 */
@Component
public class FailedSignInListener {

    private final AppUserRepository users;
    private final SignInHistory history;
    private final SecurityEvents securityEvents;

    public FailedSignInListener(AppUserRepository users, SignInHistory history, SecurityEvents securityEvents) {
        this.users = users;
        this.history = history;
        this.securityEvents = securityEvents;
    }

    @EventListener
    public void onFailedSignIn(AbstractAuthenticationFailureEvent event) {
        if (!(event.getAuthentication() instanceof UsernamePasswordAuthenticationToken attempt)) return;
        ClientInfo client = ClientInfo.current();
        SignInResult result = resultFor(event.getException());
        Long userId = accountIdFor(attempt.getName());
        history.record(userId, result, client);
        String detail = userId == null ? "Sign-in with a name that belongs to no account" : describe(result);
        securityEvents.record(SecurityEventType.SIGN_IN_FAILED, userId, null, detail, client);
    }

    private static SignInResult resultFor(Exception failure) {
        if (failure instanceof LockedException) return SignInResult.PAUSED;
        if (failure instanceof DisabledException) return SignInResult.DISABLED;
        return SignInResult.WRONG_PASSWORD;
    }

    private static String describe(SignInResult result) {
        return switch (result) {
            case PAUSED -> "The account is paused after too many wrong passwords";
            case DISABLED -> "Right password, but the account is disabled";
            default -> "Wrong password";
        };
    }

    private Long accountIdFor(String typedName) {
        if (typedName == null || typedName.isBlank()) return null;
        String key = typedName.trim().toLowerCase(Locale.ROOT);
        return users.findByUsername(key).or(() -> users.findByEmailIgnoreCase(key)).map(AppUser::getId).orElse(null);
    }
}
