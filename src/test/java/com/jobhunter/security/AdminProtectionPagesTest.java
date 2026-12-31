package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;

import com.jobhunter.security.protection.SignUpMode;

/**
 * The admin's buttons for the account protection (static/admin.js): the Users page has the sign-up requests, the
 * accounts paused after wrong passwords, the invites and Lock / Unlock; the Settings page has "Who can create an
 * account"; the Overview counts the sign-up requests. The browser builds these parts, so this checks what the server
 * sends: each page with its section, and the page script with the parts and the API addresses (security/protection).
 */
class AdminProtectionPagesTest extends SecurityTestSupport {

    @Test
    void theUsersPageOffersTheSignUpRequestsThePausedAccountsTheInvitesAndLockUnlock() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);

        String page = contentOf("/admin/users", admin);
        String script = contentOf("/admin.js", admin);

        assertThat(page).contains("data-section=\"users\"", "src=\"/admin.js\"", "sign-up requests", "invite links");
        assertThat(script).contains("Waiting for approval", "'Approve'", "'Reject'",
                "Paused after wrong passwords", "'Lock'", "'Unlock'",
                "'Create invite'", "'Revoke'", "This link cannot be shown again",
                "/api/admin/users/pending", "/api/admin/users/paused", "/api/admin/invites");
    }

    @Test
    void theSettingsPageOffersEverySignUpModeAsAChoice() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);

        String page = contentOf("/admin/settings", admin);
        String script = contentOf("/admin.js", admin);

        assertThat(page).contains("data-section=\"settings\"", "Who can create an account");
        assertThat(script).contains("Who can create an account", "/api/admin/settings/sign-up-mode");
        for (SignUpMode mode : SignUpMode.values()) {
            assertThat(script).as("a radio choice for " + mode).contains("mode: '" + mode.name() + "'");
        }
    }

    @Test
    void theOverviewCardOfTheSignUpRequestsOpensTheirListOnTheUsersPage() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);

        String script = contentOf("/admin.js", admin);

        assertThat(script).contains("'Sign-up requests'", "'/admin/users#sign-up-requests'", "listPanel('sign-up-requests'");
    }

    // ------------------------------------------------------------------ helpers

    /** What the server sends this signed-in user for the address: a page or a script. */
    private String contentOf(String address, AppUser user) throws Exception {
        return mvc.perform(get(address).with(loggedInAs(user)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }
}
