package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The admin's users list: changing roles and disabling accounts, which count at once.
 * (The "last enabled admin" rule is in FirstStartSetupTest, which controls every account of its database.)
 */
class AdminUsersTest extends SecurityTestSupport {

    private ResultActions change(AppUser admin, Long userId, String json) throws Exception {
        return mvc.perform(patch("/api/admin/users/" + userId).with(loggedInAs(admin)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void theAdminSeesEveryAccount() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        AppUser visitor = newAccount(UserRole.VISITOR);
        String visitorRow = "$.items[?(@.id == " + visitor.getId() + ")]";

        // The newest accounts come first, so the visitor just created is on the first page
        mvc.perform(get("/api/admin/users").with(loggedInAs(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath(visitorRow + ".username").value(visitor.getUsername()))
                .andExpect(jsonPath(visitorRow + ".role").value("VISITOR"))
                .andExpect(jsonPath(visitorRow + ".enabled").value(true))
                .andExpect(jsonPath("$.items[0].passwordHash").doesNotExist());
    }

    @Test
    void theAdminCanPromoteAVisitor() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        AppUser visitor = newAccount(UserRole.VISITOR);

        change(admin, visitor.getId(), "{\"role\":\"admin\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"))
                .andExpect(jsonPath("$.enabled").value(true));

        assertThat(userRepo.findById(visitor.getId()).orElseThrow().getRole()).isEqualTo(UserRole.ADMIN);
    }

    @Test
    void anAdminCannotDemoteOrDisableHimself() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);

        change(admin, admin.getId(), "{\"role\":\"VISITOR\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("You cannot remove your own admin rights: ask another admin"));
        change(admin, admin.getId(), "{\"enabled\":false}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("You cannot disable your own account"));

        AppUser unchanged = userRepo.findById(admin.getId()).orElseThrow();
        assertThat(unchanged.getRole()).isEqualTo(UserRole.ADMIN);
        assertThat(unchanged.isEnabled()).isTrue();
    }

    @Test
    void aDisabledVisitorIsSignedOutOnHisNextCall() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        AppUser visitor = newAccount(UserRole.VISITOR);
        mvc.perform(get("/api/me").with(loggedInAs(visitor))).andExpect(status().isOk());

        change(admin, visitor.getId(), "{\"enabled\":false}").andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false));

        mvc.perform(get("/api/me").with(loggedInAs(visitor))).andExpect(status().isUnauthorized());
    }

    @Test
    void aDemotedAdminLosesHisAdminRightsAtOnce() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        AppUser secondAdmin = newAccount(UserRole.ADMIN);
        mvc.perform(get("/api/admin/users").with(loggedInAs(secondAdmin))).andExpect(status().isOk());

        change(admin, secondAdmin.getId(), "{\"role\":\"VISITOR\"}").andExpect(status().isOk());

        // His login (made from the account as it was) still says ROLE_ADMIN, but the account now says VISITOR:
        // the old login is no longer accepted; he signs in again and then has visitor rights
        mvc.perform(get("/api/admin/users").with(loggedInAs(secondAdmin))).andExpect(status().isUnauthorized());
    }

    @Test
    void badChangesGetClearMessages() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        AppUser visitor = newAccount(UserRole.VISITOR);

        change(admin, visitor.getId(), "{\"role\":\"boss\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Role must be ADMIN or VISITOR"));
        change(admin, 999_999L, "{\"enabled\":false}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("No user with id 999999"));
    }
}
