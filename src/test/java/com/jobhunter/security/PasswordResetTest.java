package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

import jakarta.servlet.http.Cookie;

/**
 * Admin -> Users -> Reset password, the way back in for a user who forgot his password (the app sends no e-mails):
 * the admin gets a strong temporary password once, the user is signed out everywhere, and after his next login he
 * must choose his own password before he can do anything else.
 */
class PasswordResetTest extends SecurityTestSupport {

    /** Four groups of four from the 31 characters that cannot be mixed up (AppUserService.TEMPORARY_PASSWORD_LETTERS). */
    private static final String TEMPORARY_PASSWORD_PATTERN = "[a-hj-km-np-z2-9]{4}(-[a-hj-km-np-z2-9]{4}){3}";
    private static final String OWN_NEW_PASSWORD = "my-own-choice-5";

    @Autowired PasswordEncoder passwordEncoder;

    private ResultActions reset(AppUser admin, AppUser user) throws Exception {
        return mvc.perform(post("/api/admin/users/" + user.getId() + "/reset-password").with(loggedInAs(admin)).with(csrf()));
    }

    private String temporaryPasswordFrom(ResultActions answer) throws Exception {
        MvcResult result = answer.andExpect(status().isOk()).andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.temporaryPassword");
    }

    @Test
    void theAdminGetsAStrongTemporaryPasswordThatIsStoredOnlyAsAHash() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        AppUser visitor = newAccount(UserRole.VISITOR);

        String temporaryPassword = temporaryPasswordFrom(reset(admin, visitor));
        String secondReset = temporaryPasswordFrom(reset(admin, visitor));

        assertThat(temporaryPassword).matches(TEMPORARY_PASSWORD_PATTERN);
        assertThat(secondReset).isNotEqualTo(temporaryPassword);
        AppUser saved = userRepo.findById(visitor.getId()).orElseThrow();
        assertThat(saved.getPasswordHash()).doesNotContain(secondReset);
        assertThat(passwordEncoder.matches(secondReset, saved.getPasswordHash())).isTrue();
        assertThat(saved.mustChangePassword()).isTrue();
    }

    @Test
    void theUsersListShowsThatTheUserMustChooseANewPasswordButNeverThePassword() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        AppUser visitor = newAccount(UserRole.VISITOR);
        temporaryPasswordFrom(reset(admin, visitor));
        String visitorRow = "$.items[?(@.id == " + visitor.getId() + ")]";

        mvc.perform(get("/api/admin/users").with(loggedInAs(admin)))
                .andExpect(jsonPath(visitorRow + ".mustChangePassword").value(true))
                .andExpect(jsonPath("$.items[0].temporaryPassword").doesNotExist())
                .andExpect(jsonPath("$.items[0].passwordHash").doesNotExist());
    }

    @Test
    void aResetSignsTheUserOutEverywhere() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        AppUser visitor = newAccount(UserRole.VISITOR);
        MockHttpSession laptop = new MockHttpSession();
        Cookie keepMeSignedIn = logInThroughTheForm(laptop, visitor.getUsername(), PASSWORD, true)
                .getResponse().getCookie("remember-me");
        mvc.perform(get("/api/me").session(laptop)).andExpect(status().isOk());

        temporaryPasswordFrom(reset(admin, visitor));

        mvc.perform(get("/api/me").session(laptop)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me").cookie(keepMeSignedIn)).andExpect(status().isUnauthorized());
        mvc.perform(formLogin("/login").user(visitor.getUsername()).password(PASSWORD)).andExpect(unauthenticated());
    }

    @Test
    void afterAResetTheUserMustChooseHisOwnPasswordBeforeAnythingElse() throws Exception {
        // Arrange: the admin resets, the user logs in with the temporary password
        AppUser admin = newAccount(UserRole.ADMIN);
        AppUser visitor = newAccount(UserRole.VISITOR);
        String temporaryPassword = temporaryPasswordFrom(reset(admin, visitor));
        MockHttpSession browser = new MockHttpSession();
        logInThroughTheForm(browser, visitor.getUsername(), temporaryPassword, false);

        // Assert: the dashboard sends him to the change-password page, the API says why; that page's calls work
        mvc.perform(get("/").session(browser)).andExpect(redirectedUrl(PasswordChangeFilter.CHANGE_PASSWORD_PAGE));
        mvc.perform(get("/api/skills").session(browser))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(JsonSecurityErrors.CHOOSE_NEW_PASSWORD));
        mvc.perform(get("/api/me").session(browser)).andExpect(status().isOk());
        mvc.perform(get("/api/account").session(browser)).andExpect(jsonPath("$.mustChangePassword").value(true));
        mvc.perform(get("/api/site/contact").session(browser)).andExpect(status().isOk());   // the page's footer

        // Act: he chooses his own password (the "current" one is the temporary password)
        mvc.perform(post("/api/account/password").session(browser).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + temporaryPassword + "\",\"newPassword\":\"" + OWN_NEW_PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(false));

        // Assert: the app works again in this browser, and only his own password logs in from now on
        mvc.perform(get("/home").session(browser)).andExpect(status().isOk());       // "/" sends him to /home again
        mvc.perform(get("/api/skills").session(browser)).andExpect(status().isOk());
        mvc.perform(formLogin("/login").user(visitor.getUsername()).password(temporaryPassword)).andExpect(unauthenticated());
        mvc.perform(formLogin("/login").user(visitor.getUsername()).password(OWN_NEW_PASSWORD)).andExpect(authenticated());
    }

    @Test
    void aGoogleOnlyAccountCanGetAPasswordThisWayToo() throws Exception {
        // For somebody who lost access to his Google account
        AppUser admin = newAccount(UserRole.ADMIN);
        AppUser googleUser = newAccount(UserRole.VISITOR);
        googleUser.setGoogleSubject("google-sub-reset-" + googleUser.getId());
        googleUser.setPasswordHash(null);
        userRepo.save(googleUser);

        String temporaryPassword = temporaryPasswordFrom(reset(admin, googleUser));

        mvc.perform(formLogin("/login").user(googleUser.getUsername()).password(temporaryPassword))
                .andExpect(authenticated().withUsername(googleUser.getUsername()));
    }

    @Test
    void anAdminCannotResetHisOwnPasswordHere() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);

        reset(admin, admin)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("You cannot reset your own password here: change it in My account"));

        AppUser unchanged = userRepo.findById(admin.getId()).orElseThrow();
        assertThat(unchanged.getPasswordHash()).isEqualTo(PASSWORD_HASH);
        assertThat(unchanged.mustChangePassword()).isFalse();
    }

    @Test
    void aVisitorCannotResetAnybodysPassword() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        AppUser otherVisitor = newAccount(UserRole.VISITOR);

        reset(visitor, otherVisitor)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(JsonSecurityErrors.NOT_ALLOWED));

        assertThat(userRepo.findById(otherVisitor.getId()).orElseThrow().getPasswordHash()).isEqualTo(PASSWORD_HASH);
    }

    @Test
    void resettingAnUnknownUserGetsAClearMessage() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);

        mvc.perform(post("/api/admin/users/999999/reset-password").with(loggedInAs(admin)).with(csrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("No user with id 999999"));
    }
}
