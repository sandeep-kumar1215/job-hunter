package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.jobhunter.security.protection.InviteService;

import jakarta.servlet.http.Cookie;

/** Login sessions: a new session id at every login, a logout that ends everything, and the cookies' safety flags. */
class SessionsTest extends SecurityTestSupport {

    @Autowired InviteService invites;

    private MvcResult logInWithKeepMeSignedIn(AppUser user, MockHttpSession session) throws Exception {
        return mvc.perform(post("/login").session(session).with(sessionCookieFor(session)).with(csrf())
                        .param("username", user.getUsername()).param("password", PASSWORD).param("remember-me", "on"))
                .andExpect(redirectedUrl("/"))
                .andReturn();
    }

    /** A browser names its session in the JSESSIONID cookie; MockMvc must be told, or Spring sees no session to renew. */
    private static RequestPostProcessor sessionCookieFor(MockHttpSession session) {
        return request -> {
            request.setRequestedSessionId(session.getId());
            request.setRequestedSessionIdFromCookie(true);
            return request;
        };
    }

    @Test
    void aPasswordLoginGetsANewSessionId() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        MockHttpSession session = new MockHttpSession();
        String idBeforeLogin = session.getId();

        logInWithKeepMeSignedIn(visitor, session);

        assertThat(session.getId()).isNotEqualTo(idBeforeLogin);
    }

    @Test
    void signUpThroughAnInviteGetsANewSessionIdToo() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN); // sign-up is open only after the setup
        String link = invites.create(admin.getId(), null, Instant.now()).link();
        String inviteSecret = link.substring(link.indexOf('#') + 1);
        MockHttpSession session = new MockHttpSession();
        String idBeforeSignUp = session.getId();

        // Only an invited person is signed in at once (a request waits for the admin, see SignUpTest)
        mvc.perform(post("/api/register").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(TestPuzzles.signUpJson("Fresh", "fresh-" + System.nanoTime() % 1000000 + "@example.com",
                                PASSWORD, solvedPuzzle(Duration.ofSeconds(10)), inviteSecret)))
                .andExpect(status().isCreated());

        assertThat(session.getId()).isNotEqualTo(idBeforeSignUp);
    }

    @Test
    void theKeepMeSignedInCookieIsHiddenFromScriptsAndNotSentByOtherSites() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        Cookie rememberMe = logInWithKeepMeSignedIn(visitor, new MockHttpSession()).getResponse().getCookie("remember-me");

        assertThat(rememberMe).isNotNull();
        assertThat(rememberMe.isHttpOnly()).isTrue();
        assertThat(rememberMe.getAttribute("SameSite")).isEqualTo("Lax");
    }

    @Test
    void logoutEndsTheSessionAndTheKeepMeSignedInCookie() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        MockHttpSession session = new MockHttpSession();
        Cookie rememberMe = logInWithKeepMeSignedIn(visitor, session).getResponse().getCookie("remember-me");

        MvcResult logout = mvc.perform(post("/logout").session(session).cookie(rememberMe).with(csrf()))
                .andExpect(redirectedUrl("/login?logout"))
                .andReturn();

        assertThat(session.isInvalid()).isTrue();
        assertThat(logout.getResponse().getCookie("remember-me").getMaxAge()).as("cookie deleted").isZero();
        mvc.perform(get("/api/me").session(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void logoutNeedsAPostWithTheCsrfToken() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        MockHttpSession session = new MockHttpSession();
        logInWithKeepMeSignedIn(visitor, session);

        // A link or an image on another website (GET), or a form without the token: still logged in
        mvc.perform(get("/logout").session(session));
        mvc.perform(post("/logout").session(session)).andExpect(status().isForbidden());

        assertThat(session.isInvalid()).isFalse();
        mvc.perform(get("/api/me").session(session)).andExpect(status().isOk());
    }

    @Test
    void aVeryLongPasswordAtLoginIsJustAWrongPassword() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        // BCrypt reads only 72 bytes; a longer password must give the normal error, not a server error
        mvc.perform(formLogin("/login").user(visitor.getUsername()).password(PASSWORD + "x".repeat(100)))
                .andExpect(unauthenticated())
                .andExpect(redirectedUrl("/login?error"));
    }
}
