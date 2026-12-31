package com.jobhunter.userdata;

import static com.jobhunter.userdata.TestData.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;

/**
 * GET /api/jobs reads the page with ONE query (the shared jobs joined with the user's own score and status) and one
 * count, whatever the number of users; the statements are counted with SqlRecorder and the time is printed.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:jobs-page-query-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file=",
        "spring.jpa.properties.hibernate.session_factory.statement_inspector=com.jobhunter.userdata.SqlRecorder"
})
class JobsPageQueryTest {

    private static final int JOB_COUNT = 5000;
    private static final int USER_COUNT = 3;
    private static final int PAGE_SIZE = 50;
    private static final int RUNS = 10;
    /**
     * The login check (security.AccountCheckFilter reads the account on every API call), the page, its count, and
     * the user's HR-contact counts for the page (one grouped query), and the user's skills once per page (whether
     * he sees the "Java fit" of company research, web.ApiController.views): a fixed number, never one per job.
     */
    private static final int MAX_STATEMENTS = 5;
    /** Generous (a busy test machine must not fail): the real time is printed. */
    private static final double MAX_REQUEST_MS = 1500;

    @Autowired WebApplicationContext context;
    @Autowired AppUserRepository userRepo;
    @Autowired JobRepository jobs;
    @Autowired JdbcTemplate jdbc;

    /** 5000 jobs scored for every user: each user has scores 0-99, on different jobs, and his own "matched skills" text. */
    private List<AppUser> usersWithScoredJobs() {
        List<AppUser> users = new ArrayList<>();
        for (int u = 0; u < USER_COUNT; u++) users.add(TestData.account(userRepo, UserRole.VISITOR, "reader" + u));
        List<Job> all = new ArrayList<>();
        for (int i = 0; i < JOB_COUNT; i++) {
            all.add(TestData.job("Company " + (i % 300), "Backend Developer " + i, "Pune, India", "Java and SQL."));
        }
        jobs.saveAll(all);
        List<Object[]> scores = new ArrayList<>();
        for (int u = 0; u < USER_COUNT; u++) {
            for (int i = 0; i < JOB_COUNT; i++) {
                scores.add(new Object[] {users.get(u).getId(), all.get(i).getId(), (i + 17 * u) % 100, true, "skills of user " + u});
            }
        }
        jdbc.batchUpdate("insert into job_match (user_id, job_id, score, relevant, matched_skills) values (?, ?, ?, ?, ?)", scores);
        return users;
    }

    private static MockHttpServletRequestBuilder everyJobAnyTime(AppUser user) {
        return get("/api/jobs").param("status", "ALL").param("mode", "all").param("days", "0")
                .param("size", String.valueOf(PAGE_SIZE)).with(as(user));
    }

    @Test
    void theJobsPageIsOneQueryPlusItsCountWithFiveThousandJobsAndThreeUsers() throws Exception {
        // Arrange
        List<AppUser> users = usersWithScoredJobs();
        AppUser second = users.get(1);
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        mvc.perform(everyJobAnyTime(second)).andExpect(status().isOk());          // warm-up
        long everyJob = jobs.count();      // this class's other test may have added one

        // Act
        SqlRecorder.start();
        mvc.perform(everyJobAnyTime(second))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(everyJob))
                .andExpect(jsonPath("$.items.length()").value(PAGE_SIZE))
                .andExpect(jsonPath("$.items[0].score").value(99))
                .andExpect(jsonPath("$.items[0].skills").value("skills of user 1"));   // his own row, not another user's
        List<String> statements = SqlRecorder.stop();
        long start = System.nanoTime();
        for (int run = 0; run < RUNS; run++) mvc.perform(everyJobAnyTime(second)).andExpect(status().isOk());
        double requestMs = (System.nanoTime() - start) / 1_000_000.0 / RUNS;
        System.out.printf("GET /api/jobs on %d jobs x %d users (%d per page): %d statement(s), %.1f ms per request%n",
                JOB_COUNT, USER_COUNT, PAGE_SIZE, statements.size(), requestMs);
        statements.forEach(sql -> System.out.println("  SQL: " + sql.substring(0, Math.min(160, sql.length()))));

        // Assert: the jobs are read once for the rows and once for the total, never once per job
        assertThat(statements).filteredOn(sql -> sql.contains(" from job ")).hasSize(2);
        assertThat(statements).hasSizeLessThanOrEqualTo(MAX_STATEMENTS);
        assertThat(requestMs).isLessThan(MAX_REQUEST_MS);
    }

    @Test
    void anyTimeListsAnOldJobAndLastSevenDaysDoesNot() throws Exception {
        // Arrange: a job first seen more than a year ago, from a source of its own (a search would show every
        // date: the source picks the job out without one)
        AppUser reader = TestData.account(userRepo, UserRole.VISITOR, "dates");
        String title = "Archive Engineer " + System.nanoTime();
        String source = "archive-" + System.nanoTime();
        Job old = TestData.job("Oldco", title, "Pune, India", "Java.");
        old.setSource(source);
        old.setFirstSeen(Instant.now().minus(400, ChronoUnit.DAYS));
        jobs.save(old);
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();

        // Act + Assert
        mvc.perform(get("/api/jobs").param("status", "ALL").param("mode", "all").param("days", "0").param("source", source)
                        .with(as(reader)))
                .andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/jobs").param("status", "ALL").param("mode", "all").param("days", "7").param("source", source)
                        .with(as(reader)))
                .andExpect(jsonPath("$.total").value(0));
        // a search for it shows it whatever "found within" says: a search shows every job that has its words
        mvc.perform(get("/api/jobs").param("status", "ALL").param("mode", "all").param("days", "7").param("q", title)
                        .with(as(reader)))
                .andExpect(jsonPath("$.total").value(1));
    }
}
