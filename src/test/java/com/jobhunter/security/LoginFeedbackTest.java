package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;

/**
 * What the login page is told after a failed login (LoginFailureHandler, messages in auth.js): a clear reason,
 * but never which of username and password was wrong, and "disabled" only for somebody who knows the password.
 * (A cancelled "Continue with Google" is in GoogleSignInTest, which has a Google client configured.)
 */
class LoginFeedbackTest extends SecurityTestSupport {

    private static final String WRONG_PASSWORD = "wrong-password-1";

    private static OAuth2AuthenticationException googleError(String errorCode) {
        return new OAuth2AuthenticationException(new OAuth2Error(errorCode));
    }

    @Test
    void aWrongPasswordAndAnUnknownUsernameGetTheSameMessage() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        mvc.perform(formLogin("/login").user(visitor.getUsername()).password(WRONG_PASSWORD))
                .andExpect(unauthenticated())
                .andExpect(redirectedUrl(LoginFailureHandler.WRONG_LOGIN));
        mvc.perform(formLogin("/login").user("nobody-" + System.nanoTime()).password(PASSWORD))
                .andExpect(unauthenticated())
                .andExpect(redirectedUrl(LoginFailureHandler.WRONG_LOGIN));
    }

    @Test
    void aDisabledAccountIsOnlyNamedAfterTheRightPassword() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        visitor.setEnabled(false);
        userRepo.save(visitor);

        // A stranger who only guesses the username learns nothing
        mvc.perform(formLogin("/login").user(visitor.getUsername()).password(WRONG_PASSWORD))
                .andExpect(unauthenticated())
                .andExpect(redirectedUrl(LoginFailureHandler.WRONG_LOGIN));
        // The owner hears why he cannot get in
        mvc.perform(formLogin("/login").user(visitor.getUsername()).password(PASSWORD))
                .andExpect(unauthenticated())
                .andExpect(redirectedUrl(LoginFailureHandler.DISABLED));
    }

    @Test
    void googleRefusalsGetTheirOwnMessages() {
        assertThat(LoginFailureHandler.pageFor(googleError(GoogleUserService.ACCOUNT_DISABLED)))
                .isEqualTo(LoginFailureHandler.DISABLED);
        assertThat(LoginFailureHandler.pageFor(googleError(GoogleUserService.ACCOUNT_NOT_ALLOWED)))
                .isEqualTo(LoginFailureHandler.GOOGLE_REFUSED);
        assertThat(LoginFailureHandler.pageFor(googleError("access_denied")))
                .as("cancelled at Google").isEqualTo(LoginFailureHandler.GOOGLE_FAILED);
    }

    @Test
    void theLoginPageSaysWhatToDoAboutAForgottenPassword() throws Exception {
        mvc.perform(get("/login.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Forgot your password? Ask the admin to reset it.")));
    }

    @Test
    void thePauseMessageDoesNotTellWhetherTheTypedNameHasAnAccount() throws Exception {
        String script = mvc.perform(get("/auth.js")).andReturn().getResponse().getContentAsString();

        String paused = script.substring(script.indexOf("['paused'"), script.indexOf("['wait'"));

        assertThat(paused).contains("this e-mail or user name").doesNotContain("your password").doesNotContain("your account");
    }

    @Test
    void theLoginPageHasAMessageForEveryCode() throws Exception {
        // auth.js turns the code after "?error=" into the message; an unknown code shows the "wrong login" one
        for (String page : new String[] {LoginFailureHandler.DISABLED, LoginFailureHandler.GOOGLE_FAILED,
                LoginFailureHandler.GOOGLE_REFUSED}) {
            String code = page.substring(page.indexOf('=') + 1);
            mvc.perform(get("/auth.js")).andExpect(content().string(containsString("'" + code + "'")));
        }
    }
}
