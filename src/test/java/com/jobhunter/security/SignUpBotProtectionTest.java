package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.jobhunter.security.protection.PuzzleService;
import com.jobhunter.security.protection.SignUpGuard;

/**
 * The sign-up form against bots, with no outside service (SignUpGuard, PuzzleService): the bot puzzle, the hidden
 * honeypot field, the minimum time a form is open, and at most 5 sign-ups per hour from one network address.
 */
class SignUpBotProtectionTest extends SecurityTestSupport {

    @BeforeEach
    void anAdminExists() {
        newAccount(UserRole.ADMIN);
    }

    private ResultActions register(String json, String address) throws Exception {
        return mvc.perform(post("/api/register").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json)
                .with(request -> {
                    request.setRemoteAddr(address);
                    return request;
                }));
    }

    private ResultActions register(String json) throws Exception {
        return register(json, "127.0.0.1");
    }

    private static String email(String name) {
        return name + System.nanoTime() % 1000000 + "@example.com";
    }

    private String formWith(TestPuzzles.Solved puzzle, String email) {
        return TestPuzzles.signUpJson("Bot Or Not", email, PASSWORD, puzzle, null);
    }

    @Test
    void aFormWithoutThePuzzleIsRefused() throws Exception {
        String address = email("no-puzzle");

        register(formWith(null, address))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(SignUpGuard.PUZZLE_MISSING));
        assertThat(userRepo.findByEmailIgnoreCase(address)).isEmpty();
    }

    @Test
    void aWrongOrMadeUpAnswerIsRefused() throws Exception {
        PuzzleService.Puzzle puzzle = puzzles.newPuzzle(Instant.now().minusSeconds(10));
        TestPuzzles.Solved wrongNumber = new TestPuzzles.Solved(puzzle.challenge(), TestPuzzles.wrongAnswer(puzzle));
        // A bot that writes its own challenge (an easier one: 0 zero bits) cannot sign it
        String[] parts = puzzle.challenge().split("\\.");
        String madeUp = parts[0] + "." + parts[1] + ".0." + parts[3] + "." + parts[4];
        TestPuzzles.Solved madeUpChallenge = new TestPuzzles.Solved(madeUp, "0");

        register(formWith(wrongNumber, email("wrong"))).andExpect(status().isBadRequest());
        register(formWith(madeUpChallenge, email("made-up"))).andExpect(status().isBadRequest());
    }

    @Test
    void aSolvedPuzzleWorksOnlyOnce() throws Exception {
        TestPuzzles.Solved solved = solvedPuzzle(Duration.ofSeconds(10));

        register(formWith(solved, email("first"))).andExpect(status().isCreated());
        register(formWith(solved, email("second")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(SignUpGuard.PUZZLE_MISSING));
    }

    @Test
    void anExpiredPuzzleIsRefused() throws Exception {
        TestPuzzles.Solved solved = solvedPuzzle(PuzzleService.VALID_FOR.plusMinutes(1));

        register(formWith(solved, email("expired"))).andExpect(status().isBadRequest());
    }

    @Test
    void aFilledInHoneypotIsRefused() throws Exception {
        String honeypotEmail = email("honeypot");
        String json = formWith(solvedPuzzle(Duration.ofSeconds(10)), honeypotEmail)
                .replace("\"website\":\"\"", "\"website\":\"http://cheap-pills.example\"");

        register(json)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(SignUpGuard.NOT_ACCEPTED));
        assertThat(userRepo.findByEmailIgnoreCase(honeypotEmail)).isEmpty();
    }

    @Test
    void aFormSentWithinTwoSecondsOfOpeningThePageIsRefused() throws Exception {
        String address = email("too-fast");

        // The puzzle keeps whole seconds, so "1 second ago" is at most 2 seconds before the form arrives
        register(formWith(solvedPuzzle(Duration.ofSeconds(1)), address))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(SignUpGuard.NOT_ACCEPTED));
        assertThat(userRepo.findByEmailIgnoreCase(address)).isEmpty();
    }

    @Test
    void theSixthSignUpWithinAnHourFromOneAddressIsRefused() throws Exception {
        String address = "203.0.113.7";
        for (int i = 1; i <= SignUpGuard.MAX_SIGN_UPS_PER_HOUR; i++) {
            register(signUpJson("Person " + i, email("person"), PASSWORD), address).andExpect(status().isCreated());
        }

        String sixth = email("sixth");
        register(signUpJson("Person 6", sixth, PASSWORD), address)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error").value(SignUpGuard.TOO_MANY_SIGN_UPS));
        assertThat(userRepo.findByEmailIgnoreCase(sixth)).isEmpty();
        // Somebody on another network is not affected
        register(signUpJson("Other", email("other"), PASSWORD), "198.51.100.9").andExpect(status().isCreated());
    }

    @Test
    void mistakesInTheFormDoNotCountAsSignUpsAndKeepThePuzzle() throws Exception {
        TestPuzzles.Solved solved = solvedPuzzle(Duration.ofSeconds(10));
        String address = email("typo");
        for (int i = 0; i < SignUpGuard.MAX_SIGN_UPS_PER_HOUR + 1; i++) {
            register(TestPuzzles.signUpJson("Typo", address, "too-short", solved, null)).andExpect(status().isBadRequest());
        }

        // The same puzzle still works once the password is right, and the address was not blocked
        register(TestPuzzles.signUpJson("Typo", address, PASSWORD, solved, null)).andExpect(status().isCreated());
    }

    @Test
    void thePageGetsANewSignedPuzzleWithoutSigningIn() throws Exception {
        mvc.perform(get("/api/auth/puzzle"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.zeroBits").value(PuzzleService.ZERO_BITS))
                .andExpect(jsonPath("$.challenge").value(startsWith("v1.")));
    }
}
