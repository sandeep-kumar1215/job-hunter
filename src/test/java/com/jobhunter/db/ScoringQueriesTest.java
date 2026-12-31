package com.jobhunter.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;
import com.jobhunter.userdata.JobMatchRepository;
import com.jobhunter.userdata.JobMatchService;
import com.jobhunter.userdata.SqlRecorder;

/**
 * New jobs are scored for every enabled user at once (JobMatchService). The number of database queries must not grow
 * with "users x batches" for things that are the same for everybody, such as who the admin is.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:db-tests;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file=",
        "spring.jpa.properties.hibernate.session_factory.statement_inspector=com.jobhunter.userdata.SqlRecorder"
})
class ScoringQueriesTest {

    private static final int VISITORS = 4;

    @Autowired AppUserRepository userRepo;
    @Autowired JobRepository jobs;
    @Autowired JobMatchRepository matches;
    @Autowired JobMatchService jobMatches;

    @Test
    void scoringNewJobsForEveryUserLooksTheAdminUpOnlyOnce() {
        // Arrange: an admin, a few visitors and two new jobs
        if (!userRepo.existsByRole(UserRole.ADMIN)) DbTestData.account(userRepo, UserRole.ADMIN, "admin");
        for (int i = 0; i < VISITORS; i++) DbTestData.account(userRepo, UserRole.VISITOR, "scored");
        String word = DbTestData.uniqueWord("score");
        List<Job> fresh = jobs.saveAll(List.of(
                DbTestData.job(word + " Java Developer", "Alpha", "greenhouse", 0),
                DbTestData.job(word + " Salesforce Developer", "Beta", "lever", 0)));
        List<Long> ids = new ArrayList<>();
        for (Job j : fresh) ids.add(j.getId());

        // Act
        SqlRecorder.start();
        jobMatches.scoreNewJobs(fresh);
        List<String> statements = SqlRecorder.stop();

        // Assert: one admin lookup for the whole call, and every enabled user has a score for both jobs
        long adminLookups = statements.stream()
                .filter(sql -> sql.contains(" from app_user ") && sql.contains("role=")).count();
        assertThat(adminLookups).isEqualTo(1);
        List<Long> userIds = jobMatches.enabledUserIds();
        assertThat(userIds.size()).isGreaterThan(VISITORS);
        for (Long userId : userIds) assertThat(matches.findByUserIdAndJobIdIn(userId, ids)).hasSize(2);
    }
}
