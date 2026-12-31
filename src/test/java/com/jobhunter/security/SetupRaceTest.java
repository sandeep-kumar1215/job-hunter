package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * The first start's setup when several requests arrive at the same moment (two browser tabs, a double click,
 * or somebody racing the owner): exactly one admin is created, the others are refused. Its own empty database.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:setup-race-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",
        "jobhunter.research.file=target/test-research/company-lists.xlsx",
        "logging.file.name="
})
class SetupRaceTest {

    private static final int SIMULTANEOUS_REQUESTS = 6;
    private static final long WAIT_SECONDS = 60;

    @Autowired AppUserService users;
    @Autowired AppUserRepository userRepo;

    @Test
    void setupRequestsAtTheSameMomentCreateExactlyOneAdmin() throws Exception {
        // Arrange: every request waits at the same starting line
        ExecutorService pool = Executors.newFixedThreadPool(SIMULTANEOUS_REQUESTS);
        CountDownLatch startingLine = new CountDownLatch(1);
        List<Future<AppUser>> answers = new ArrayList<>();
        for (int i = 0; i < SIMULTANEOUS_REQUESTS; i++) {
            String username = "owner" + i;
            answers.add(pool.submit(() -> {
                startingLine.await();
                return users.createFirstAdmin(username, "Owner " + username, "owner-password-1");
            }));
        }

        // Act
        startingLine.countDown();
        int created = 0;
        List<String> refusals = new ArrayList<>();
        for (Future<AppUser> answer : answers) {
            try {
                answer.get(WAIT_SECONDS, TimeUnit.SECONDS);
                created++;
            } catch (ExecutionException e) {
                refusals.add(e.getCause().getClass().getSimpleName() + ": " + e.getCause().getMessage());
            }
        }
        pool.shutdown();

        // Assert
        assertThat(userRepo.count()).as("accounts in the database").isEqualTo(1);
        assertThat(created).as("successful setups").isEqualTo(1);
        assertThat(refusals).hasSize(SIMULTANEOUS_REQUESTS - 1)
                .allSatisfy(refusal -> assertThat(refusal).startsWith("IllegalStateException: The admin account already exists"));
    }
}
