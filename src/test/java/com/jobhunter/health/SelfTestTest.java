package com.jobhunter.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.Company;
import com.jobhunter.model.Job;
import com.jobhunter.model.ProfileSetting.JobType;
import com.jobhunter.model.SourceRun;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.repo.SourceRunRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.service.FullRefreshFinished;
import com.jobhunter.service.RefreshService;
import com.jobhunter.service.Regions;
import com.jobhunter.service.SettingsStore;
import com.jobhunter.source.JobSource;
import com.jobhunter.source.ats.CompanyFeedSource;
import com.jobhunter.util.Json;

/**
 * The daily self-test (SelfTestService, HealthChecks): every check passes on a healthy catalogue; a sample search
 * without open jobs fails and one with few jobs warns; a source without a recent successful read, or failing 3 times
 * in a row, warns; a company reader that dropped to 0 jobs is named; a refresh that stopped fails; the daily run and
 * the end of a full refresh store a result (the last 14 are kept); only the admin may see or run it.
 * Its own in-memory database, so the counts are exactly the jobs, runs and companies made here.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:health-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml (keys, passwords) in tests
        "jobhunter.refresh-cron=-",            // nothing is planned: the tests store the admin's cron themselves
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",
        "jobhunter.research.file=target/health-test/no-workbook.xlsx",
        "logging.file.name="
})
class SelfTestTest extends AdminTestSupport {

    /** AdminSettings' key for the refresh schedule; stored without RefreshService.reschedule, so nothing runs. */
    private static final String REFRESH_CRON_SETTING = "refresh.cron";
    private static final String EVERY_4_HOURS = "0 15 */4 * * *";
    private static final String API = "/api/admin/health";
    /** One title that every default sample search finds. */
    private static final String EVERY_SEARCH_TITLE = "Fresher Internship: Java Python Data Analyst Software Engineer";

    @Autowired SelfTestService selfTest;
    @Autowired HealthSearchesService healthSearches;
    @Autowired HealthRunRepository stored;
    @Autowired JobRepository jobs;
    @Autowired SourceRunRepository runs;
    @Autowired CompanyRepository companies;
    @Autowired RefreshService refresh;
    @Autowired SettingsStore settings;
    @Autowired ApplicationEventPublisher events;

    @BeforeEach
    void aHealthyCatalogue() {
        stored.deleteAll();
        runs.deleteAll();
        jobs.deleteAll();
        healthSearches.change(null);
        settings.set(REFRESH_CRON_SETTING, EVERY_4_HOURS);
        seedOneJobInEveryPlace();
        for (JobSource source : refresh.switchedOnSources()) runs.save(run(source.name(), "ok", Instant.now()));
    }

    @AfterEach
    void defaultsAgain() {
        settings.set(REFRESH_CRON_SETTING, null);
        healthSearches.change(null);
    }

    // ------------------------------------------------------------------ the checks

    @Test
    void everyCheckPassesOnAHealthyCatalogue() {
        HealthReport report = selfTest.run(SelfTestService.Trigger.BY_ADMIN);

        for (HealthCheck check : report.checks()) {
            assertThat(check.status()).as(check.key() + ": " + check.message()).isEqualTo(HealthStatus.PASS);
        }
        assertThat(report.overall()).isEqualTo(HealthStatus.PASS);
        assertThat(report.checks()).extracting(HealthCheck::key)
                .containsExactly("searches", "regions", "entry-level", "sources", "readers", "refresh", "database");
        assertThat(checkOf(report, "searches").numbers()).containsEntry("java", 6L).containsEntry("data analyst", 6L);
        assertThat(checkOf(report, "regions").numbers()).containsEntry("India", 2L).containsEntry("Remote", 1L);
    }

    @Test
    void aSampleSearchWithoutOpenJobsFailsAndOneWithFewJobsWarns() {
        healthSearches.change("java\nzebra keeper");

        HealthCheck none = checkOf(selfTest.run(SelfTestService.Trigger.BY_ADMIN), "searches");

        assertThat(none.status()).isEqualTo(HealthStatus.FAIL);
        assertThat(none.message()).contains("\"zebra keeper\"");
        assertThat(none.numbers()).containsEntry("zebra keeper", 0L);

        jobs.save(job("Kotlin Developer", "Pune, India", false));
        healthSearches.change("java\nkotlin");

        HealthCheck few = checkOf(selfTest.run(SelfTestService.Trigger.BY_ADMIN), "searches");

        assertThat(few.status()).isEqualTo(HealthStatus.WARN);
        assertThat(few.message()).contains("\"kotlin\"");
    }

    @Test
    void aSourceWithoutARecentSuccessfulReadWarnsAndSoDoesOneThatFailedThreeTimesInARow() {
        List<JobSource> switchedOn = refresh.switchedOnSources();
        String late = switchedOn.get(0).name();
        String failing = switchedOn.get(1).name();
        runs.deleteAll();
        for (JobSource source : switchedOn) {
            if (!source.name().equals(late)) runs.save(run(source.name(), "ok", Instant.now().minus(Duration.ofHours(1))));
        }
        runs.save(run(late, "ok", Instant.now().minus(Duration.ofHours(9))));      // more than 2 x 4 hours ago
        for (int i = 0; i < HealthChecks.FAILURES_IN_A_ROW; i++) runs.save(run(failing, "error", Instant.now().minusSeconds(i)));

        HealthCheck sources = checkOf(selfTest.run(SelfTestService.Trigger.BY_ADMIN), "sources");

        assertThat(sources.status()).isEqualTo(HealthStatus.WARN);
        assertThat(sources.message()).contains(late).contains("3 times in a row: " + failing);
        assertThat(sources.numbers()).containsEntry("late", 1L).containsEntry("failing", 1L);
    }

    @Test
    void aCompanyReaderThatDroppedToZeroJobsIsNamed() {
        Company dropped = new Company();
        dropped.setName("Dropped Reader Co " + System.nanoTime());
        dropped.setAtsType("greenhouse");
        dropped.recordReadCount(12);
        dropped.recordReadCount(0);
        companies.save(dropped);
        try {
            HealthCheck readers = checkOf(selfTest.run(SelfTestService.Trigger.BY_ADMIN), "readers");

            assertThat(readers.status()).isEqualTo(HealthStatus.WARN);
            assertThat(readers.message()).contains(dropped.getName() + " (12 → 0)");
            assertThat(readers.numbers()).containsEntry("readers at 0", 1L).containsEntry("jobs they had", 12L);
        } finally {
            companies.delete(dropped);
        }
    }

    @Test
    void aReadKeepsTheCountBeforeItChangedSoADropStaysVisibleUntilJobsComeBack() {
        Company company = new Company();

        company.recordReadCount(12);
        company.recordReadCount(0);
        company.recordReadCount(0);
        assertThat(company.getPreviousCount()).isEqualTo(12);
        assertThat(company.getLastCount()).isZero();

        company.recordReadCount(5);
        assertThat(company.getPreviousCount()).isZero();
        assertThat(company.getLastCount()).isEqualTo(5);
    }

    @Test
    void aFullRefreshThatEndedLongAgoFailsTheSchedulerCheck() {
        String companyFeeds = refresh.switchedOnSources().stream().filter(s -> s instanceof CompanyFeedSource)
                .map(JobSource::name).findFirst().orElseThrow();
        runs.deleteAll();
        runs.save(run(companyFeeds, "ok", Instant.now().minus(Duration.ofHours(10))));

        HealthCheck scheduler = checkOf(selfTest.run(SelfTestService.Trigger.BY_ADMIN), "refresh");

        assertThat(scheduler.status()).isEqualTo(HealthStatus.FAIL);
        // the hour count depends on the clock and on other tests sharing the database: the FAIL and its wording matter
        assertThat(scheduler.message()).containsPattern("ended \\d+ hours ago \\(more than 8 hours\\)");
    }

    @Test
    void aScheduleThatIsOffIsAWarningNotAPass() {
        settings.set(REFRESH_CRON_SETTING, "-");

        HealthReport report = selfTest.run(SelfTestService.Trigger.BY_ADMIN);

        assertThat(checkOf(report, "refresh").status()).isEqualTo(HealthStatus.WARN);
        assertThat(checkOf(report, "sources").status()).isEqualTo(HealthStatus.WARN);
    }

    // ------------------------------------------------------------------ when it runs, what is kept

    @Test
    void theDailyRunStoresItsResultAndOnlyTheLast14AreKept() {
        for (int i = 0; i < SelfTestService.KEEP_RUNS + 2; i++) selfTest.dailyRun();

        SelfTestService.HealthView view = selfTest.view();

        assertThat(stored.count()).isEqualTo(SelfTestService.KEEP_RUNS);
        assertThat(view.history()).hasSize(SelfTestService.KEEP_RUNS);
        assertThat(view.latest().trigger()).isEqualTo(SelfTestService.Trigger.DAILY.text());
        assertThat(view.latest().overall()).isEqualTo(HealthStatus.PASS);
    }

    @Test
    void theEndOfAFullRefreshRunsTheSelfTest() {
        events.publishEvent(new FullRefreshFinished(Instant.now()));

        assertThat(selfTest.view().latest().trigger()).isEqualTo(SelfTestService.Trigger.AFTER_REFRESH.text());
    }

    // ------------------------------------------------------------------ the endpoints

    @Test
    void onlyTheAdminMaySeeOrRunTheSelfTestAndRunningNeedsTheCsrfToken() throws Exception {
        AppUser visitor = visitor("health-visitor");

        mvc.perform(get(API).with(as(visitor))).andExpect(status().isForbidden());
        mvc.perform(post(API + "/run").with(as(visitor)).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get(API + "/searches").with(as(visitor))).andExpect(status().isForbidden());
        mvc.perform(get(API)).andExpect(status().isUnauthorized());
        mvc.perform(post(API + "/run").with(as(admin))).andExpect(status().isForbidden());        // no CSRF token
        assertThat(stored.count()).isZero();

        mvc.perform(post(API + "/run").with(as(admin)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overall").value("PASS"))
                .andExpect(jsonPath("$.checks.length()").value(7));
        mvc.perform(get(API).with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.latest.trigger").value(SelfTestService.Trigger.BY_ADMIN.text()))
                .andExpect(jsonPath("$.history.length()").value(1));
    }

    @Test
    void theAdminChangesTheSampleSearchesAndAWrongLineIsRefusedWithItsNumber() throws Exception {
        mvc.perform(put(API + "/searches").with(as(admin)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(Json.write(Map.of("searches", "java\njobs"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("Search 2")));
        assertThat(healthSearches.searches()).containsExactlyElementsOf(List.of(HealthSearchesService.DEFAULT_LINES.split("\n")));

        mvc.perform(put(API + "/searches").with(as(admin)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(Json.write(Map.of("searches", "java\n  react developer  "))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.searches").value("java\nreact developer"))
                .andExpect(jsonPath("$.count").value(2));
        assertThat(healthSearches.searches()).containsExactly("java", "react developer");
    }

    // ------------------------------------------------------------------ helpers

    private static HealthCheck checkOf(HealthReport report, String key) {
        return report.checks().stream().filter(c -> c.key().equals(key)).findFirst().orElseThrow();
    }

    /**
     * One open job in India, one remote and one in every region abroad, all with the same title (every sample search
     * finds all of them); half are internships, the other half full-time jobs for freshers (0 years).
     */
    private void seedOneJobInEveryPlace() {
        Job india = job(EVERY_SEARCH_TITLE, "Pune, India", false);
        india.setJobType(JobType.INTERNSHIP);
        jobs.save(india);
        Job remote = job(EVERY_SEARCH_TITLE, "Remote", false);
        remote.setRemote(true);
        remote.setJobType(JobType.FULL_TIME);
        remote.setExpMinYears(0);
        jobs.save(remote);
        boolean internship = true;
        for (Regions.Region region : Regions.list()) {
            Job abroad = job(EVERY_SEARCH_TITLE, region.places().get(0), true);
            abroad.setRegion(region.key());
            abroad.setJobType(internship ? JobType.INTERNSHIP : JobType.FULL_TIME);
            if (!internship) abroad.setExpMinYears(0);
            internship = !internship;
            jobs.save(abroad);
        }
    }

    private static Job job(String title, String location, boolean abroad) {
        Job j = new Job();
        long n = System.nanoTime();
        Instant now = Instant.now();
        j.setDedupeKey("health-test|" + title + "|" + n);
        j.setSource("greenhouse");
        j.setCompany("Healthco");
        j.setTitle(title);
        j.setLocation(location);
        j.setOverseas(abroad);
        j.setUrl("https://boards.example.com/healthco/jobs/" + n);
        j.setFirstSeen(now);
        j.setLastSeen(now);
        return j;
    }

    private static SourceRun run(String source, String outcome, Instant finishedAt) {
        SourceRun run = new SourceRun();
        run.setSource(source);
        run.setStartedAt(finishedAt.minusSeconds(30));
        run.setFinishedAt(finishedAt);
        run.setOutcome(outcome);
        return run;
    }
}
