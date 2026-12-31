package com.jobhunter.security.sessions;

import java.util.Date;
import java.util.Locale;

import org.springframework.security.web.authentication.rememberme.PersistentRememberMeToken;
import org.springframework.security.web.authentication.rememberme.PersistentTokenRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;

/**
 * Where Spring Security's persistent "Keep me signed in" tokens are kept: the persistent_logins table, through JPA
 * (Spring's own JdbcTokenRepositoryImpl would need its table made by hand). RevocableRememberMe uses it.
 */
@Component
public class JpaRememberMeTokens implements PersistentTokenRepository {

    private final RememberMeTokenRepository tokens;
    private final AppUserRepository users;

    public JpaRememberMeTokens(RememberMeTokenRepository tokens, AppUserRepository users) {
        this.tokens = tokens;
        this.users = users;
    }

    /** Spring's own way to add a token; this app adds them in RevocableRememberMe.rememberThisBrowser instead. */
    @Override
    @Transactional
    public void createNewToken(PersistentRememberMeToken token) {
        AppUser user = users.findByUsername(token.getUsername().toLowerCase(Locale.ROOT)).orElseThrow();
        tokens.save(new RememberMeToken(token.getSeries(), user.getUsername(), token.getTokenValue(), user.getId(),
                user.getPasswordVersion(), ClientInfo.NONE, token.getDate().toInstant()));
    }

    /** After each use the token value changes; the series stays. */
    @Override
    @Transactional
    public void updateToken(String series, String tokenValue, Date lastUsed) {
        tokens.findById(series).ifPresent(saved -> {
            saved.setToken(tokenValue);
            saved.setLastUsed(lastUsed.toInstant());
        });
    }

    @Override
    public PersistentRememberMeToken getTokenForSeries(String series) {
        return tokens.findById(series)
                .map(saved -> new PersistentRememberMeToken(saved.getUsername(), saved.getSeries(), saved.getToken(),
                        Date.from(saved.getLastUsed())))
                .orElse(null);
    }

    /** Spring calls this when it sees a stolen cookie: every token of the account ends. */
    @Override
    @Transactional
    public void removeUserTokens(String username) {
        tokens.deleteByUsername(username);
    }
}
