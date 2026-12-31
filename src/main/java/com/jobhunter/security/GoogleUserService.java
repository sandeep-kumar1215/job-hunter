package com.jobhunter.security;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;

import com.jobhunter.security.protection.SignUpClosedException;

/**
 * "Continue with Google".
 * It is switched on only when the private local.yml (folder .jobhunter) holds a Google client (spring.security.oauth2.client.registration.google);
 * Spring then does the whole OAuth2 / OpenID Connect exchange with Google, and this class maps Google's
 * user to our own account (see AppUserService.signInWithGoogle).
 */
@Service
public class GoogleUserService extends OidcUserService {

    static final String REGISTRATION_ID = "google";
    /** Our own refusals; LoginFailureHandler turns them into a message on the login page. */
    static final String ACCOUNT_NOT_ALLOWED = "account_not_allowed";
    static final String ACCOUNT_DISABLED = "account_disabled";
    /** A new Google user while sign-up is closed or invite-only; an account that waits for the admin. */
    static final String SIGN_UP_CLOSED = "sign_up_closed";
    static final String ACCOUNT_PENDING = "account_pending";

    private final AppUserService users;
    private final ObjectProvider<ClientRegistrationRepository> clientRegistrations;

    public GoogleUserService(AppUserService users, ObjectProvider<ClientRegistrationRepository> clientRegistrations) {
        this.users = users;
        this.clientRegistrations = clientRegistrations;
    }

    /** True when a "google" client is configured (Spring creates the registrations only then). */
    public boolean isConfigured() {
        ClientRegistrationRepository registrations = clientRegistrations.getIfAvailable();
        return registrations != null && registrations.findByRegistrationId(REGISTRATION_ID) != null;
    }

    @Override
    public OidcUser loadUser(OidcUserRequest request) {
        OidcUser google = super.loadUser(request);
        AppUser user;
        try {
            boolean emailVerified = Boolean.TRUE.equals(google.getEmailVerified());
            user = users.signInWithGoogle(google.getSubject(), google.getEmail(), emailVerified, google.getFullName());
        } catch (SignUpClosedException e) {
            throw new OAuth2AuthenticationException(new OAuth2Error(SIGN_UP_CLOSED), e.getMessage());
        } catch (IllegalStateException e) {
            throw new OAuth2AuthenticationException(new OAuth2Error(ACCOUNT_NOT_ALLOWED), e.getMessage());
        }
        if (user.getStatus() == AccountStatus.PENDING) {
            throw new OAuth2AuthenticationException(new OAuth2Error(ACCOUNT_PENDING), "This account waits for the admin's approval");
        }
        if (!user.isEnabled()) {
            throw new OAuth2AuthenticationException(new OAuth2Error(ACCOUNT_DISABLED), "This account is disabled");
        }
        return new GoogleAppUser(user, google);
    }
}
