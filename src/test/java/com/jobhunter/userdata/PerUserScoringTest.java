package com.jobhunter.userdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.jobhunter.model.Job;
import com.jobhunter.model.Skill;
import com.jobhunter.repo.SkillRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;
import com.jobhunter.service.IngestService;
import com.jobhunter.service.MatchService;
import com.jobhunter.service.ProfileService;
import com.jobhunter.service.ProfileService.SkillInput;
import com.jobhunter.service.RescoreService;
import com.jobhunter.source.RawJob;

/** Every user's score of a job comes from his own skills; new jobs are scored for every enabled user at once. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:userdata-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class PerUserScoringTest {

    /** How long the background re-score may take in a test. */
    private static final long WAIT_MS = 20_000;

    @Autowired AppUserRepository userRepo;
    @Autowired ProfileService profile;
    @Autowired IngestService ingest;
    @Autowired RescoreService rescore;
    @Autowired JobMatchService jobMatches;
    @Autowired JobMatchRepository matches;
    @Autowired SkillRepository skills;
    @Autowired MatchService matcher;

    private static SkillInput coreSkill(String name) {
        return new SkillInput(name, 15, true, true, null);
    }

    /** A new Java developer job in Bengaluru, through the same door as every source. */
    private Job ingestJavaJob() {
        String url = "https://boards.example.com/acme/jobs/" + System.nanoTime();
        RawJob raw = RawJob.of("greenhouse").company("Acme").title("Java Developer").location("Bengaluru, India").url(url)
                .description("Java 17, Spring Boot, microservices and SQL. 2-4 years of experience.").build();
        IngestService.Result result = ingest.ingest(List.of(raw));
        assertThat(result.added()).isEqualTo(1);
        return result.addedJobs().get(0);
    }

    private Optional<JobMatch> matchOf(AppUser user, Job job) {
        return matches.findByUserIdAndJobId(user.getId(), job.getId());
    }

    @Test
    void twoUsersWithDifferentSkillsGetDifferentScoresForOneJob() {
        AppUser javaDeveloper = TestData.account(userRepo, UserRole.VISITOR, "java-dev");
        AppUser pythonDeveloper = TestData.account(userRepo, UserRole.VISITOR, "python-dev");
        profile.add(javaDeveloper.getId(), coreSkill("Java"));
        profile.add(pythonDeveloper.getId(), coreSkill("Python"));

        Job job = ingestJavaJob();

        JobMatch forJava = matchOf(javaDeveloper, job).orElseThrow();
        JobMatch forPython = matchOf(pythonDeveloper, job).orElseThrow();
        assertThat(forJava.getScore()).isGreaterThan(forPython.getScore());
        assertThat(forJava.getMatchedSkills()).contains("java");
        assertThat(forPython.getMatchedSkills()).doesNotContain("java");
    }

    @Test
    void aNewJobIsScoredForEveryEnabledUserButNotForADisabledOne() {
        AppUser active = TestData.account(userRepo, UserRole.VISITOR, "active");
        AppUser disabled = TestData.account(userRepo, UserRole.VISITOR, "disabled");
        disabled.setEnabled(false);
        userRepo.save(disabled);

        Job job = ingestJavaJob();

        assertThat(matchOf(active, job)).isPresent();
        assertThat(matchOf(disabled, job)).isEmpty();
        for (Long userId : jobMatches.enabledUserIds()) {
            assertThat(matches.findByUserIdAndJobId(userId, job.getId())).as("score of user %s", userId).isPresent();
        }
    }

    @Test
    void aNewSkillRescoresThatUsersJobsInTheBackground() throws InterruptedException {
        AppUser learner = TestData.account(userRepo, UserRole.VISITOR, "learner");
        Job job = ingestJavaJob();
        int before = matchOf(learner, job).orElseThrow().getScore();

        profile.add(learner.getId(), coreSkill("Java"));     // returns at once; the re-score runs after the commit

        long deadline = System.currentTimeMillis() + WAIT_MS;
        while (matchOf(learner, job).orElseThrow().getScore() == before && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        assertThat(matchOf(learner, job).orElseThrow().getScore()).isGreaterThan(before);
    }

    @Test
    void rescoringAUserLeavesTheOtherUsersScoresAlone() {
        AppUser first = TestData.account(userRepo, UserRole.VISITOR, "first");
        AppUser second = TestData.account(userRepo, UserRole.VISITOR, "second");
        Job job = ingestJavaJob();
        int secondBefore = matchOf(second, job).orElseThrow().getScore();
        // Saved straight in the database (no background re-score), then re-scored right here
        Skill java = new Skill();
        java.setUserId(first.getId());
        java.setName("Java");
        java.setKeyName("java");
        java.setWeight(15);
        java.setCore(true);
        skills.save(java);
        matcher.forgetUser(first.getId());

        rescore.rescoreUser(first.getId());

        assertThat(matchOf(first, job).orElseThrow().getScore()).isGreaterThan(secondBefore);
        assertThat(matchOf(second, job).orElseThrow().getScore()).isEqualTo(secondBefore);
    }
}
