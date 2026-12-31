package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.jobhunter.security.protection.PasswordPolicy;

import jakarta.servlet.http.Cookie;

/**
 * My account: a user sees and changes his own name, e-mail and password. A password change signs out his other
 * devices (their sessions and their "Keep me signed in" cookies), but the browser that made it stays signed in.
 */
class MyAccountTest extends SecurityTestSupport {

    private static final String NEW_PASSWORD = "brand-new-pass-9";

    private ResultActions changeDetails(RequestPostProcessor login, String json) throws Exception {
        return mvc.perform(put("/api/account").with(login).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions changePassword(RequestPostProcessor login, String json) throws Exception {
        return mvc.perform(post("/api/account/password").with(login).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private static String passwordJson(String currentPassword, String newPassword) {
        return "{\"currentPassword\":\"" + currentPassword + "\",\"newPassword\":\"" + newPassword + "\"}";
    }

    @Test
    void aUserSeesHisOwnAccount() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        mvc.perform(get("/api/account").with(loggedInAs(visitor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value(visitor.getUsername()))
                .andExpect(jsonPath("$.displayName").value(visitor.getDisplayName()))
                .andExpect(jsonPath("$.role").value("VISITOR"))
                .andExpect(jsonPath("$.googleLinked").value(false))
                .andExpect(jsonPath("$.hasPassword").value(true))
                .andExpect(jsonPath("$.mustChangePassword").value(false))
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    @Test
    void theAccountPagesNeedALogin() throws Exception {
        newAccount(UserRole.ADMIN);   // setup is done, so the first-start redirect is not involved

        mvc.perform(get("/api/account")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/account/password").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(passwordJson(PASSWORD, NEW_PASSWORD))).andExpect(status().isUnauthorized());
        mvc.perform(get("/change-password")).andExpect(status().is3xxRedirection());
    }

    @Test
    void aUserChangesHisNameAndEmail() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        String email = visitor.getUsername() + "@example.com";

        changeDetails(loggedInAs(visitor), "{\"displayName\":\"  Priya Sharma \",\"email\":\"" + email.toUpperCase() + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Priya Sharma"))
                .andExpect(jsonPath("$.email").value(email));

        AppUser saved = userRepo.findById(visitor.getId()).orElseThrow();
        assertThat(saved.getEmail()).isEqualTo(email);
        assertThat(saved.isEmailChangedByHand()).as("typed by hand: never used to link Google").isTrue();
    }

    @Test
    void anEmptyEmailRemovesItAndAnEmptyNameFallsBackToTheUsername() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        changeDetails(loggedInAs(visitor), "{\"displayName\":\"Asha\",\"email\":\"" + visitor.getUsername() + "@example.com\"}");

        changeDetails(loggedInAs(visitor), "{\"displayName\":\"\",\"email\":\"\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value(visitor.getUsername()))
                .andExpect(jsonPath("$.email").doesNotExist());

        assertThat(userRepo.findById(visitor.getId()).orElseThrow().getEmail()).isNull();
    }

    @Test
    void anEmailThatAnotherAccountUsesIsRefused() throws Exception {
        AppUser owner = newAccount(UserRole.VISITOR);
        owner.setEmail(owner.getUsername() + "@example.com");
        userRepo.save(owner);
        AppUser other = newAccount(UserRole.VISITOR);

        changeDetails(loggedInAs(other), "{\"displayName\":\"Other\",\"email\":\"" + owner.getEmail() + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Another account already uses this e-mail"));

        assertThat(userRepo.findById(other.getId()).orElseThrow().getEmail()).isNull();
        assertThat(userRepo.findById(owner.getId()).orElseThrow().getEmail()).isEqualTo(owner.getEmail());
    }

    @Test
    void aBadEmailGetsAClearMessage() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        changeDetails(loggedInAs(visitor), "{\"displayName\":\"Ravi\",\"email\":\"ravi-at-example\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Enter a valid e-mail address, or leave it empty"));
    }

    @Test
    void changingThePasswordNeedsTheRightCurrentPassword() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        changePassword(loggedInAs(visitor), "{\"newPassword\":\"" + NEW_PASSWORD + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Type your current password"));
        changePassword(loggedInAs(visitor), passwordJson("not-my-password", NEW_PASSWORD))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Your current password is not correct"));

        AppUser unchanged = userRepo.findById(visitor.getId()).orElseThrow();
        assertThat(unchanged.getPasswordHash()).isEqualTo(PASSWORD_HASH);
        assertThat(unchanged.getPasswordVersion()).isZero();
    }

    @Test
    void theNewPasswordMustBeLongEnoughAndReallyNew() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        changePassword(loggedInAs(visitor), passwordJson(PASSWORD, "short"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(PasswordPolicy.TOO_SHORT));
        changePassword(loggedInAs(visitor), passwordJson(PASSWORD, PASSWORD))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Choose a new password that is different from the current one"));
    }

    @Test
    void afterAChangeOnlyTheNewPasswordLogsIn() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        changePassword(loggedInAs(visitor), passwordJson(PASSWORD, NEW_PASSWORD)).andExpect(status().isOk());

        mvc.perform(formLogin("/login").user(visitor.getUsername()).password(PASSWORD)).andExpect(unauthenticated());
        mvc.perform(formLogin("/login").user(visitor.getUsername()).password(NEW_PASSWORD)).andExpect(authenticated());
    }

    @Test
    void aPasswordChangeSignsOutTheOtherDevicesButNotThisOne() throws Exception {
        // Arrange: signed in on a laptop, and on a phone with "Keep me signed in"
        AppUser visitor = newAccount(UserRole.VISITOR);
        MockHttpSession laptop = new MockHttpSession();
        logInThroughTheForm(laptop, visitor.getUsername(), PASSWORD, false);
        MockHttpSession phone = new MockHttpSession();
        Cookie phoneKeepMeSignedIn = logInThroughTheForm(phone, visitor.getUsername(), PASSWORD, true)
                .getResponse().getCookie("remember-me");
        mvc.perform(get("/api/me").session(phone)).andExpect(status().isOk());
        mvc.perform(get("/api/me").cookie(phoneKeepMeSignedIn)).andExpect(status().isOk());

        // Act: the password is changed on the laptop
        mvc.perform(post("/api/account/password").session(laptop).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(passwordJson(PASSWORD, NEW_PASSWORD)))
                .andExpect(status().isOk());

        // Assert: the laptop stays signed in; the phone's session and its "Keep me signed in" cookie stop working
        mvc.perform(get("/api/me").session(laptop)).andExpect(status().isOk());
        mvc.perform(get("/api/me").session(phone)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me").cookie(phoneKeepMeSignedIn)).andExpect(status().isUnauthorized());
    }

    @Test
    void aGoogleAccountWithoutAPasswordSetsItsFirstOne() throws Exception {
        AppUser googleUser = newAccount(UserRole.VISITOR);
        googleUser.setGoogleSubject("google-sub-first-password-" + googleUser.getId());
        googleUser.setPasswordHash(null);
        userRepo.save(googleUser);
        mvc.perform(get("/api/account").with(loggedInWithGoogleAs(googleUser)))
                .andExpect(jsonPath("$.googleLinked").value(true))
                .andExpect(jsonPath("$.hasPassword").value(false));

        // No current password to give: the account never had one
        changePassword(loggedInWithGoogleAs(googleUser), "{\"newPassword\":\"" + NEW_PASSWORD + "\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasPassword").value(true));

        mvc.perform(formLogin("/login").user(googleUser.getUsername()).password(NEW_PASSWORD))
                .andExpect(authenticated().withUsername(googleUser.getUsername()));
    }
}
