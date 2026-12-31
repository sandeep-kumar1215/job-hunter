package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import jakarta.servlet.http.Cookie;

/**
 * The CSRF protection exactly as the browser meets it: every page sets the XSRF-TOKEN cookie, and the pages copy
 * its value into the X-XSRF-TOKEN header (or the login form's _csrf field). Its own Spring context, because the
 * test helpers csrf() and formLogin() replace the cookie with a test token store for the rest of a context.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:csrf-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",
        "jobhunter.research.file=target/test-research/company-lists.xlsx",
        "logging.file.name="
})
class CsrfCookieTest {

    static final String PASSWORD = "cookie-password-1";

    @Autowired WebApplicationContext context;
    @Autowired AppUserRepository userRepo;
    @Autowired PasswordEncoder passwordEncoder;
    MockMvc mvc;
    AppUser visitor;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        visitor = new AppUser();
        visitor.setUsername("cookie-visitor-" + System.nanoTime() % 1000000);
        visitor.setDisplayName("Cookie Visitor");
        visitor.setPasswordHash(passwordEncoder.encode(PASSWORD));
        visitor.setRole(UserRole.VISITOR);
        visitor.setCreatedAt(Instant.now());
        userRepo.save(visitor);
    }

    /** What the browser keeps after opening any page. */
    private String tokenFromAPage() throws Exception {
        Cookie cookie = mvc.perform(get("/login")).andReturn().getResponse().getCookie("XSRF-TOKEN");
        assertThat(cookie).as("XSRF-TOKEN cookie").isNotNull();
        assertThat(cookie.isHttpOnly()).as("page scripts must be able to read it").isFalse();
        return cookie.getValue();
    }

    @Test
    void theCookieValueInTheHeaderIsAccepted() throws Exception {
        String token = tokenFromAPage();

        // A public change that the invite page makes (any change works the same way)
        mvc.perform(post("/api/auth/invite-check").cookie(new Cookie("XSRF-TOKEN", token)).header("X-XSRF-TOKEN", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"invite\":\"not-a-real-invite\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false));
    }

    @Test
    void theLoginFormSendsTheTokenAsAHiddenField() throws Exception {
        String token = tokenFromAPage();

        mvc.perform(post("/login").cookie(new Cookie("XSRF-TOKEN", token)).param("_csrf", token)
                        .param("username", visitor.getUsername()).param("password", PASSWORD))
                .andExpect(authenticated())
                .andExpect(redirectedUrl("/"));
    }

    @Test
    void aChangeWithoutTheTokenIsRefused() throws Exception {
        mvc.perform(patch("/api/jobs/1").with(user(new AppUserDetails(visitor)))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(JsonSecurityErrors.BAD_CSRF_TOKEN));
        mvc.perform(post("/login").param("username", visitor.getUsername()).param("password", PASSWORD))
                .andExpect(status().isForbidden())
                .andExpect(unauthenticated());
    }

    @Test
    void aGuessedTokenIsRefused() throws Exception {
        String token = tokenFromAPage();

        // Another website can make the browser send the cookie, but cannot read it to put it in the header
        mvc.perform(patch("/api/jobs/1").with(user(new AppUserDetails(visitor)))
                        .cookie(new Cookie("XSRF-TOKEN", token)).header("X-XSRF-TOKEN", "a-guessed-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
    }
}
