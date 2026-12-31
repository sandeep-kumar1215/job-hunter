package com.jobhunter.security;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * AccountCheckFilter: a login made before the admin changed the account, or before its password changed,
 * must stop working at once,
 * whatever spelling of the address the request uses.
 */
class AccountCheckTest extends SecurityTestSupport {

    /** "%61" is an encoded "a": Spring decodes it, so /%61pi/admin/users still reaches /api/admin/users. */
    private static final String ENCODED_ADMIN_USERS = "/%61pi/admin/users";
    private static final String ENCODED_ME = "/%61pi/me";

    private void adminChanges(AppUser user, String json) throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        mvc.perform(patch("/api/admin/users/" + user.getId()).with(loggedInAs(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk());
    }

    @Test
    void aDemotedAdminCannotUseHisOldLoginThroughAnEncodedAddress() throws Exception {
        AppUser secondAdmin = newAccount(UserRole.ADMIN);
        RequestPostProcessor loginFromBefore = loggedInAs(secondAdmin);   // still says ROLE_ADMIN
        mvc.perform(get(URI.create(ENCODED_ADMIN_USERS)).with(loginFromBefore)).andExpect(status().isOk());

        adminChanges(secondAdmin, "{\"role\":\"VISITOR\"}");

        mvc.perform(get(URI.create(ENCODED_ADMIN_USERS)).with(loginFromBefore)).andExpect(status().isUnauthorized());
    }

    @Test
    void aDisabledVisitorCannotUseHisOldLoginThroughAnEncodedAddress() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        RequestPostProcessor loginFromBefore = loggedInAs(visitor);

        adminChanges(visitor, "{\"enabled\":false}");

        mvc.perform(get(URI.create(ENCODED_ME)).with(loginFromBefore)).andExpect(status().isUnauthorized());
    }

    @Test
    void aPasswordLoginEndsWhenTheAccountBecomesGoogleOnly() throws Exception {
        // Happens when Google proves who owns the account's e-mail (see GoogleSignInTest): the password is dropped
        AppUser visitor = newAccount(UserRole.VISITOR);
        RequestPostProcessor passwordLogin = loggedInAs(visitor);
        mvc.perform(get("/api/me").with(passwordLogin)).andExpect(status().isOk());

        visitor.setGoogleSubject("google-sub-" + visitor.getId());
        visitor.setPasswordHash(null);
        userRepo.save(visitor);

        mvc.perform(get("/api/me").with(passwordLogin)).andExpect(status().isUnauthorized());
    }

    @Test
    void anAccountWithoutPasswordThatIsNotLinkedToGoogleKeepsItsLogin() throws Exception {
        // Test helpers of other features save accounts without a password; only the Google case above counts
        AppUser visitor = newAccount(UserRole.VISITOR);
        visitor.setPasswordHash(null);
        userRepo.save(visitor);

        mvc.perform(get("/api/me").with(loggedInAs(visitor))).andExpect(status().isOk());
    }

    @Test
    void aLoginThatBeganBeforeAPasswordChangeEnds() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        RequestPostProcessor loginFromBefore = loggedInAs(visitor);      // remembers password version 0
        mvc.perform(get("/api/me").with(loginFromBefore)).andExpect(status().isOk());

        users.changeOwnPassword(visitor.getId(), PASSWORD, "another-password-2");

        mvc.perform(get(URI.create(ENCODED_ME)).with(loginFromBefore)).andExpect(status().isUnauthorized());
        AppUser changed = userRepo.findById(visitor.getId()).orElseThrow();
        mvc.perform(get("/api/me").with(loggedInAs(changed))).andExpect(status().isOk());   // a login made after it
    }
}
