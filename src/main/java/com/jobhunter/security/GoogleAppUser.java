package com.jobhunter.security;

import java.util.List;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/**
 * The signed-in principal after "Continue with Google": Google's ID token plus our own user id, role and
 * password version (see AppUserPrincipal).
 * Its name is our username, so authentication.getName() means the same for both kinds of login.
 */
public class GoogleAppUser extends DefaultOidcUser implements AppUserPrincipal {

    private final Long appUserId;
    private final String username;
    private final int passwordVersion;

    public GoogleAppUser(AppUser user, OidcUser google) {
        super(List.of(new SimpleGrantedAuthority(user.getRole().authority())), google.getIdToken(), google.getUserInfo());
        this.appUserId = user.getId();
        this.username = user.getUsername();
        this.passwordVersion = user.getPasswordVersion();
    }

    @Override
    public Long appUserId() {
        return appUserId;
    }

    @Override
    public int passwordVersion() {
        return passwordVersion;
    }

    @Override
    public String getName() {
        return username;
    }
}
