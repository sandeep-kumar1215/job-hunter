package com.jobhunter.security;

import java.util.Locale;

import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

/**
 * Loads an account for Spring Security's password login and for "Keep me signed in" cookies.
 * People may type their username or their e-mail address.
 * Not a Spring bean on purpose: SecurityConfig creates it for its own password-login provider (passwordLogins).
 * A UserDetailsService bean would make Spring build a second, default password login next to that one.
 */
public class AppUserDetailsService implements UserDetailsService {

    private final AppUserRepository repo;

    public AppUserDetailsService(AppUserRepository repo) {
        this.repo = repo;
    }

    @Override
    public UserDetails loadUserByUsername(String usernameOrEmail) {
        String key = usernameOrEmail == null ? "" : usernameOrEmail.trim().toLowerCase(Locale.ROOT);
        AppUser user = repo.findByUsername(key)
                .or(() -> repo.findByEmailIgnoreCase(key))
                .orElseThrow(() -> new UsernameNotFoundException("No account " + key));
        return new AppUserDetails(user);
    }
}
