package com.jobhunter.contacts;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserDetails;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.AppUserService;

/**
 * The accounts the contacts and research tests log in with. The first admin is created once per database (setup only
 * works while no account exists, so he always comes first); visitors are created by name the first time.
 */
public final class TestUsers {

    private static final String PASSWORD = "test-password-123";

    private TestUsers() {}

    public static AppUser admin(AppUserService users) {
        AppUser admin = users.admin();
        return admin != null ? admin : users.createFirstAdmin("admin", "The Admin", PASSWORD);
    }

    public static AppUser visitor(AppUserService users, AppUserRepository repo, String username) {
        admin(users);
        return repo.findByUsername(username)
                .orElseGet(() -> users.registerVisitor(username, "Visitor " + username, null, PASSWORD));
    }

    /** MockMvc: the request runs as this user, as after a real login. */
    public static RequestPostProcessor as(AppUser user) {
        return SecurityMockMvcRequestPostProcessors.user(new AppUserDetails(user));
    }

    /** Service tests: the code that follows (on this thread) runs as this user, as inside one of his requests. */
    public static void logIn(AppUser user) {
        AppUserDetails details = new AppUserDetails(user);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
    }

    public static void logOut() {
        SecurityContextHolder.clearContext();
    }
}
