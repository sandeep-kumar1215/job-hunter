package com.jobhunter.security;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.security.protection.LoginThrottle;
import com.jobhunter.security.protection.PuzzleService;
import com.jobhunter.security.protection.SignUpGuard;
import com.jobhunter.security.protection.SignUpMode;
import com.jobhunter.security.protection.SignUpSettings;

/**
 * Shared set-up for the security tests: the whole app on a throw-away in-memory database, MockMvc with the
 * Spring Security filters, and helpers to create accounts and to log in. The test classes share one Spring context
 * (same settings), so every account gets a new name and tests never collide.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:security-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml (keys, passwords) in tests
        "jobhunter.refresh-cron=-",            // no scheduled refresh during tests
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",
        "jobhunter.research.file=target/test-research/company-lists.xlsx",
        "logging.file.name="
})
abstract class SecurityTestSupport {

    static final String PASSWORD = "correct-horse-7";
    /** Hashed once: BCrypt is slow on purpose. */
    static final String PASSWORD_HASH = new BCryptPasswordEncoder().encode(PASSWORD);
    private static final AtomicInteger NEXT_NUMBER = new AtomicInteger();
    private static final long WAIT_SECONDS = 60;

    @Autowired WebApplicationContext context;
    @Autowired AppUserRepository userRepo;
    @Autowired AppUserService users;
    @Autowired LoginThrottle throttle;
    @Autowired SignUpGuard signUpGuard;
    @Autowired SignUpSettings signUpSettings;
    @Autowired PuzzleService puzzles;
    MockMvc mvc;

    /**
     * Every test starts like a fresh app: the default sign-up mode, and no counted mistakes or sign-ups from the
     * test's network address (all MockMvc requests come from 127.0.0.1).
     */
    @BeforeEach
    void setUpMockMvc() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        throttle.forgetEverything();
        signUpGuard.forgetEverything();
        signUpSettings.setMode(SignUpMode.DEFAULT);
    }

    /** A new enabled account with the password PASSWORD, saved straight in the database. */
    AppUser newAccount(UserRole role) {
        int number = NEXT_NUMBER.incrementAndGet();
        AppUser user = new AppUser();
        user.setUsername(role.name().toLowerCase() + "-" + number + "-" + System.nanoTime() % 100000);
        user.setDisplayName(role == UserRole.ADMIN ? "Admin " + number : "Visitor " + number);
        user.setPasswordHash(PASSWORD_HASH);
        user.setRole(role);
        user.setCreatedAt(Instant.now());
        return userRepo.save(user);
    }

    /**
     * A real login through the login form in this browser session (MockHttpSession), as a person would do it.
     * The answer holds the redirect and, with keepMeSignedIn, the "remember-me" cookie.
     */
    MvcResult logInThroughTheForm(MockHttpSession session, String username, String password, boolean keepMeSignedIn)
            throws Exception {
        MockHttpServletRequestBuilder login = post("/login").session(session).with(csrf())
                .param("username", username).param("password", password);
        if (keepMeSignedIn) login.param("remember-me", "on");
        return mvc.perform(login).andReturn();
    }

    /** A bot puzzle that the page got this long ago, solved as the browser does it (TestPuzzles). */
    TestPuzzles.Solved solvedPuzzle(Duration openedAgo) {
        return TestPuzzles.solve(puzzles.newPuzzle(Instant.now().minus(openedAgo)));
    }

    /** The JSON a person's browser sends to POST /api/register: the form was open for 10 seconds, the puzzle solved. */
    String signUpJson(String displayName, String email, String password) {
        return TestPuzzles.signUpJson(displayName, email, password, solvedPuzzle(Duration.ofSeconds(10)), null);
    }

    /** Sends the request as this user is logged in (as after a password login). */
    static RequestPostProcessor loggedInAs(AppUser user) {
        return user(new AppUserDetails(user));
    }

    /** Sends the request as this user is logged in through "Continue with Google" (a made-up ID token, no Google). */
    static RequestPostProcessor loggedInWithGoogleAs(AppUser user) {
        OidcIdToken idToken = OidcIdToken.withTokenValue("test-id-token").subject(user.getGoogleSubject())
                .issuedAt(Instant.now()).expiresAt(Instant.now().plus(Duration.ofMinutes(5))).build();
        GoogleAppUser principal = new GoogleAppUser(user, new DefaultOidcUser(List.of(), idToken));
        return authentication(new OAuth2AuthenticationToken(principal, principal.getAuthorities(), GoogleUserService.REGISTRATION_ID));
    }

    /**
     * Runs the calls at the same moment, each on a thread of its own, as a script sends many requests at once
     * (every thread waits at the starting line until all are ready). The results come back in the calls' order.
     */
    static <T> List<T> atTheSameMoment(List<Callable<T>> calls) throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(calls.size());
        CountDownLatch startingLine = new CountDownLatch(1);
        try {
            List<Future<T>> answers = new ArrayList<>();
            for (Callable<T> call : calls) {
                answers.add(threads.submit(() -> {
                    startingLine.await();
                    return call.call();
                }));
            }
            startingLine.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> answer : answers) results.add(answer.get(WAIT_SECONDS, TimeUnit.SECONDS));
            return results;
        } finally {
            threads.shutdownNow();
        }
    }
}
