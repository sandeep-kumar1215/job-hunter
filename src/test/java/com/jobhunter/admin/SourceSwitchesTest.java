package com.jobhunter.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.is;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jobhunter.config.AppProperties;
import com.jobhunter.model.AppSetting;
import com.jobhunter.repo.AppSettingRepository;
import com.jobhunter.repo.SourceRunRepository;
import com.jobhunter.search.BacklogStatus;
import com.jobhunter.search.SearchBacklog;
import com.jobhunter.search.SearchBacklogRepository;
import com.jobhunter.search.SearchBacklogService;
import com.jobhunter.security.AppUser;
import com.jobhunter.service.ClosedJobService;
import com.jobhunter.service.IngestService;
import com.jobhunter.service.RefreshService;
import com.jobhunter.service.SettingsStore;
import com.jobhunter.service.SourceSwitches;
import com.jobhunter.source.JobSource;
import com.jobhunter.source.RawJob;
import com.jobhunter.source.community.TelegramBotSource;

/**
 * Admin → Sources: every source has an On/Off switch. A source is on until the admin switches it off; a switched-off
 * source is left out of the refresh, its Run button, "Find jobs", the backlog searches and "Fetch now". Only the
 * admin may switch one (with the CSRF token), and a name no source has answers 404. The refreshes here read fake
 * sources, so no test reaches a real job site.
 */
class SourceSwitchesTest extends AdminTestSupport {

    @Autowired SourceSwitches switches;
    @Autowired SettingsStore store;
    @Autowired AppSettingRepository settingRows;
    @Autowired RefreshService appRefresh;
    @Autowired IngestService ingest;
    @Autowired SourceRunRepository runs;
    @Autowired AppProperties props;
    @Autowired AdminSettings settings;
    @Autowired SearchBacklogService backlogService;
    @Autowired SearchBacklogRepository backlog;
    @Autowired ClosedJobService closedJobs;
    @Autowired TaskScheduler scheduler;
    @Autowired TelegramBotSource bot;

    /** The refreshes a test made, stopped after it. */
    private final List<RefreshService> made = new ArrayList<>();

    /** A searchable job board that counts its reads and remembers its searches; it never finds a job. */
    static class CountingBoard implements JobSource {
        private final String name;
        final AtomicInteger reads = new AtomicInteger();
        final List<List<String>> searches = Collections.synchronizedList(new ArrayList<>());

        CountingBoard(String name) {
            this.name = name;
        }

        @Override public String name() { return name; }
        @Override public String description() { return "test board"; }
        @Override public boolean searchable() { return true; }

        @Override
        public List<RawJob> fetch() {
            reads.incrementAndGet();
            return List.of();
        }

        @Override
        public List<RawJob> search(List<String> terms) {
            searches.add(List.copyOf(terms));
            return List.of();
        }
    }

    @AfterEach
    void everySourceOnAgainAndTheRefreshesStopped() {
        made.forEach(RefreshService::stop);
        for (AppSetting row : settingRows.findAll()) {
            if (row.getName().startsWith("source.")) settingRows.delete(row);
        }
    }

    /** A refresh of these fake sources that follows the real switches. */
    private RefreshService refreshWith(JobSource... sources) {
        RefreshService refresh = new RefreshService(List.of(sources), ingest, runs, props, settings, backlogService,
                closedJobs, scheduler, switches);
        made.add(refresh);
        return refresh;
    }

    private static void waitUntilDone(RefreshService refresh) {
        await().atMost(Duration.ofSeconds(20)).until(() -> !refresh.running());
    }

    private static MockHttpServletRequestBuilder switchRequest(String source, boolean enabled) {
        return put("/api/admin/sources/" + source + "/enabled").contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":" + enabled + "}");
    }

    @Test
    void everySourceIsOnUntilTheAdminSwitchesItOff() throws Exception {
        assertThat(switches.isOn("a-source-nobody-switched")).isTrue();
        mvc.perform(get("/api/admin/sources").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(appRefresh.sources().size()))
                .andExpect(jsonPath("$[*].name", hasItems("remotive", "adzuna", "rss-feeds", "telegram-bot",
                        "email-alerts", "company-feeds", "company-discovery")))
                .andExpect(jsonPath("$[*].enabled", everyItem(is(true))))
                .andExpect(jsonPath("$[?(@.name == 'remotive')].termsNote", contains(containsString("public launch"))));
    }

    @Test
    void aSwitchedOffSourceIsLeftOutOfTheRefreshAndItsRunButton() {
        CountingBoard on = new CountingBoard("switch-test-on");
        CountingBoard off = new CountingBoard("switch-test-off");
        RefreshService refresh = refreshWith(on, off);
        switches.set(off.name(), false);

        assertThat(refresh.start(null)).isTrue();                  // "Refresh all" and the schedule
        waitUntilDone(refresh);
        assertThat(refresh.start(Set.of(off.name()))).isTrue();    // the Run button of the switched-off source
        waitUntilDone(refresh);

        assertThat(on.reads).hasValue(1);
        assertThat(off.reads).hasValue(0);
        // Not even a "skipped" run: All sources keeps showing what it found the last time it was on
        assertThat(runs.findFirstBySourceOrderByStartedAtDesc(off.name())).isEmpty();

        switches.set(off.name(), true);                            // on again: the very next refresh reads it
        refresh.start(null);
        waitUntilDone(refresh);
        assertThat(off.reads).hasValue(1);
    }

    @Test
    void aSwitchedOffSourceIsLeftOutOfFindJobsTheBacklogAndFetchNow() {
        backlog.deleteAll();
        CountingBoard on = new CountingBoard("switch-search-on");
        CountingBoard off = new CountingBoard("switch-search-off");
        RefreshService refresh = refreshWith(on, off);
        switches.set(off.name(), false);

        assertThat(refresh.explore(List.of("java"))).isTrue();     // "Find jobs"
        waitUntilDone(refresh);
        backlog.save(new SearchBacklog("kotlin developer"));
        refresh.scheduled();                                       // every source, then the backlog searches
        waitUntilDone(refresh);
        SearchBacklog fetchNow = backlog.save(new SearchBacklog("scala developer"));
        assertThat(refresh.exploreBacklogNow(fetchNow)).isTrue();  // "Fetch now"
        waitUntilDone(refresh);

        assertThat(on.searches).containsExactly(List.of("java"), List.of("kotlin developer"), List.of("scala developer"));
        assertThat(off.searches).isEmpty();
        assertThat(off.reads).hasValue(0);
    }

    @Test
    void withEverySearchableSourceOffABacklogSearchKeepsWaiting() {
        backlog.deleteAll();
        CountingBoard off = new CountingBoard("switch-all-off");
        RefreshService refresh = refreshWith(off);
        switches.set(off.name(), false);
        SearchBacklog waiting = backlog.save(new SearchBacklog("rust developer"));

        refresh.scheduled();
        waitUntilDone(refresh);

        assertThat(off.searches).isEmpty();
        // Nobody was asked, so it is no failed attempt: it waits for a source to be switched on again
        assertThat(backlog.findById(waiting.getId())).get().extracting(SearchBacklog::getStatus)
                .isEqualTo(BacklogStatus.WAITING);
    }

    @Test
    void onlyTheAdminMaySwitchASourceAndOnlyWithTheSecurityToken() throws Exception {
        AppUser visitor = visitor("switch-visitor");
        mvc.perform(get("/api/admin/sources").with(as(visitor))).andExpect(status().isForbidden());
        mvc.perform(switchRequest("remotive", false).with(csrf()).with(as(visitor))).andExpect(status().isForbidden());
        mvc.perform(switchRequest("remotive", false).with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(switchRequest("remotive", false).with(as(admin))).andExpect(status().isForbidden());   // no token
        assertThat(switches.isOn("remotive")).isTrue();

        mvc.perform(switchRequest("remotive", false).with(csrf()).with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("remotive"))
                .andExpect(jsonPath("$.enabled").value(false));
        assertThat(switches.isOn("remotive")).isFalse();
        assertThat(store.get("source.remotive.enabled")).contains("false");

        mvc.perform(switchRequest("remotive", true).with(csrf()).with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true));
        assertThat(switches.isOn("remotive")).isTrue();
    }

    @Test
    void aNameNoSourceHasIsNotFoundAndAMissingValueIsRefused() throws Exception {
        mvc.perform(switchRequest("no-such-source", false).with(csrf()).with(as(admin))).andExpect(status().isNotFound());
        assertThat(store.get(SourceSwitches.settingName("no-such-source"))).isEmpty();

        mvc.perform(put("/api/admin/sources/remotive/enabled").with(csrf()).with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("enabled")));
        assertThat(switches.isOn("remotive")).isTrue();
    }

    @Test
    void theTelegramBotSaysWhenItIsSwitchedOff() {
        // Its own poll every 2 minutes checks the same switch (the bot is not connected in tests, so it is not called)
        assertThat(bot.status()).containsEntry("switchedOn", true);
        switches.set(bot.name(), false);
        assertThat(bot.status()).containsEntry("switchedOn", false);
    }
}
