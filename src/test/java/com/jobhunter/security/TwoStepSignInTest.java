package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.jayway.jsonpath.JsonPath;
import com.jobhunter.security.twostep.Base32;
import com.jobhunter.security.twostep.Totp;
import com.jobhunter.security.twostep.TwoStepService;

import jakarta.servlet.http.Cookie;

/**
 * 2-step verification at sign-in (security test list 3 and 9): after the password nobody is signed in until the
 * right code; old, reused and other accounts' codes fail; each recovery code works once; an admin must set it up
 * before anything else; "Keep me signed in" and "Trust this browser" only after the code; turning it off needs the
 * password and a code. Wrong codes count the same at sign-in and on Account & security, also when sent at once.
 */
class TwoStepSignInTest extends SecurityTestSupport {

    private static final String TWO_STEP_PAGE = "/login/two-step";
    private static final String STEP_API = "/api/sign-in/two-step";

    @Autowired TwoStepService twoStep;

    private record TwoStepAccount(AppUser user, String key, List<String> recoveryCodes) {}

    /** An account with 2-step verification on, as if its owner had scanned the QR code. */
    private TwoStepAccount accountWithTwoStep(UserRole role) {
        AppUser user = newAccount(role);
        String key = twoStep.newSecretKey();
        List<String> recoveryCodes = twoStep.confirmSetup(user.getId(), key, codeAt(key, 0));
        // The setup used the code of this 30-second step: forget it, so the test may type the current code
        AppUser saved = userRepo.findById(user.getId()).orElseThrow();
        saved.setTotpLastStep(0);
        return new TwoStepAccount(userRepo.save(saved), key, recoveryCodes);
    }

    /** What the authenticator app shows now (0), or some 30-second steps earlier (-3) or later. */
    private static String codeAt(String key, int stepsFromNow) {
        return Totp.code(Base32.decode(key), Totp.stepAt(Instant.now()) + stepsFromNow);
    }

    /** A code that is right in no step close to now. */
    private static String wrongCodeFor(String key) {
        for (String candidate : List.of("000000", "111111", "222222")) {
            if (!candidate.equals(codeAt(key, -1)) && !candidate.equals(codeAt(key, 0)) && !candidate.equals(codeAt(key, 1))) {
                return candidate;
            }
        }
        throw new IllegalStateException("unreachable");
    }

    private MvcResult typePassword(MockHttpSession browser, AppUser user, boolean keepMeSignedIn) throws Exception {
        return logInThroughTheForm(browser, user.getUsername(), PASSWORD, keepMeSignedIn);
    }

    private ResultActions typeCode(MockHttpSession browser, String code, boolean trustThisBrowser) throws Exception {
        return mvc.perform(post(STEP_API).session(browser).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\",\"trustThisBrowser\":" + trustThisBrowser + "}"));
    }

    private ResultActions me(MockHttpSession browser) throws Exception {
        return mvc.perform(get("/api/me").session(browser));
    }

    // ------------------------------------------------------------------ the code after the password

    @Test
    void afterThePasswordNobodyIsSignedInUntilTheRightCode() throws Exception {
        TwoStepAccount account = accountWithTwoStep(UserRole.VISITOR);
        MockHttpSession browser = new MockHttpSession();

        MvcResult afterPassword = typePassword(browser, account.user(), false);

        assertThat(afterPassword.getResponse().getRedirectedUrl()).isEqualTo(TWO_STEP_PAGE);
        me(browser).andExpect(status().isUnauthorized());
        mvc.perform(get(STEP_API).session(browser)).andExpect(jsonPath("$.step").value("CODE"));

        typeCode(browser, codeAt(account.key(), 0), false).andExpect(status().isOk()).andExpect(jsonPath("$.next").value("/"));

        me(browser).andExpect(status().isOk()).andExpect(jsonPath("$.username").value(account.user().getUsername()));
    }

    @Test
    void anOldCodeAnotherAccountsCodeAndAReusedCodeAllFail() throws Exception {
        TwoStepAccount account = accountWithTwoStep(UserRole.VISITOR);
        TwoStepAccount other = accountWithTwoStep(UserRole.VISITOR);
        MockHttpSession browser = new MockHttpSession();
        typePassword(browser, account.user(), false);

        typeCode(browser, codeAt(account.key(), -3), false).andExpect(status().isBadRequest());   // 90 seconds old
        typeCode(browser, codeAt(other.key(), 0), false).andExpect(status().isBadRequest());      // another account's
        me(browser).andExpect(status().isUnauthorized());
        String rightCode = codeAt(account.key(), 0);
        typeCode(browser, rightCode, false).andExpect(status().isOk());

        // Somebody who watched the code being typed tries it at once, with the password, on another browser
        MockHttpSession attacker = new MockHttpSession();
        typePassword(attacker, account.user(), false);
        typeCode(attacker, rightCode, false).andExpect(status().isBadRequest());
        me(attacker).andExpect(status().isUnauthorized());
    }

    @Test
    void eachRecoveryCodeWorksOnce() throws Exception {
        TwoStepAccount account = accountWithTwoStep(UserRole.VISITOR);
        String recoveryCode = account.recoveryCodes().get(0);
        assertThat(account.recoveryCodes()).hasSize(10).doesNotHaveDuplicates();
        MockHttpSession firstBrowser = new MockHttpSession();
        typePassword(firstBrowser, account.user(), false);

        typeCode(firstBrowser, recoveryCode.toUpperCase(), false).andExpect(status().isOk());   // capitals do not matter
        me(firstBrowser).andExpect(status().isOk());

        MockHttpSession secondBrowser = new MockHttpSession();
        typePassword(secondBrowser, account.user(), false);
        typeCode(secondBrowser, recoveryCode, false).andExpect(status().isBadRequest());
        me(secondBrowser).andExpect(status().isUnauthorized());
        assertThat(twoStep.status(account.user().getId()).recoveryCodesLeft()).isEqualTo(9);
    }

    @Test
    void fiveWrongCodesSendYouBackToThePassword() throws Exception {
        TwoStepAccount account = accountWithTwoStep(UserRole.VISITOR);
        String wrongCode = wrongCodeFor(account.key());
        MockHttpSession browser = new MockHttpSession();
        typePassword(browser, account.user(), false);

        for (int attempt = 1; attempt <= 4; attempt++) {
            typeCode(browser, wrongCode, false).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.attemptsLeft").value(5 - attempt));
        }
        typeCode(browser, wrongCode, false).andExpect(status().isUnauthorized());

        // Even the right code does not help any more: the password comes first again
        typeCode(browser, codeAt(account.key(), 0), false).andExpect(status().isUnauthorized());
        me(browser).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/account/sign-ins").with(loggedInAs(account.user())))
                .andExpect(jsonPath("$[0].result").value("TWO_STEP_FAILED"));
    }

    @Test
    void keepMeSignedInIsMadeOnlyAfterTheCode() throws Exception {
        TwoStepAccount account = accountWithTwoStep(UserRole.VISITOR);
        MockHttpSession browser = new MockHttpSession();

        MvcResult afterPassword = typePassword(browser, account.user(), true);
        assertThat(afterPassword.getResponse().getCookie("remember-me")).isNull();

        Cookie rememberMe = typeCode(browser, codeAt(account.key(), 0), false).andReturn().getResponse().getCookie("remember-me");
        assertThat(rememberMe).isNotNull();
        mvc.perform(get("/api/me").cookie(rememberMe)).andExpect(status().isOk());
    }

    @Test
    void aTrustedBrowserNeedsOnlyThePasswordNextTime() throws Exception {
        TwoStepAccount account = accountWithTwoStep(UserRole.VISITOR);
        MockHttpSession browser = new MockHttpSession();
        typePassword(browser, account.user(), false);
        Cookie trusted = typeCode(browser, codeAt(account.key(), 0), true).andReturn().getResponse().getCookie("jh-trusted-browser");
        assertThat(trusted).isNotNull();
        assertThat(trusted.isHttpOnly()).isTrue();

        MockHttpSession nextVisit = new MockHttpSession();
        mvc.perform(post("/login").session(nextVisit).cookie(trusted).with(csrf())
                        .param("username", account.user().getUsername()).param("password", PASSWORD))
                .andExpect(redirectedUrl("/"));
        me(nextVisit).andExpect(status().isOk());

        // Another browser without the cookie still has to type a code
        assertThat(typePassword(new MockHttpSession(), account.user(), false).getResponse().getRedirectedUrl())
                .isEqualTo(TWO_STEP_PAGE);
    }

    // ------------------------------------------------------------------ the admin

    @Test
    void anAdminWithoutTwoStepMustSetItUpBeforeAnythingElse() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        MockHttpSession browser = new MockHttpSession();

        MvcResult afterPassword = typePassword(browser, admin, false);

        assertThat(afterPassword.getResponse().getRedirectedUrl()).isEqualTo(TWO_STEP_PAGE);
        mvc.perform(get("/api/admin/users").session(browser)).andExpect(status().isUnauthorized());
        mvc.perform(get(STEP_API).session(browser)).andExpect(jsonPath("$.step").value("SETUP"));
        typeCode(browser, "123456", false).andExpect(status().isBadRequest());     // no way around the setup

        String setup = mvc.perform(post(STEP_API + "/setup").session(browser).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String key = JsonPath.<String>read(setup, "$.key").replace(" ", "");
        mvc.perform(get(STEP_API + "/qr.png").session(browser))
                .andExpect(status().isOk()).andExpect(content().contentType(MediaType.IMAGE_PNG));
        mvc.perform(get("/api/admin/users").session(browser)).andExpect(status().isUnauthorized());

        mvc.perform(post(STEP_API + "/setup/confirm").session(browser).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + codeAt(key, 0) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recoveryCodes.length()").value(10));

        mvc.perform(get("/api/admin/users").session(browser)).andExpect(status().isOk());
        assertThat(userRepo.findById(admin.getId()).orElseThrow().isTotpEnabled()).isTrue();
    }

    @Test
    void anAdminWithTwoStepCannotFinishSigningInWithoutTheCode() throws Exception {
        TwoStepAccount admin = accountWithTwoStep(UserRole.ADMIN);
        MockHttpSession browser = new MockHttpSession();

        typePassword(browser, admin.user(), true);
        mvc.perform(get("/api/admin/users").session(browser)).andExpect(status().isUnauthorized());
        typeCode(browser, wrongCodeFor(admin.key()), false).andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/users").session(browser)).andExpect(status().isUnauthorized());

        typeCode(browser, codeAt(admin.key(), 0), false).andExpect(status().isOk());
        mvc.perform(get("/api/admin/users").session(browser)).andExpect(status().isOk());
    }

    @Test
    void anAdminCannotTurnTwoStepOff() throws Exception {
        TwoStepAccount admin = accountWithTwoStep(UserRole.ADMIN);

        turnOff(loggedInAs(admin.user()), PASSWORD, codeAt(admin.key(), 0)).andExpect(status().isConflict());

        assertThat(userRepo.findById(admin.user().getId()).orElseThrow().isTotpEnabled()).isTrue();
    }

    // ------------------------------------------------------------------ Account & security

    private ResultActions turnOff(RequestPostProcessor signedIn, String password, String code) throws Exception {
        return mvc.perform(post("/api/account/two-step/off").with(signedIn).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"" + password + "\",\"code\":\"" + code + "\"}"));
    }

    @Test
    void aVisitorSetsUpTwoStepWithThePasswordAndAFirstCode() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        MockHttpSession browser = new MockHttpSession();
        typePassword(browser, visitor, false);

        mvc.perform(post("/api/account/two-step/setup").session(browser).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"wrong-password\"}")).andExpect(status().isBadRequest());
        String setup = mvc.perform(post("/api/account/two-step/setup").session(browser).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String key = JsonPath.<String>read(setup, "$.key").replace(" ", "");
        mvc.perform(get("/api/account/two-step/qr.png").session(browser)).andExpect(content().contentType(MediaType.IMAGE_PNG));

        mvc.perform(post("/api/account/two-step/confirm").session(browser).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + codeAt(key, 0) + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.recoveryCodes.length()").value(10));

        mvc.perform(get("/api/account/two-step").session(browser))
                .andExpect(jsonPath("$.on").value(true)).andExpect(jsonPath("$.recoveryCodesLeft").value(10));
        // The next sign-in asks for a code
        assertThat(typePassword(new MockHttpSession(), visitor, false).getResponse().getRedirectedUrl()).isEqualTo(TWO_STEP_PAGE);
    }

    @Test
    void turningTwoStepOffNeedsThePasswordAndACode() throws Exception {
        TwoStepAccount account = accountWithTwoStep(UserRole.VISITOR);
        RequestPostProcessor signedIn = loggedInAs(account.user());

        turnOff(signedIn, "wrong-password", codeAt(account.key(), 0)).andExpect(status().isBadRequest());
        turnOff(signedIn, PASSWORD, wrongCodeFor(account.key())).andExpect(status().isBadRequest());
        turnOff(signedIn, PASSWORD, codeAt(account.key(), 0)).andExpect(status().isOk()).andExpect(jsonPath("$.on").value(false));

        assertThat(typePassword(new MockHttpSession(), account.user(), false).getResponse().getRedirectedUrl()).isEqualTo("/");
    }

    // ------------------------------------------------------------------ guessing codes on Account & security

    private ResultActions newRecoveryCodes(RequestPostProcessor signedIn, String code) throws Exception {
        return mvc.perform(post("/api/account/two-step/recovery-codes").with(signedIn).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"" + PASSWORD + "\",\"code\":\"" + code + "\"}"));
    }

    @Test
    void wrongCodesOnAccountAndSecurityAreLimitedLikeAtSignIn() throws Exception {
        TwoStepAccount account = accountWithTwoStep(UserRole.VISITOR);
        RequestPostProcessor signedIn = loggedInAs(account.user());
        String wrongCode = wrongCodeFor(account.key());
        for (int guess = 1; guess <= TwoStepService.MAX_WRONG_CODES; guess++) {
            turnOff(signedIn, PASSWORD, wrongCode).andExpect(status().isBadRequest());
        }

        // Now not even the right code is checked, neither here nor at sign-in
        turnOff(signedIn, PASSWORD, codeAt(account.key(), 0)).andExpect(status().isTooManyRequests());
        newRecoveryCodes(signedIn, codeAt(account.key(), 0)).andExpect(status().isTooManyRequests());
        assertThat(twoStep.status(account.user().getId()).on()).isTrue();
        MockHttpSession browser = new MockHttpSession();
        typePassword(browser, account.user(), false);
        typeCode(browser, codeAt(account.key(), 0), false).andExpect(status().isUnauthorized());
        me(browser).andExpect(status().isUnauthorized());
        // The owner sees the guesses in his sign-in history
        mvc.perform(get("/api/account/sign-ins").with(signedIn)).andExpect(jsonPath("$[0].result").value("TWO_STEP_FAILED"));
    }

    @Test
    void wrongCodesAtSignInAlsoStopTheCodesOnAccountAndSecurity() throws Exception {
        TwoStepAccount account = accountWithTwoStep(UserRole.VISITOR);
        String wrongCode = wrongCodeFor(account.key());
        // Two sign-ins with 5 wrong codes each (each one ends after its fifth)
        for (int signIn = 1; signIn <= 2; signIn++) {
            MockHttpSession browser = new MockHttpSession();
            typePassword(browser, account.user(), false);
            for (int guess = 1; guess <= TwoStepService.MAX_WRONG_CODES / 2; guess++) typeCode(browser, wrongCode, false);
        }

        newRecoveryCodes(loggedInAs(account.user()), codeAt(account.key(), 0)).andExpect(status().isTooManyRequests());

        assertThat(twoStep.status(account.user().getId()).recoveryCodesLeft()).as("the old recovery codes stay").isEqualTo(10);
    }

    @Test
    void codesGuessedAtTheSameMomentAreAllCounted() throws Exception {
        TwoStepAccount account = accountWithTwoStep(UserRole.VISITOR);
        String wrongCode = wrongCodeFor(account.key());
        int guesses = 2 * TwoStepService.MAX_WRONG_CODES;
        List<Callable<TwoStepService.CodeCheck>> burst = new ArrayList<>();
        for (int guess = 1; guess <= guesses; guess++) burst.add(() -> twoStep.checkCode(account.user().getId(), wrongCode));

        List<TwoStepService.CodeCheck> answers = atTheSameMoment(burst);

        assertThat(answers).filteredOn(answer -> answer == TwoStepService.CodeCheck.WRONG).hasSize(TwoStepService.MAX_WRONG_CODES);
        assertThat(answers).filteredOn(answer -> answer == TwoStepService.CodeCheck.TOO_MANY_WRONG_CODES)
                .hasSize(guesses - TwoStepService.MAX_WRONG_CODES);
        assertThat(twoStep.checkCode(account.user().getId(), codeAt(account.key(), 0)))
                .isEqualTo(TwoStepService.CodeCheck.TOO_MANY_WRONG_CODES);
    }

    @Test
    void aSignInFinishedWithTheCodeEndsWithSignOutEverywhereEvenIfItSendsNothingMore() throws Exception {
        TwoStepAccount account = accountWithTwoStep(UserRole.VISITOR);
        MockHttpSession owner = new MockHttpSession();
        typePassword(owner, account.user(), false);
        typeCode(owner, codeAt(account.key(), 0), false).andExpect(status().isOk());
        MockHttpSession quietBrowser = new MockHttpSession();
        typePassword(quietBrowser, account.user(), false);
        typeCode(quietBrowser, codeAt(account.key(), 1), false).andExpect(status().isOk());   // each code works once

        mvc.perform(post("/api/account/devices/sign-out-everywhere").session(owner).with(csrf()))
                .andExpect(status().isNoContent());

        me(quietBrowser).andExpect(status().isUnauthorized());
        me(owner).andExpect(status().isOk());
    }
}
