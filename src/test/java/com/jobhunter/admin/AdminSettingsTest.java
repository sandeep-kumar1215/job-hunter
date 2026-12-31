package com.jobhunter.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.assertj.core.data.TemporalUnitOffset;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.test.web.servlet.ResultActions;

import com.jobhunter.config.AppProperties;
import com.jobhunter.repo.SourceRunRepository;
import com.jobhunter.search.SearchBacklogService;
import com.jobhunter.security.AppUser;
import com.jobhunter.service.ClosedJobService;
import com.jobhunter.service.IngestService;
import com.jobhunter.service.MaintenanceService;
import com.jobhunter.service.RefreshService;
import com.jobhunter.service.SettingsStore;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/**
 * The admin's Settings: the refresh schedule is checked, shown in plain English with its next runs, and changing it
 * moves the planned refresh at once (no restart). The app's real refresh is only ever planned months ahead here (a
 * test never starts a real refresh), and the schedule is turned off again after every test. The closed-job numbers
 * are checked and saved here too (what they change: ClosedJobsTest).
 */
class AdminSettingsTest extends AdminTestSupport {

    /** The planned time is read back from the scheduler: allow for the time the test itself takes. */
    private static final TemporalUnitOffset TOLERANCE = within(5, ChronoUnit.SECONDS);

    @Autowired RefreshService refresh;
    @Autowired SettingsStore store;
    @Autowired AdminSettings settings;
    @Autowired AppProperties props;
    @Autowired IngestService ingest;
    @Autowired SourceRunRepository runs;
    @Autowired SearchBacklogService backlog;
    @Autowired ClosedJobService closedJobs;

    /** Other test classes share this context and may have saved a setting: every test starts from the defaults. */
    @BeforeEach
    void defaultsFirst() {
        scheduleOffAndDefaultsAgain();
    }

    @AfterEach
    void scheduleOffAndDefaultsAgain() {
        store.set(AdminSettings.REFRESH_CRON, null);
        store.set(AdminSettings.BACKLOG_PER_REFRESH, null);
        store.set(AdminSettings.BACKLOG_MIN_RESULTS, null);
        store.set(AdminSettings.BACKLOG_EVERY_MINUTES, null);
        store.set(AdminSettings.BACKLOG_PER_RUN, null);
        store.set(AdminSettings.CLOSE_AFTER_MISSING_READS, null);
        store.set(AdminSettings.CLOSE_NOT_SEEN_DAYS, null);
        store.set(AdminSettings.DELETE_CLOSED_AFTER_DAYS, null);
        refresh.reschedule();
    }

    /** A yearly schedule at this hour on a day about six months from now: never reached while the tests run. */
    private static String farAwayAt(int hour) {
        LocalDate day = LocalDate.now().plusMonths(6);
        return "0 0 " + hour + " " + Math.min(day.getDayOfMonth(), 28) + " " + day.getMonthValue() + " *";
    }

    private static Instant nextRunOf(String cron) {
        return CronExpression.parse(cron).next(ZonedDateTime.now(ZoneId.systemDefault())).toInstant();
    }

    private ResultActions save(String json) throws Exception {
        return mvc.perform(put("/api/admin/settings").with(as(admin)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions saveClosedJobs(String json) throws Exception {
        return mvc.perform(put("/api/admin/settings/closed-jobs").with(as(admin)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private JsonNode getJson(String url) throws Exception {
        return Json.parse(mvc.perform(get(url).with(as(admin))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
    }

    @Test
    void theDefaultsComeFromTheConfigAndTheCode() throws Exception {
        mvc.perform(get("/api/admin/settings").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshCron").value("-"))                 // the tests' jobhunter.refresh-cron
                .andExpect(jsonPath("$.refreshCronText").value("off: no scheduled refresh"))
                .andExpect(jsonPath("$.nextRuns.length()").value(0))
                .andExpect(jsonPath("$.backlogPerRefresh").value(5))
                .andExpect(jsonPath("$.backlogMinResults").value(5))
                // the light backlog search: every 30 minutes, 2 searches each time; none planned while the schedule is off
                .andExpect(jsonPath("$.backlogEveryMinutes").value(AdminSettings.DEFAULT_BACKLOG_EVERY_MINUTES))
                .andExpect(jsonPath("$.backlogPerRun").value(AdminSettings.DEFAULT_BACKLOG_PER_RUN))
                .andExpect(jsonPath("$.nextBacklogSearch").isEmpty())
                // the closed-job rules as they were before they became settings: 2 reads, 30 days, 30 days
                .andExpect(jsonPath("$.closeAfterMissingReads").value(ClosedJobService.DEFAULT_MISSING_READS))
                .andExpect(jsonPath("$.closeNotSeenDays").value(ClosedJobService.DEFAULT_NOT_SEEN_DAYS))
                .andExpect(jsonPath("$.deleteClosedAfterDays").value(MaintenanceService.DELETE_CLOSED_AFTER_DAYS));
        assertThat(refresh.nextScheduledRun()).isNull();
        assertThat(refresh.nextBacklogSearch()).isNull();
        assertThat(List.of(AdminSettings.DEFAULT_BACKLOG_EVERY_MINUTES, AdminSettings.DEFAULT_BACKLOG_PER_RUN)).containsExactly(30, 2);
        assertThat(List.of(ClosedJobService.DEFAULT_MISSING_READS, ClosedJobService.DEFAULT_NOT_SEEN_DAYS,
                MaintenanceService.DELETE_CLOSED_AFTER_DAYS)).containsExactly(2, 30, 30);
    }

    @Test
    void theSettingsShowTheScheduleInPlainEnglishWithItsNextThreeRuns() throws Exception {
        // stored straight away, without planning it: the test must not plan a real refresh within hours
        store.set(AdminSettings.REFRESH_CRON, "0 15 */4 * * *");

        JsonNode settings = getJson("/api/admin/settings");

        assertThat(settings.path("refreshCron").asString()).isEqualTo("0 15 */4 * * *");
        assertThat(settings.path("refreshCronText").asString()).isEqualTo("every 4 hours, at minute 15");
        assertThat(settings.path("nextRuns")).hasSize(3);
        Instant first = Instant.parse(settings.path("nextRuns").path(0).asString());
        Instant second = Instant.parse(settings.path("nextRuns").path(1).asString());
        assertThat(first).isEqualTo(nextRunOf("0 15 */4 * * *"));
        assertThat(second).isAfter(first);
    }

    @Test
    void savingStoresTheScheduleAndTheBacklogNumbers() throws Exception {
        String cron = farAwayAt(3);

        save("{\"refreshCron\":\"" + cron + "\",\"backlogPerRefresh\":7,\"backlogMinResults\":3}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshCron").value(cron))
                .andExpect(jsonPath("$.refreshCronText").isNotEmpty())
                .andExpect(jsonPath("$.nextRuns.length()").value(3))
                .andExpect(jsonPath("$.backlogPerRefresh").value(7))
                .andExpect(jsonPath("$.backlogMinResults").value(3));

        assertThat(store.get(AdminSettings.REFRESH_CRON)).contains(cron);
        // a field left out keeps its value
        save("{\"backlogMinResults\":9}").andExpect(jsonPath("$.backlogPerRefresh").value(7))
                .andExpect(jsonPath("$.refreshCron").value(cron));
    }

    @Test
    void changingTheScheduleMovesThePlannedRefreshAtOnce() throws Exception {
        String atThree = farAwayAt(3);
        String atFour = farAwayAt(4);

        save("{\"refreshCron\":\"" + atThree + "\"}").andExpect(status().isOk());
        Instant planned = refresh.nextScheduledRun();
        assertThat(planned).isCloseTo(nextRunOf(atThree), TOLERANCE);

        save("{\"refreshCron\":\"" + atFour + "\"}").andExpect(status().isOk());
        Instant replanned = refresh.nextScheduledRun();
        assertThat(replanned).isCloseTo(nextRunOf(atFour), TOLERANCE);
        assertThat(Duration.between(planned, replanned)).isCloseTo(Duration.ofHours(1), Duration.ofSeconds(5));

        // several changes in a row still leave one plan: the latest, also on the Overview
        save("{\"refreshCron\":\"" + atThree + "\"}");
        save("{\"refreshCron\":\"" + atFour + "\"}");
        assertThat(refresh.nextScheduledRun()).isCloseTo(nextRunOf(atFour), TOLERANCE);
        Instant shown = Instant.parse(getJson("/api/admin/overview").path("nextRefresh").asString());
        assertThat(shown).isCloseTo(nextRunOf(atFour), TOLERANCE);
    }

    @Test
    void aDashTurnsTheScheduledRefreshOff() throws Exception {
        save("{\"refreshCron\":\"" + farAwayAt(3) + "\"}").andExpect(status().isOk());
        assertThat(refresh.nextScheduledRun()).isNotNull();

        save("{\"refreshCron\":\" - \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshCron").value("-"))
                .andExpect(jsonPath("$.refreshCronText").value("off: no scheduled refresh"))
                .andExpect(jsonPath("$.nextRuns.length()").value(0));

        assertThat(refresh.nextScheduledRun()).isNull();
        assertThat(getJson("/api/admin/overview").path("nextRefresh").isNull()).isTrue();
    }

    @Test
    void aWrongScheduleIsRefusedWithAClearMessageAndNothingIsSaved() throws Exception {
        String saved = farAwayAt(3);
        save("{\"refreshCron\":\"" + saved + "\"}").andExpect(status().isOk());

        save("{\"refreshCron\":\"0 */4 * * *\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(Matchers.allOf(Matchers.startsWith("Not a valid schedule"),
                        Matchers.containsString("6 fields"), Matchers.containsString("second minute hour day month weekday"))));
        save("{\"refreshCron\":\"every four hours\"}").andExpect(status().isBadRequest());
        save("{\"refreshCron\":\"0 61 * * * *\"}").andExpect(status().isBadRequest());
        save("{\"refreshCron\":\"   \"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(Matchers.containsString("or - to turn the scheduled refresh off")));
        save("{\"refreshCron\":\"0 */10 * * * *\"}")                                  // every 10 minutes
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(Matchers.containsString("more than once an hour")));
        save("{\"refreshCron\":\"0 0 0 30 2 *\"}")                                     // 30 February
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("This schedule never runs: check the day and the month"));
        // a good schedule with a wrong number is refused as a whole
        save("{\"refreshCron\":\"0 0 9 * * *\",\"backlogPerRefresh\":500}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Backlog searches per refresh must be between 0 and 10"));
        save("{\"backlogMinResults\":0}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("The backlog threshold (jobs found) must be between 1 and 100"));
        save("not json").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("The request is not a valid JSON object"));

        assertThat(store.get(AdminSettings.REFRESH_CRON)).contains(saved);
        assertThat(refresh.nextScheduledRun()).isCloseTo(nextRunOf(saved), TOLERANCE);
    }

    @Test
    void theBacklogLimitsHoldForTheConfigAndForValuesEditedInTheDatabase() {
        // jobhunter.backlog.per-refresh: 50 and min-results: 0 in a config file: the form's limits still apply
        AdminSettings fromConfig = new AdminSettings(store, props, 50, 0);

        assertThat(fromConfig.backlogPerRefresh()).isEqualTo(AdminSettings.MAX_BACKLOG_PER_REFRESH);
        assertThat(fromConfig.backlogMinResults()).isEqualTo(1);
        store.set(AdminSettings.BACKLOG_PER_REFRESH, "1000");                 // edited by hand in the database
        assertThat(fromConfig.backlogPerRefresh()).isEqualTo(AdminSettings.MAX_BACKLOG_PER_REFRESH);
        store.set(AdminSettings.BACKLOG_PER_REFRESH, "-3");
        assertThat(fromConfig.backlogPerRefresh()).isZero();
    }

    @Test
    void manyChangesLeaveExactlyOnePlanAndTheDashStopsIt() throws Exception {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.initialize();
        AtomicInteger starts = new AtomicInteger();
        // A RefreshService of its own that only counts its scheduled starts: it has no source to read
        RefreshService counting = new RefreshService(List.of(), ingest, runs, props, settings, backlog, closedJobs,
                scheduler) {
            @Override
            public void scheduled() {
                starts.incrementAndGet();
            }
        };
        try {
            store.set(AdminSettings.REFRESH_CRON, "* * * * * *");     // every second: stored directly, the form refuses it
            for (int i = 0; i < 5; i++) counting.reschedule();
            Thread.sleep(3_500);
            assertThat(starts.get()).isBetween(2, 5);                // one plan: 3 or 4 starts (five plans: about 17)

            store.set(AdminSettings.REFRESH_CRON, AdminSettings.TURNED_OFF);
            counting.reschedule();
            int whenTurnedOff = starts.get();
            Thread.sleep(2_000);
            assertThat(starts.get()).isLessThanOrEqualTo(whenTurnedOff + 1);    // at most one that was already starting
        } finally {
            counting.stop();
            scheduler.shutdown();
        }
    }

    @Test
    void hourlyIsTheMostOftenAllowed() {
        assertThat(AdminSettings.checkedCron("0 0 * * * *")).isEqualTo("0 0 * * * *");
        assertThat(AdminSettings.checkedCron("  0  15   */4 * * * ")).isEqualTo("0 15 */4 * * *");
        assertThat(AdminSettings.checkedCron("@daily")).isEqualTo("@daily");
    }

    // ------------------------------------------------------------------ closed jobs

    @Test
    void savingTheClosedJobNumbersStoresThemAndAFieldLeftOutKeepsItsValue() throws Exception {
        saveClosedJobs("{\"closeAfterMissingReads\":3,\"closeNotSeenDays\":45,\"deleteClosedAfterDays\":0}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.closeAfterMissingReads").value(3))
                .andExpect(jsonPath("$.closeNotSeenDays").value(45))
                .andExpect(jsonPath("$.deleteClosedAfterDays").value(AdminSettings.NEVER_DELETE))
                .andExpect(jsonPath("$.backlogPerRefresh").value(5));            // the other settings stay as they were

        saveClosedJobs("{\"deleteClosedAfterDays\":90}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleteClosedAfterDays").value(90))
                .andExpect(jsonPath("$.closeAfterMissingReads").value(3))
                .andExpect(jsonPath("$.closeNotSeenDays").value(45));
        assertThat(getJson("/api/admin/settings").path("closeNotSeenDays").asInt()).isEqualTo(45);
        assertThat(settings.closeAfterMissingReads()).isEqualTo(3);
        assertThat(settings.deleteClosedAfterDays()).isEqualTo(90);
    }

    @Test
    void wrongClosedJobNumbersAreRefusedWithAClearMessageAndNothingIsSaved() throws Exception {
        String reads = "Missed reads before a job is closed must be between 1 and 10";
        String notSeen = "Days unseen before a job is closed must be between 7 and 365";
        String delete = "Days before a closed job is deleted must be between 7 and 365, or 0 for never";

        saveClosedJobs("{\"closeAfterMissingReads\":0}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(reads));
        saveClosedJobs("{\"closeAfterMissingReads\":11}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(reads));
        saveClosedJobs("{\"closeNotSeenDays\":6}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(notSeen));
        saveClosedJobs("{\"closeNotSeenDays\":366}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(notSeen));
        saveClosedJobs("{\"deleteClosedAfterDays\":6}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(delete));
        saveClosedJobs("{\"deleteClosedAfterDays\":-1}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(delete));
        saveClosedJobs("{\"deleteClosedAfterDays\":366}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(delete));
        // a good number with a wrong one is refused as a whole
        saveClosedJobs("{\"closeAfterMissingReads\":4,\"closeNotSeenDays\":3}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(notSeen));
        saveClosedJobs("{\"closeNotSeenDays\":\"soon\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("The request is not a valid JSON object"));
        saveClosedJobs("not json").andExpect(status().isBadRequest());

        assertThat(settings.closeAfterMissingReads()).isEqualTo(ClosedJobService.DEFAULT_MISSING_READS);
        assertThat(settings.closeNotSeenDays()).isEqualTo(ClosedJobService.DEFAULT_NOT_SEEN_DAYS);
        assertThat(settings.deleteClosedAfterDays()).isEqualTo(MaintenanceService.DELETE_CLOSED_AFTER_DAYS);
    }

    @Test
    void closedJobNumbersEditedInTheDatabaseStayWithinTheFormsLimits() {
        store.set(AdminSettings.CLOSE_AFTER_MISSING_READS, "0");
        assertThat(settings.closeAfterMissingReads()).isEqualTo(AdminSettings.MIN_MISSING_READS);
        store.set(AdminSettings.CLOSE_AFTER_MISSING_READS, "99");
        assertThat(settings.closeAfterMissingReads()).isEqualTo(AdminSettings.MAX_MISSING_READS);
        store.set(AdminSettings.CLOSE_NOT_SEEN_DAYS, "1");
        assertThat(settings.closeNotSeenDays()).isEqualTo(AdminSettings.MIN_CLOSED_JOB_DAYS);
        store.set(AdminSettings.CLOSE_NOT_SEEN_DAYS, "a month");                 // not a number: the default
        assertThat(settings.closeNotSeenDays()).isEqualTo(ClosedJobService.DEFAULT_NOT_SEEN_DAYS);
        store.set(AdminSettings.DELETE_CLOSED_AFTER_DAYS, "3");
        assertThat(settings.deleteClosedAfterDays()).isEqualTo(AdminSettings.MIN_CLOSED_JOB_DAYS);
        store.set(AdminSettings.DELETE_CLOSED_AFTER_DAYS, "5000");
        assertThat(settings.deleteClosedAfterDays()).isEqualTo(AdminSettings.MAX_CLOSED_JOB_DAYS);
        store.set(AdminSettings.DELETE_CLOSED_AFTER_DAYS, "-5");                 // below 0: never, the safe side
        assertThat(settings.deleteClosedAfterDays()).isEqualTo(AdminSettings.NEVER_DELETE);
    }

    @Test
    void theSettingsPageHasAClosedJobsCardThatSavesThroughItsOwnEndpoint() throws Exception {
        // The browser builds the card (admin.js): this checks what the server sends, the page and its script
        String page = mvc.perform(get("/admin/settings").with(as(admin))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String script = mvc.perform(get("/admin.js").with(as(admin))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(page).contains("data-section=\"settings\"", "when a job counts as closed");
        assertThat(script).contains("'Closed jobs'", "'/api/admin/settings/closed-jobs'", "'Never delete'",
                "Jobs someone saved or applied for are never deleted; they stay with a Closed badge.",
                "With 1, the first read that ", "closedJobs.fill(settings)");
    }

    @Test
    void onlyTheAdminChangesTheClosedJobNumbersAndOnlyWithTheCsrfToken() throws Exception {
        // Arrange
        AppUser visitor = visitor("closed-jobs-settings-visitor");
        String body = "{\"closeAfterMissingReads\":1,\"closeNotSeenDays\":7,\"deleteClosedAfterDays\":0}";

        // Act + Assert: a visitor, nobody logged in, the admin without the CSRF token
        mvc.perform(put("/api/admin/settings/closed-jobs").with(as(visitor)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mvc.perform(put("/api/admin/settings/closed-jobs").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/admin/settings/closed-jobs").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/settings").with(as(visitor))).andExpect(status().isForbidden());

        // nothing was saved
        assertThat(settings.closeAfterMissingReads()).isEqualTo(ClosedJobService.DEFAULT_MISSING_READS);
        assertThat(settings.closeNotSeenDays()).isEqualTo(ClosedJobService.DEFAULT_NOT_SEEN_DAYS);
        assertThat(settings.deleteClosedAfterDays()).isEqualTo(MaintenanceService.DELETE_CLOSED_AFTER_DAYS);
    }

    // ------------------------------------------------------------------ the light backlog search

    @Test
    void theBacklogSearchPaceIsSavedAndPlannedAtOnceWhileTheScheduleIsOn() throws Exception {
        // Act
        save("{\"refreshCron\":\"" + farAwayAt(3) + "\",\"backlogEveryMinutes\":45,\"backlogPerRun\":3}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.backlogEveryMinutes").value(45))
                .andExpect(jsonPath("$.backlogPerRun").value(3))
                .andExpect(jsonPath("$.nextBacklogSearch").isNotEmpty());

        // Assert: the first light backlog search is 45 minutes from now, long before the refresh months away
        Instant expected = Instant.now().plus(Duration.ofMinutes(45));
        assertThat(refresh.nextBacklogSearch()).isCloseTo(expected, TOLERANCE);
        assertThat(store.get(AdminSettings.BACKLOG_EVERY_MINUTES)).contains("45");
        assertThat(store.get(AdminSettings.BACKLOG_PER_RUN)).contains("3");
        // a field left out keeps its value; a new pace replaces the plan
        save("{\"backlogEveryMinutes\":15}").andExpect(jsonPath("$.backlogPerRun").value(3));
        assertThat(refresh.nextBacklogSearch()).isCloseTo(Instant.now().plus(Duration.ofMinutes(15)), TOLERANCE);
    }

    @Test
    void theDashStopsTheBacklogSearchToo() throws Exception {
        save("{\"refreshCron\":\"" + farAwayAt(3) + "\"}").andExpect(status().isOk());
        assertThat(refresh.nextBacklogSearch()).isCloseTo(
                Instant.now().plus(Duration.ofMinutes(AdminSettings.DEFAULT_BACKLOG_EVERY_MINUTES)), TOLERANCE);

        save("{\"refreshCron\":\"-\"}").andExpect(status().isOk()).andExpect(jsonPath("$.nextBacklogSearch").isEmpty());

        assertThat(refresh.nextBacklogSearch()).isNull();
    }

    @Test
    void aWrongBacklogSearchPaceIsRefusedWithAClearMessageAndNothingIsSaved() throws Exception {
        save("{\"backlogEveryMinutes\":14}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Backlog search every N minutes must be between 15 and 240"));
        save("{\"backlogEveryMinutes\":241}").andExpect(status().isBadRequest());
        save("{\"backlogPerRun\":0}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Backlog searches per run must be between 1 and 10"));
        save("{\"backlogPerRun\":11}").andExpect(status().isBadRequest());
        // a good number with a wrong one is refused as a whole
        save("{\"backlogEveryMinutes\":60,\"backlogPerRun\":50}").andExpect(status().isBadRequest());

        assertThat(store.get(AdminSettings.BACKLOG_EVERY_MINUTES)).isEmpty();
        assertThat(store.get(AdminSettings.BACKLOG_PER_RUN)).isEmpty();
        assertThat(settings.backlogEveryMinutes()).isEqualTo(AdminSettings.DEFAULT_BACKLOG_EVERY_MINUTES);
        assertThat(settings.backlogPerRun()).isEqualTo(AdminSettings.DEFAULT_BACKLOG_PER_RUN);
    }

    @Test
    void backlogSearchNumbersEditedInTheDatabaseStayWithinTheFormsLimits() {
        store.set(AdminSettings.BACKLOG_EVERY_MINUTES, "1");
        store.set(AdminSettings.BACKLOG_PER_RUN, "500");
        assertThat(settings.backlogEveryMinutes()).isEqualTo(AdminSettings.MIN_BACKLOG_EVERY_MINUTES);
        assertThat(settings.backlogPerRun()).isEqualTo(AdminSettings.MAX_BACKLOG_PER_RUN);

        store.set(AdminSettings.BACKLOG_EVERY_MINUTES, "every hour");
        assertThat(settings.backlogEveryMinutes()).isEqualTo(AdminSettings.DEFAULT_BACKLOG_EVERY_MINUTES);
    }

    @Test
    void onlyTheAdminChangesTheBacklogSearchPace() throws Exception {
        // Arrange
        AppUser visitor = visitor("backlog-pace-visitor");
        String body = "{\"backlogEveryMinutes\":15,\"backlogPerRun\":10}";

        // Act + Assert: a visitor, nobody logged in, the admin without the CSRF token
        mvc.perform(put("/api/admin/settings").with(as(visitor)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mvc.perform(put("/api/admin/settings").with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/admin/settings").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());

        // nothing was saved
        assertThat(store.get(AdminSettings.BACKLOG_EVERY_MINUTES)).isEmpty();
        assertThat(store.get(AdminSettings.BACKLOG_PER_RUN)).isEmpty();
    }

    @Test
    void theSettingsPageHasTheBacklogSearchPaceOnTheBacklogCard() throws Exception {
        String script = mvc.perform(get("/admin.js").with(as(admin))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(script).contains("'Backlog search every N minutes ('", "'Backlog searches per run ('",
                "backlogEveryMinutes: Number(everyMinutes.value)", "backlogPerRun: Number(perRun.value)",
                "'Next backlog search: '");
    }
}
