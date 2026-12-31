package com.jobhunter.userdata;

import static com.jobhunter.userdata.TestData.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;

/**
 * The Jobs page is one query (with the user's score and status joined in) plus one count: it must stay fast with a
 * few thousand jobs. The measured times are printed, e.g. "Jobs page on 3000 jobs: ...".
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:jobs-speed-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class JobsQuerySpeedTest {

    private static final int JOB_COUNT = 3000;
    private static final int PAGE_SIZE = 30;
    private static final int RUNS = 20;
    /** Generous limits (a slow test machine must not fail): the real times are printed. */
    private static final double MAX_QUERY_MS = 500;
    private static final double MAX_REQUEST_MS = 1500;

    @Autowired WebApplicationContext context;
    @Autowired AppUserRepository userRepo;
    @Autowired JobRepository jobs;
    @Autowired JobMatchRepository matches;
    @Autowired UserJobRepository userJobs;
    @Autowired UserJobService service;

    /** 3000 jobs scored for the user: every third one does not fit him, every tenth he hid, every fifteenth he saved. */
    private int createJobsFor(AppUser user) {
        List<Job> all = new ArrayList<>();
        for (int i = 0; i < JOB_COUNT; i++) {
            all.add(TestData.job("Company " + (i % 200), "Java Developer " + i, "Bengaluru, India",
                    "Java, Spring Boot and SQL. 2-4 years of experience."));
        }
        jobs.saveAll(all);
        List<JobMatch> scores = new ArrayList<>();
        List<UserJob> states = new ArrayList<>();
        int expectedInDefaultView = 0;
        for (int i = 0; i < JOB_COUNT; i++) {
            JobMatch m = new JobMatch(user.getId(), all.get(i).getId());
            m.setScore(i % 100);
            m.setRelevant(i % 3 != 0);
            m.setMatchedSkills("java, spring boot");
            scores.add(m);
            if (i % 10 == 0) states.add(state(user, all.get(i), false, true));
            else if (i % 15 == 0) states.add(state(user, all.get(i), true, false));
            if (i % 3 != 0 && i % 10 != 0) expectedInDefaultView++;
        }
        matches.saveAll(scores);
        userJobs.saveAll(states);
        return expectedInDefaultView;
    }

    private static UserJob state(AppUser user, Job job, boolean saved, boolean hidden) {
        UserJob u = new UserJob(user.getId(), job.getId());
        u.setSaved(saved);
        u.setHidden(hidden);
        return u;
    }

    private double averageMillis(Runnable query) {
        query.run();                                  // warm-up: the first run prepares the statements
        long start = System.nanoTime();
        for (int run = 0; run < RUNS; run++) query.run();
        return (System.nanoTime() - start) / 1_000_000.0 / RUNS;
    }

    @Test
    void onePageOfJobsForOneUserComesBackQuicklyFromAFewThousandJobs() throws Exception {
        AppUser user = TestData.account(userRepo, UserRole.VISITOR, "speed");
        int expected = createJobsFor(user);
        JobFilter defaultView = JobFilter.of("ACTIVE", 0, true, null, null, null, null, null, "score");
        JobFilter search = JobFilter.of("ACTIVE", 20, true, null, null, 30, "developer 12", null, "new");
        JobFilter saved = JobFilter.of("SAVED", 0, false, null, null, null, null, null, "score");

        Page<JobRow> first = service.page(user.getId(), defaultView, 0, PAGE_SIZE);
        double defaultMs = averageMillis(() -> service.page(user.getId(), defaultView, 0, PAGE_SIZE));
        double searchMs = averageMillis(() -> service.page(user.getId(), search, 0, PAGE_SIZE));
        double savedMs = averageMillis(() -> service.page(user.getId(), saved, 0, PAGE_SIZE));
        double lastPageMs = averageMillis(() -> service.page(user.getId(), defaultView, first.getTotalPages() - 1, PAGE_SIZE));
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        double requestMs = averageMillis(() -> {
            try {
                mvc.perform(get("/api/jobs").param("size", String.valueOf(PAGE_SIZE)).with(as(user)))
                        .andExpect(status().isOk());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        System.out.printf("Jobs page on %d jobs (%d per page), average of %d runs: default view %.1f ms, search %.1f ms, "
                + "saved %.1f ms, last page %.1f ms; whole GET /api/jobs request %.1f ms%n",
                JOB_COUNT, PAGE_SIZE, RUNS, defaultMs, searchMs, savedMs, lastPageMs, requestMs);

        assertThat(first.getTotalElements()).isEqualTo(expected);
        assertThat(first.getContent()).hasSize(PAGE_SIZE);
        assertThat(first.getContent().get(0).score()).isEqualTo(99);         // best score first
        assertThat(first.getContent()).allMatch(r -> r.relevant() && !r.hidden());
        assertThat(service.page(user.getId(), saved, 0, PAGE_SIZE).getContent()).allMatch(JobRow::saved);
        mvc.perform(get("/api/jobs").param("size", String.valueOf(PAGE_SIZE)).with(as(user)))
                .andExpect(jsonPath("$.total").value(expected))
                .andExpect(jsonPath("$.items.length()").value(PAGE_SIZE));
        assertThat(defaultMs).isLessThan(MAX_QUERY_MS);
        assertThat(searchMs).isLessThan(MAX_QUERY_MS);
        assertThat(savedMs).isLessThan(MAX_QUERY_MS);
        assertThat(lastPageMs).isLessThan(MAX_QUERY_MS);
        assertThat(requestMs).isLessThan(MAX_REQUEST_MS);
    }
}
