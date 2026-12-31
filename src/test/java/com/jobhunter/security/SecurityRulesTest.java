package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;

import jakarta.servlet.http.Cookie;

/** The URL rules, the password login, "Keep me signed in" and the CSRF protection of SecurityConfig. */
class SecurityRulesTest extends SecurityTestSupport {

    // ------------------------------------------------------------------ nobody logged in

    @Test
    void anApiCallWithoutLoginGets401WithAJsonMessage() throws Exception {
        newAccount(UserRole.ADMIN); // setup is done, so the first-start redirect is not involved

        mvc.perform(get("/api/jobs"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value(JsonSecurityErrors.NOT_LOGGED_IN));
    }

    @Test
    void aPageWithoutLoginIsSentToTheLoginPage() throws Exception {
        newAccount(UserRole.ADMIN);

        mvc.perform(get("/home")).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/login"));
        mvc.perform(get("/admin")).andExpect(redirectedUrl("/login"));
        mvc.perform(get("/index.html")).andExpect(redirectedUrl("/login"));
    }

    @Test
    void theOldSinglePageIsRefusedEvenWhenAnOldBuildStillCarriesItsFiles() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        AppUser admin = newAccount(UserRole.ADMIN);

        for (String file : SecurityConfig.RETIRED_FILES) {
            mvc.perform(get(file).with(loggedInAs(visitor))).andExpect(status().isForbidden());
            mvc.perform(get(file).with(loggedInAs(admin))).andExpect(status().isForbidden());
        }
    }

    @Test
    void theLoginPageAndItsFilesAreOpenToEverybody() throws Exception {
        newAccount(UserRole.ADMIN);

        mvc.perform(get("/login")).andExpect(status().isOk()).andExpect(forwardedUrl("/login.html"));
        mvc.perform(get("/register")).andExpect(status().isOk()).andExpect(forwardedUrl("/register.html"));
        mvc.perform(get("/auth.css")).andExpect(status().isOk());
        mvc.perform(get("/auth.js")).andExpect(status().isOk());
        mvc.perform(get("/api/auth/options")).andExpect(status().isOk()).andExpect(jsonPath("$.google").value(false));
    }

    // ------------------------------------------------------------------ password login

    @Test
    void theRightPasswordLogsIn() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        mvc.perform(formLogin("/login").user(visitor.getUsername()).password(PASSWORD))
                .andExpect(authenticated().withUsername(visitor.getUsername()).withRoles("VISITOR"))
                .andExpect(redirectedUrl("/"));

        assertThat(userRepo.findById(visitor.getId()).orElseThrow().getLastLoginAt()).isNotNull();
    }

    @Test
    void theEmailAddressWorksAsUsernameToo() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        visitor.setEmail(visitor.getUsername() + "@example.com");
        userRepo.save(visitor);

        mvc.perform(formLogin("/login").user(visitor.getUsername().toUpperCase() + "@EXAMPLE.COM").password(PASSWORD))
                .andExpect(authenticated().withUsername(visitor.getUsername()));
    }

    @Test
    void aWrongPasswordGoesBackToTheLoginPageWithAnError() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        mvc.perform(formLogin("/login").user(visitor.getUsername()).password("wrong-password"))
                .andExpect(unauthenticated())
                .andExpect(redirectedUrl("/login?error"));
    }

    @Test
    void aDisabledAccountCannotLogIn() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        visitor.setEnabled(false);
        userRepo.save(visitor);

        // The right password, so the login page may say why (LoginFeedbackTest: never with a wrong one)
        mvc.perform(formLogin("/login").user(visitor.getUsername()).password(PASSWORD))
                .andExpect(unauthenticated())
                .andExpect(redirectedUrl("/login?error=disabled"));
    }

    @Test
    void keepMeSignedInSetsACookieFor30Days() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        mvc.perform(post("/login").with(csrf())
                        .param("username", visitor.getUsername()).param("password", PASSWORD).param("remember-me", "on"))
                .andExpect(authenticated())
                .andExpect(cookie().exists("remember-me"))
                .andExpect(cookie().maxAge("remember-me", SecurityConfig.REMEMBER_ME_SECONDS));
    }

    @Test
    void theRememberMeCookieLogsInAgainWithoutASession() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        Cookie rememberMe = mvc.perform(post("/login").with(csrf())
                        .param("username", visitor.getUsername()).param("password", PASSWORD).param("remember-me", "on"))
                .andReturn().getResponse().getCookie("remember-me");

        mvc.perform(get("/api/me").cookie(rememberMe))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(visitor.getUsername()));
    }

    @Test
    void apiMeTellsWhoIsLoggedIn() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        mvc.perform(get("/api/me").with(loggedInAs(visitor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(visitor.getId()))
                .andExpect(jsonPath("$.username").value(visitor.getUsername()))
                .andExpect(jsonPath("$.displayName").value(visitor.getDisplayName()))
                .andExpect(jsonPath("$.role").value("VISITOR"))
                .andExpect(jsonPath("$.google").value(false));
    }

    @Test
    void logoutEndsTheSessionAndOpensTheLoginPage() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        mvc.perform(post("/logout").with(loggedInAs(visitor)).with(csrf()))
                .andExpect(redirectedUrl("/login?logout"));
    }

    // ------------------------------------------------------------------ admin-only URLs

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
            "GET,    /api/admin/users",
            "PATCH,  /api/admin/users/1",
            "POST,   /api/admin/users/1/reset-password",
            "POST,   /api/refresh",
            "POST,   /api/explore",
            "GET,    /api/mail/presets",
            "GET,    /api/mail/accounts",
            "POST,   /api/mail/accounts",
            "PATCH,  /api/mail/accounts/1",
            "DELETE, /api/mail/accounts/1",
            "POST,   /api/mail/accounts/1/test",
            "POST,   /api/mail/accounts/1/rescan",
            "POST,   /api/mail/check",
            "GET,    /api/channels",
            "POST,   /api/channels",
            "PATCH,  /api/channels/1",
            "DELETE, /api/channels/1",
            "POST,   /api/channels/bot",
            "DELETE, /api/channels/bot",
            "POST,   /api/channels/bot/poll",
            "POST,   /api/companies",
            "PATCH,  /api/companies/1",
            "POST,   /api/paste",
            "POST,   /api/research/import",
            "POST,   /api/research/upload",
            "GET,    /api/export/jobs.csv"
    })
    void aVisitorGets403OnEveryAdminOnlyEndpoint(String method, String url) throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        mvc.perform(request(HttpMethod.valueOf(method), url).with(loggedInAs(visitor)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(JsonSecurityErrors.NOT_ALLOWED));
    }

    @Test
    void anAdminPassesTheAdminOnlyRule() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);

        mvc.perform(get("/api/admin/users").with(loggedInAs(admin))).andExpect(status().isOk());
    }

    // (The CSRF checks with the real XSRF-TOKEN cookie are in CsrfCookieTest.)
}
