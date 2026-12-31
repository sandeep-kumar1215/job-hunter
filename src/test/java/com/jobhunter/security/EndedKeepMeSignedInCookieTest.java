package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;

import com.jobhunter.security.sessions.ClientInfo;
import com.jobhunter.security.sessions.RememberMeToken;
import com.jobhunter.security.sessions.RememberMeTokenRepository;

import jakarta.servlet.http.Cookie;

/**
 * An ended "Keep me signed in" cookie (sessions/RevocableRememberMe) sent by several requests at the same moment:
 * each one is an ordinary request of somebody who is not signed in (401), never an error (500).
 */
class EndedKeepMeSignedInCookieTest extends SecurityTestSupport {

    private static final int PARALLEL_REQUESTS = 8;
    private static final int WAIT_SECONDS = 60;

    @Autowired RememberMeTokenRepository tokens;

    @Test
    void parallelRequestsWithAnEndedCookieAreAllPlainSignedOutRequests() throws Exception {
        // Arrange: a "Keep me signed in" cookie, then a password change elsewhere ends it
        AppUser visitor = newAccount(UserRole.VISITOR);
        Cookie cookie = logInThroughTheForm(new MockHttpSession(), visitor.getUsername(), PASSWORD, true)
                .getResponse().getCookie("remember-me");
        AppUser account = userRepo.findById(visitor.getId()).orElseThrow();
        account.setPasswordVersion(account.getPasswordVersion() + 1);
        userRepo.save(account);

        // Act: the browser opens a page with several API calls at once
        ExecutorService pool = Executors.newFixedThreadPool(PARALLEL_REQUESTS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> answers = new ArrayList<>();
        for (int i = 0; i < PARALLEL_REQUESTS; i++) {
            answers.add(pool.submit(() -> {
                start.await();
                return mvc.perform(get("/api/me").cookie(cookie)).andReturn().getResponse().getStatus();
            }));
        }
        start.countDown();

        // Assert
        for (Future<Integer> answer : answers) assertThat(answer.get(WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo(401);
        pool.shutdown();
        assertThat(tokens.findByUserIdOrderByLastUsedDesc(visitor.getId())).isEmpty();
    }

    @Test
    void endingATokenThatIsGoneAlreadyIsNoError() {
        AppUser visitor = newAccount(UserRole.VISITOR);
        String series = "series-" + visitor.getId();
        tokens.save(new RememberMeToken(series, visitor.getUsername(), "token",
                visitor.getId(), visitor.getPasswordVersion(), ClientInfo.NONE,
                Instant.now()));

        assertThat(tokens.deleteSeries(series)).isEqualTo(1);
        assertThat(tokens.deleteSeries(series)).isZero();
    }
}
