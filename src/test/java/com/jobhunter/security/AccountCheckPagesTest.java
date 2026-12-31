package com.jobhunter.security;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * AccountCheckFilter on pages: a login that the admin ended (disabled, demoted) or that began before a password
 * change gets no page any more, only the sign-in page. Static files are not checked. The page layout's own
 * stylesheet opens for everybody (SecurityConfig's public files).
 */
class AccountCheckPagesTest extends SecurityTestSupport {

    private void adminChanges(AppUser user, String json) throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        mvc.perform(patch("/api/admin/users/" + user.getId()).with(loggedInAs(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk());
    }

    @Test
    void aDisabledVisitorsOldLoginGetsTheSignInPageInsteadOfHisPages() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        RequestPostProcessor loginFromBefore = loggedInAs(visitor);
        mvc.perform(get("/jobs").with(loginFromBefore)).andExpect(status().isOk());

        adminChanges(visitor, "{\"enabled\":false}");

        mvc.perform(get("/jobs").with(loginFromBefore)).andExpect(redirectedUrl("/login"));
        mvc.perform(get("/home").with(loginFromBefore)).andExpect(redirectedUrl("/login"));
    }

    @Test
    void aDemotedAdminsOldLoginGetsNoAdminPage() throws Exception {
        AppUser secondAdmin = newAccount(UserRole.ADMIN);
        RequestPostProcessor loginFromBefore = loggedInAs(secondAdmin);   // still says ROLE_ADMIN

        adminChanges(secondAdmin, "{\"role\":\"VISITOR\"}");

        mvc.perform(get("/admin/users").with(loginFromBefore)).andExpect(redirectedUrl("/login"));
    }

    @Test
    void aLoginThatBeganBeforeAPasswordChangeGetsNoPage() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        RequestPostProcessor loginFromBefore = loggedInAs(visitor);

        users.changeOwnPassword(visitor.getId(), PASSWORD, "another-password-2");

        mvc.perform(get("/applications").with(loginFromBefore)).andExpect(redirectedUrl("/login"));
        AppUser changed = userRepo.findById(visitor.getId()).orElseThrow();
        mvc.perform(get("/applications").with(loggedInAs(changed))).andExpect(status().isOk());
    }

    @Test
    void theLayoutsStylesheetsOpenWithoutSigningIn() throws Exception {
        newAccount(UserRole.ADMIN);   // the first start is over
        mvc.perform(get("/account.css")).andExpect(status().isOk());
        mvc.perform(get("/css/app.css")).andExpect(status().isOk());
    }
}
