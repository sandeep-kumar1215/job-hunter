package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;

import com.jayway.jsonpath.JsonPath;
import com.jobhunter.security.sessions.RememberMeTokenRepository;
import com.jobhunter.security.twostep.Base32;
import com.jobhunter.security.twostep.Totp;

import jakarta.servlet.http.Cookie;

/**
 * Turning 2-step verification on (twostep/TwoStepAccountController): every login made with the password alone
 * ends, the other sessions and every "Keep me signed in" cookie (this browser's too); the session of the browser
 * that typed the code stays signed in.
 */
class TwoStepEndsOtherLoginsTest extends SecurityTestSupport {

    @Autowired RememberMeTokenRepository tokens;

    private void signIn(MockHttpSession browser, AppUser user) throws Exception {
        logInThroughTheForm(browser, user.getUsername(), PASSWORD, true);
        mvc.perform(get("/api/me").session(browser)).andExpect(status().isOk());   // the device list knows it now
    }

    private void turnOnTwoStep(MockHttpSession browser) throws Exception {
        String setup = mvc.perform(post("/api/account/two-step/setup").session(browser).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String key = JsonPath.<String>read(setup, "$.key").replace(" ", "");
        String code = Totp.code(Base32.decode(key), Totp.stepAt(Instant.now()));
        mvc.perform(post("/api/account/two-step/confirm").session(browser).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void turningTwoStepOnEndsTheOtherSessionsAndKeepMeSignedInCookies() throws Exception {
        // Arrange: a phone and the laptop that turns 2-step verification on, both with "Keep me signed in"
        AppUser visitor = newAccount(UserRole.VISITOR);
        MockHttpSession phone = new MockHttpSession();
        Cookie phoneCookie = logInThroughTheForm(phone, visitor.getUsername(), PASSWORD, true)
                .getResponse().getCookie("remember-me");
        mvc.perform(get("/api/me").session(phone)).andExpect(status().isOk());
        MockHttpSession laptop = new MockHttpSession();
        signIn(laptop, visitor);
        assertThat(tokens.findByUserIdOrderByLastUsedDesc(visitor.getId())).hasSize(2);

        // Act
        turnOnTwoStep(laptop);

        // Assert
        mvc.perform(get("/api/me").session(laptop)).andExpect(status().isOk());
        mvc.perform(get("/api/me").session(phone)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me").cookie(phoneCookie)).andExpect(status().isUnauthorized());
        assertThat(tokens.findByUserIdOrderByLastUsedDesc(visitor.getId())).isEmpty();
    }
}
