package com.jobhunter.security;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.jobhunter.web.LocalGuardFilter;

/**
 * The safety headers on the account pages and the API (web/LocalGuardFilter and SecurityConfig), and the CSRF
 * token on every new change of the account protection.
 */
class SecurityHeadersTest extends SecurityTestSupport {

    @Autowired LocalGuardFilter localGuard;

    /** Like the real server: the first gate (LocalGuardFilter) and then Spring Security. */
    private ResultActions getFromTheBrowser(String url) throws Exception {
        MockMvc wholeApp = MockMvcBuilders.webAppContextSetup(context).addFilters(localGuard).apply(springSecurity()).build();
        return wholeApp.perform(get(url).header("Host", "localhost:8080"));
    }

    @Test
    void theSignInPageAndTheApiSendEverySafetyHeader() throws Exception {
        newAccount(UserRole.ADMIN);   // the first start is over, so the pages are not sent to /setup
        for (String url : new String[] {"/login.html", "/register.html", "/api/auth/options", "/api/auth/puzzle"}) {
            getFromTheBrowser(url)
                    .andExpect(status().isOk())
                    // Other websites may not show the app inside a frame (clickjacking)
                    .andExpect(header().string("Content-Security-Policy", Matchers.containsString("frame-ancestors 'none'")))
                    .andExpect(header().string("Content-Security-Policy", Matchers.containsString("script-src 'self'")))
                    .andExpect(header().string("X-Frame-Options", "DENY"))
                    .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                    // No address is sent to other websites at all (stricter than strict-origin-when-cross-origin)
                    .andExpect(header().string("Referrer-Policy", "same-origin"))
                    .andExpect(header().string("Permissions-Policy", SecurityConfig.PERMISSIONS_POLICY));
        }
    }

    @Test
    void everyNewChangeNeedsTheCsrfToken() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        String json = "{}";

        mvc.perform(post("/api/register").contentType(MediaType.APPLICATION_JSON).content(signUpJson("No Token", "no-token@example.com", PASSWORD)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/invite-check").contentType(MediaType.APPLICATION_JSON).content("{\"invite\":\"x\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/invites").with(loggedInAs(admin)).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/invites/1/revoke").with(loggedInAs(admin))).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/users/" + admin.getId() + "/approve").with(loggedInAs(admin))).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/users/" + admin.getId() + "/reject").with(loggedInAs(admin))).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/users/" + admin.getId() + "/lock").with(loggedInAs(admin))).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/users/" + admin.getId() + "/unlock").with(loggedInAs(admin))).andExpect(status().isForbidden());
        mvc.perform(put("/api/admin/settings/sign-up-mode").with(loggedInAs(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"signUpMode\":\"CLOSED\"}"))
                .andExpect(status().isForbidden());
        // With the token the same admin call works, so the 403s above were the missing token
        mvc.perform(post("/api/admin/invites").with(loggedInAs(admin)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isCreated());
    }
}
