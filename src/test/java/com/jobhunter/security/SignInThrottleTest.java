package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jobhunter.security.protection.LoginThrottle;
import com.jobhunter.security.protection.SignInGuardFilter;
import com.jobhunter.security.sessions.SignInHistory;
import com.jobhunter.security.sessions.SignInResult;

/**
 * Password guessing at the login form (SignInGuardFilter, LoginThrottle, LoginFailureHandler): after 3 wrong
 * passwords the bot puzzle is needed, after 5 within 15 minutes the account is paused even for the right password,
 * and 20 wrong passwords from one network address make that address wait. One message for every wrong login.
 * The limits hold for requests sent at the same moment, and the password asked again on Account & security and
 * My account counts together with the login form.
 */
@ExtendWith(OutputCaptureExtension.class)
class SignInThrottleTest extends SecurityTestSupport {

    private static final String WRONG_PASSWORD = "wrong-password-1";
    private static final String HOME = "127.0.0.1";
    /** How many requests a script sends at once in the tests below. */
    private static final int BURST = 30;

    @Autowired SignInHistory history;

    /** The login form from this network address, with a solved puzzle or without (puzzle null). */
    private MockHttpServletRequestBuilder loginForm(String login, String password, TestPuzzles.Solved puzzle, String address) {
        MockHttpServletRequestBuilder form = post("/login").with(csrf())
                .param("username", login).param("password", password)
                .with(request -> {
                    request.setRemoteAddr(address);
                    return request;
                });
        if (puzzle != null) {
            form.param(SignInGuardFilter.PUZZLE_FIELD, puzzle.challenge()).param(SignInGuardFilter.PUZZLE_ANSWER_FIELD, puzzle.answer());
        }
        return form;
    }

    /** One try at the login form from this network address, with a solved puzzle or without. */
    private ResultActions logIn(String login, String password, boolean withPuzzle, String address) throws Exception {
        return mvc.perform(loginForm(login, password, withPuzzle ? solvedPuzzle(Duration.ofSeconds(5)) : null, address));
    }

    private ResultActions logIn(String login, String password, boolean withPuzzle) throws Exception {
        return logIn(login, password, withPuzzle, HOME);
    }

    /** The same login form sent by a script many times at once; the answers are the addresses it is sent on to. */
    private List<String> loginBurst(List<MockHttpServletRequestBuilder> forms) throws Exception {
        List<Callable<String>> calls = new ArrayList<>();
        for (MockHttpServletRequestBuilder form : forms) {
            calls.add(() -> mvc.perform(form).andReturn().getResponse().getRedirectedUrl());
        }
        return atTheSameMoment(calls);
    }

    /** How many passwords were checked and wrong for this account: each one is in its sign-in history. */
    private long wrongPasswordsChecked(AppUser account) {
        return history.countSince(account.getId(), SignInResult.WRONG_PASSWORD, Instant.EPOCH);
    }

    /** Five wrong passwords as a person (or a bot that solves puzzles) would type them; the fifth starts the pause. */
    private void fiveWrongPasswords(String login) throws Exception {
        for (int attempt = 1; attempt <= LoginThrottle.PAUSE_AFTER_FAILURES; attempt++) {
            boolean puzzleNeeded = attempt > LoginThrottle.PUZZLE_AFTER_FAILURES;
            String expected = attempt == LoginThrottle.PAUSE_AFTER_FAILURES ? SignInGuardFilter.PAUSED : LoginFailureHandler.WRONG_LOGIN;
            logIn(login, WRONG_PASSWORD, puzzleNeeded).andExpect(unauthenticated()).andExpect(redirectedUrl(expected));
        }
    }

    @Test
    void fiveWrongPasswordsPauseTheAccountEvenForTheRightPassword() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        fiveWrongPasswords(visitor.getUsername());

        logIn(visitor.getUsername(), PASSWORD, true)
                .andExpect(unauthenticated())
                .andExpect(redirectedUrl(SignInGuardFilter.PAUSED));
        assertThat(throttle.pausedUntil(visitor.getId(), Instant.now())).isPresent();
        // The pause is in the account's sign-in history and in the admin's security log
        mvc.perform(get("/api/account/sign-ins").with(loggedInAs(visitor))).andExpect(jsonPath("$[0].result").value("PAUSED"));
        AppUser admin = newAccount(UserRole.ADMIN);
        mvc.perform(get("/api/admin/security-log").param("type", "ACCOUNT_PAUSED").param("user", visitor.getUsername())
                        .with(loggedInAs(admin)))
                .andExpect(jsonPath("$.total").value(1));
    }

    @Test
    void afterThreeWrongPasswordsThePuzzleIsNeeded() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        for (int attempt = 1; attempt <= LoginThrottle.PUZZLE_AFTER_FAILURES; attempt++) {
            logIn(visitor.getUsername(), WRONG_PASSWORD, false).andExpect(redirectedUrl(LoginFailureHandler.WRONG_LOGIN));
        }

        // Without the puzzle even the right password is not checked (and the try is not counted)
        logIn(visitor.getUsername(), PASSWORD, false)
                .andExpect(unauthenticated())
                .andExpect(redirectedUrl(SignInGuardFilter.PUZZLE_NEEDED));
        logIn(visitor.getUsername(), PASSWORD, true).andExpect(authenticated());
    }

    @Test
    void theRightPasswordForgetsTheEarlierMistakes() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        logIn(visitor.getUsername(), WRONG_PASSWORD, false);
        logIn(visitor.getUsername(), WRONG_PASSWORD, false);
        logIn(visitor.getUsername(), PASSWORD, false).andExpect(authenticated());

        logIn(visitor.getUsername(), WRONG_PASSWORD, false);
        logIn(visitor.getUsername(), WRONG_PASSWORD, false);

        // 2 mistakes since the right password: no puzzle is needed yet
        logIn(visitor.getUsername(), PASSWORD, false).andExpect(authenticated());
    }

    @Test
    void theUserNameAndTheEmailCountTogether() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        visitor.setEmail(visitor.getUsername() + "@example.com");
        userRepo.save(visitor);

        for (int attempt = 1; attempt <= 3; attempt++) logIn(visitor.getUsername(), WRONG_PASSWORD, false);
        logIn(visitor.getEmail(), WRONG_PASSWORD, true).andExpect(redirectedUrl(LoginFailureHandler.WRONG_LOGIN));
        logIn(visitor.getEmail().toUpperCase(), WRONG_PASSWORD, true).andExpect(redirectedUrl(SignInGuardFilter.PAUSED));

        logIn(visitor.getUsername(), PASSWORD, true).andExpect(redirectedUrl(SignInGuardFilter.PAUSED));
    }

    @Test
    void aNameWithoutAnAccountIsPausedTheSameWaySoNothingGivesAwayWhichAccountsExist() throws Exception {
        fiveWrongPasswords("nobody-" + System.nanoTime());
    }

    @Test
    void thePauseIsAnsweredNoSoonerThanTheSameTimeForARealAccountAndForANameWithoutOne() throws Exception {
        // Arrange
        AppUser visitor = newAccount(UserRole.VISITOR);

        // Act
        long forTheAccount = millisOfThePausingAnswer(visitor.getUsername());
        long forNobody = millisOfThePausingAnswer("nobody-" + System.nanoTime());

        // Assert
        assertThat(forTheAccount).isGreaterThanOrEqualTo(LoginFailureHandler.PAUSE_ANSWER_TIME.toMillis());
        assertThat(forNobody).isGreaterThanOrEqualTo(LoginFailureHandler.PAUSE_ANSWER_TIME.toMillis());
    }

    /** Four wrong passwords, then how long the fifth one (the one that starts the pause) took to be answered. */
    private long millisOfThePausingAnswer(String login) throws Exception {
        for (int attempt = 1; attempt < LoginThrottle.PAUSE_AFTER_FAILURES; attempt++) {
            logIn(login, WRONG_PASSWORD, attempt > LoginThrottle.PUZZLE_AFTER_FAILURES);
        }
        MockHttpServletRequestBuilder fifth = loginForm(login, WRONG_PASSWORD, solvedPuzzle(Duration.ofSeconds(5)), HOME);
        long started = System.nanoTime();
        mvc.perform(fifth).andExpect(redirectedUrl(SignInGuardFilter.PAUSED));
        return Duration.ofNanos(System.nanoTime() - started).toMillis();
    }

    @Test
    void twentyWrongPasswordsFromOneAddressMakeItWait() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        String busy = "203.0.113.20";
        for (int attempt = 1; attempt <= LoginThrottle.MAX_FAILURES_PER_ADDRESS; attempt++) {
            logIn("guess-" + attempt + "-" + System.nanoTime(), WRONG_PASSWORD, false, busy)
                    .andExpect(redirectedUrl(LoginFailureHandler.WRONG_LOGIN));
        }

        logIn(visitor.getUsername(), PASSWORD, true, busy)
                .andExpect(unauthenticated())
                .andExpect(redirectedUrl(SignInGuardFilter.ADDRESS_BUSY));
        logIn(visitor.getUsername(), PASSWORD, false, "198.51.100.20").andExpect(authenticated());
    }

    @Test
    void thePauseEndsAfter15Minutes() {
        String name = "later-" + System.nanoTime();
        Instant start = Instant.now();
        for (int attempt = 0; attempt < LoginThrottle.PAUSE_AFTER_FAILURES; attempt++) {
            throttle.recordFailure(name, "192.0.2.1", start.plusSeconds(attempt));
        }

        assertThat(throttle.isPaused(name, start.plus(Duration.ofMinutes(14)))).isTrue();
        assertThat(throttle.isPaused(name, start.plus(LoginThrottle.PAUSE).plusSeconds(LoginThrottle.PAUSE_AFTER_FAILURES))).isFalse();
    }

    @Test
    void theAdminSeesAPausedAccountAndCanUnlockIt() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        AppUser visitor = newAccount(UserRole.VISITOR);
        fiveWrongPasswords(visitor.getUsername());

        mvc.perform(get("/api/admin/users/paused").with(loggedInAs(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + visitor.getId() + ")].pausedUntil").exists());
        mvc.perform(post("/api/admin/users/" + visitor.getId() + "/unlock").with(loggedInAs(admin)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pausedUntil").doesNotExist());

        logIn(visitor.getUsername(), PASSWORD, false).andExpect(authenticated());
    }

    @Test
    void theLogNamesOnlyExistingAccountsNeverTheTypedText(CapturedOutput output) throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        String passwordTypedAsName = "my-secret-" + System.nanoTime();

        logIn(passwordTypedAsName, WRONG_PASSWORD, false);
        logIn(visitor.getUsername(), WRONG_PASSWORD, false);

        assertThat(output.getAll())
                .doesNotContain(passwordTypedAsName)
                .contains("Refused login for " + LoginFailureHandler.UNKNOWN_USER_NAME)
                .contains("Refused login for user name \"" + visitor.getUsername() + "\"");
    }

    // ------------------------------------------------------------------ many tries sent at the same moment

    @Test
    void wrongPasswordsSentAtTheSameMomentGetNoMoreChecksThanOneAfterTheOther() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        List<MockHttpServletRequestBuilder> guesses = new ArrayList<>();
        for (int guess = 1; guess <= BURST; guess++) {
            guesses.add(loginForm(visitor.getUsername(), "guess-" + guess + "-xx", solvedPuzzle(Duration.ofSeconds(5)), HOME));
        }

        loginBurst(guesses);

        assertThat(wrongPasswordsChecked(visitor)).isEqualTo(LoginThrottle.PAUSE_AFTER_FAILURES);
        logIn(visitor.getUsername(), PASSWORD, true).andExpect(unauthenticated()).andExpect(redirectedUrl(SignInGuardFilter.PAUSED));
    }

    @Test
    void withoutThePuzzleOnlyThreePasswordsAreCheckedEvenWhenSentAtTheSameMoment() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        List<MockHttpServletRequestBuilder> guesses = new ArrayList<>();
        for (int guess = 1; guess <= BURST; guess++) guesses.add(loginForm(visitor.getUsername(), "guess-" + guess + "-xx", null, HOME));

        loginBurst(guesses);

        assertThat(wrongPasswordsChecked(visitor)).isEqualTo(LoginThrottle.PUZZLE_AFTER_FAILURES);
        logIn(visitor.getUsername(), PASSWORD, false).andExpect(unauthenticated()).andExpect(redirectedUrl(SignInGuardFilter.PUZZLE_NEEDED));
    }

    @Test
    void wrongPasswordsFromOneAddressSentAtTheSameMomentStopAtTwenty() throws Exception {
        String busy = "203.0.113.40";
        List<MockHttpServletRequestBuilder> guesses = new ArrayList<>();
        for (int guess = 1; guess <= 2 * LoginThrottle.MAX_FAILURES_PER_ADDRESS; guess++) {
            guesses.add(loginForm("made-up-" + guess + "-" + System.nanoTime(), WRONG_PASSWORD, null, busy));
        }

        List<String> answers = loginBurst(guesses);

        assertThat(answers).filteredOn(LoginFailureHandler.WRONG_LOGIN::equals).hasSize(LoginThrottle.MAX_FAILURES_PER_ADDRESS);
        assertThat(answers).filteredOn(SignInGuardFilter.ADDRESS_BUSY::equals).hasSize(LoginThrottle.MAX_FAILURES_PER_ADDRESS);
    }

    // ------------------------------------------------------------------ the password asked again on the account pages

    private ResultActions startTwoStepSetup(AppUser user, String password) throws Exception {
        return mvc.perform(post("/api/account/two-step/setup").with(loggedInAs(user)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"" + password + "\"}"));
    }

    private ResultActions changePassword(AppUser user, String currentPassword) throws Exception {
        return mvc.perform(post("/api/account/password").with(loggedInAs(user)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + currentPassword + "\",\"newPassword\":\"brand-new-pass-9\"}"));
    }

    @Test
    void wrongPasswordsOnTheAccountPagesCountTogetherWithTheLoginForm() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        for (int attempt = 1; attempt <= LoginThrottle.PUZZLE_AFTER_FAILURES; attempt++) logIn(visitor.getUsername(), WRONG_PASSWORD, false);
        changePassword(visitor, WRONG_PASSWORD).andExpect(status().isBadRequest());           // the 4th wrong password

        // The 5th, on Account & security, pauses the account: from now on no password is checked anywhere
        startTwoStepSetup(visitor, WRONG_PASSWORD).andExpect(status().isTooManyRequests());
        startTwoStepSetup(visitor, PASSWORD).andExpect(status().isTooManyRequests());
        changePassword(visitor, PASSWORD).andExpect(status().isTooManyRequests());
        logIn(visitor.getUsername(), PASSWORD, true).andExpect(unauthenticated()).andExpect(redirectedUrl(SignInGuardFilter.PAUSED));

        assertThat(userRepo.findById(visitor.getId()).orElseThrow().getPasswordHash()).as("password unchanged").isEqualTo(PASSWORD_HASH);
        mvc.perform(get("/api/account/sign-ins").with(loggedInAs(visitor)))
                .andExpect(jsonPath("$[0].result").value("PAUSED"))
                .andExpect(jsonPath("$[1].result").value("WRONG_PASSWORD"));
    }

    @Test
    void passwordsGuessedAtTheSameMomentOnTheAccountPagesAreAllCounted() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        List<Callable<Integer>> guesses = new ArrayList<>();
        for (int guess = 1; guess <= BURST; guess++) {
            String guessed = "guess-" + guess + "-xx";
            guesses.add(() -> startTwoStepSetup(visitor, guessed).andReturn().getResponse().getStatus());
        }

        List<Integer> answers = atTheSameMoment(guesses);

        assertThat(wrongPasswordsChecked(visitor)).isEqualTo(LoginThrottle.PAUSE_AFTER_FAILURES);
        assertThat(answers).filteredOn(answer -> answer == 400).hasSize(LoginThrottle.PAUSE_AFTER_FAILURES - 1);
        startTwoStepSetup(visitor, PASSWORD).andExpect(status().isTooManyRequests());
    }
}
