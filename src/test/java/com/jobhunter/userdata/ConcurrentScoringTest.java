package com.jobhunter.userdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.jobhunter.model.Job;
import com.jobhunter.model.Skill;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.repo.SkillRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;
import com.jobhunter.service.IngestService;
import com.jobhunter.service.MatchService;
import com.jobhunter.service.RescoreService;
import com.jobhunter.source.RawJob;

/** A refresh that brings new jobs while a user's list is being re-scored leaves exactly one score per job for him. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:userdata-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class ConcurrentScoringTest {

    private static final int EXISTING_JOBS = 1200;
    private static final int REFRESH_BATCHES = 5;
    private static final int JOBS_PER_BATCH = 10;
    private static final long WAIT_SECONDS = 120;

    @Autowired AppUserRepository userRepo;
    @Autowired JobRepository jobs;
    @Autowired SkillRepository skills;
    @Autowired MatchService matcher;
    @Autowired IngestService ingest;
    @Autowired RescoreService rescore;
    @Autowired JobMatchRepository matches;

    /** One batch of a refresh: new Java jobs in Pune, each with its own link. */
    private static List<RawJob> refreshBatch(int batch) {
        List<RawJob> raws = new ArrayList<>();
        for (int i = 0; i < JOBS_PER_BATCH; i++) {
            raws.add(RawJob.of("greenhouse").company("Fresh Co " + batch).title("Java Developer " + i)
                    .location("Pune, India").url("https://boards.example.com/fresh/jobs/" + System.nanoTime())
                    .description("Java and Spring Boot. 2-4 years of experience.").posted(Instant.now()).build());
        }
        return raws;
    }

    @Test
    void aRefreshDuringAReScoreLeavesExactlyOneScorePerJob() throws Exception {
        // Arrange: a user with a skill, and a catalogue of jobs he has no scores for yet
        AppUser reader = TestData.account(userRepo, UserRole.VISITOR, "busy-reader");
        Skill java = new Skill();
        java.setUserId(reader.getId());
        java.setName("Java");
        java.setKeyName("java");
        java.setWeight(15);
        java.setCore(true);
        skills.save(java);
        matcher.forgetUser(reader.getId());
        List<Job> existing = new ArrayList<>();
        for (int i = 0; i < EXISTING_JOBS; i++) {
            existing.add(TestData.job("Old Co " + (i % 50), "Backend Developer " + i, "Pune, India", "Java and SQL."));
        }
        jobs.saveAll(existing);

        // Act: his whole list is re-scored while a refresh adds new jobs
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<Integer> rescoring = pool.submit(() -> rescore.rescoreUser(reader.getId()));
        Future<List<Job>> refreshing = pool.submit(() -> {
            List<Job> added = new ArrayList<>();
            for (int batch = 0; batch < REFRESH_BATCHES; batch++) added.addAll(ingest.ingest(refreshBatch(batch)).addedJobs());
            return added;
        });
        rescoring.get(WAIT_SECONDS, TimeUnit.SECONDS);
        List<Job> added = refreshing.get(WAIT_SECONDS, TimeUnit.SECONDS);
        pool.shutdown();

        // Assert: every old and every new job has exactly one score for him
        List<Long> ids = new ArrayList<>();
        for (Job j : existing) ids.add(j.getId());
        for (Job j : added) ids.add(j.getId());
        assertThat(added).hasSize(REFRESH_BATCHES * JOBS_PER_BATCH);
        List<JobMatch> rows = matches.findByUserIdAndJobIdIn(reader.getId(), ids);
        assertThat(rows).extracting(JobMatch::getJobId).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(ids);
    }
}
