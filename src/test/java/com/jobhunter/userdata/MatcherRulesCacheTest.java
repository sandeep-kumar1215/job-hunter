package com.jobhunter.userdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.jobhunter.TestProps;
import com.jobhunter.model.Skill;
import com.jobhunter.repo.ProfileSettingRepository;
import com.jobhunter.repo.SkillRepository;
import com.jobhunter.service.MatchService;
import com.jobhunter.source.RawJob;

/**
 * The matcher caches each user's rules. A skill change that lands while his rules are being read from the database
 * (a re-score or a refresh is scoring for him at that moment) must not leave the old rules in the cache.
 */
class MatcherRulesCacheTest {

    private static final Long USER = 7L;
    private static final long WAIT_SECONDS = 5;
    /** Long enough for forgetUser() to finish if nothing makes it wait. */
    private static final long FORGET_HEAD_START_MS = 300;

    private static final RawJob GOLANG_JOB = RawJob.of("greenhouse").company("Acme").title("Golang Developer")
            .location("Pune, India").url("https://boards.example.com/acme/jobs/1")
            .description("Go (Golang) microservices on Kubernetes. 2-4 years of experience.").build();

    private static Skill skill(String name) {
        Skill s = new Skill();
        s.setUserId(USER);
        s.setName(name);
        s.setKeyName(name.toLowerCase());
        s.setWeight(15);
        s.setCore(true);
        return s;
    }

    @Test
    void aSkillAddedWhileHisRulesAreBeingReadCountsForTheNextScore() throws InterruptedException {
        // Arrange: the database has his "Java"; the first read of his rules pauses half-way, as a slow query would
        SkillRepository skills = mock(SkillRepository.class);
        MatchService matcher = new MatchService(TestProps.load(), skills, mock(ProfileSettingRepository.class));
        AtomicReference<List<Skill>> database = new AtomicReference<>(List.of(skill("Java")));
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch carryOn = new CountDownLatch(1);
        when(skills.findByUserIdOrderByWeightDescNameAsc(USER)).thenAnswer(call -> {
            List<Skill> seen = database.get();               // what the database held when the read started
            if (reading.getCount() > 0) {
                reading.countDown();
                carryOn.await(WAIT_SECONDS, TimeUnit.SECONDS);
            }
            return seen;
        });
        Thread scoring = new Thread(() -> matcher.evaluateFor(USER, GOLANG_JOB));
        scoring.start();
        assertThat(reading.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

        // Act: meanwhile he adds Golang: it is saved, then his cached rules are forgotten (as RescoreService does)
        database.set(List.of(skill("Java"), skill("Golang")));
        Thread forget = new Thread(() -> matcher.forgetUser(USER));
        forget.start();
        forget.join(FORGET_HEAD_START_MS);
        carryOn.countDown();
        scoring.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
        forget.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));

        // Assert: the next score reads his new skill
        assertThat(matcher.evaluateFor(USER, GOLANG_JOB).skills()).contains("golang");
    }
}
