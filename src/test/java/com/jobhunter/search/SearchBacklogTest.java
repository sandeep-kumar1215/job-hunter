package com.jobhunter.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.scheduling.TaskScheduler;

import com.jobhunter.admin.AdminSettings;
import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.config.AppProperties;
import com.jobhunter.model.Job;
import com.jobhunter.model.SourceRun;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.repo.SourceRunRepository;
import com.jobhunter.service.ClosedJobService;
import com.jobhunter.service.IngestService;
import com.jobhunter.service.RefreshService;
import com.jobhunter.source.JobSource;
import com.jobhunter.source.RawJob;

/**
 * The search backlog: the scheduled refresh explores the most searched WAITING searches (and old FETCHED ones people
 * still search), marks them FETCHED when a source answered, counts a failed attempt when every source failed (FAILED
 * after 3 in a row), and never touches the IGNORED ones; the admin lists, ignores, restores and retries them.
 * The refresh here is a RefreshService with fake sources, so no test ever reaches a real job site.
 */
class SearchBacklogTest extends AdminTestSupport {

    private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");

    @Autowired SearchBacklogRepository backlog;
    @Autowired SearchBacklogService backlogService;
    @Autowired AdminSettings settings;
    @Autowired IngestService ingest;
    @Autowired SourceRunRepository runs;
    @Autowired AppProperties props;
    @Autowired ClosedJobService closedJobs;
    @Autowired TaskScheduler scheduler;
    @Autowired JobRepository jobs;

    private RefreshService refresh;
    private final FakeBoard board = new FakeBoard();

    /** A searchable job board that remembers what it was asked and finds nothing. */
    static class FakeBoard implements JobSource {
        final List<List<String>> searches = Collections.synchronizedList(new ArrayList<>());

        @Override public String name() { return "fake-board"; }
        @Override public String description() { return "test board"; }
        @Override public List<RawJob> fetch() { return List.of(); }
        @Override public boolean searchable() { return true; }
        @Override public List<RawJob> search(List<String> terms) throws IOException {
            searches.add(List.copyOf(terms));
            return List.of();
        }
    }

    /** A searchable job board whose list works but whose search always fails, like a site answering HTTP 503. */
    static class FailingBoard extends FakeBoard {
        @Override public String name() { return "failing-board"; }
        @Override public List<RawJob> search(List<String> terms) throws IOException {
            searches.add(List.copyOf(terms));
            throw new IOException("HTTP 503 Service Unavailable");
        }
    }

    @BeforeEach
    void freshBacklogAndARefreshWithAFakeBoard() {
        backlog.deleteAll();
        backlogService.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        refresh = refreshWith(board);
    }

    private RefreshService refreshWith(JobSource... sources) {
        return new RefreshService(List.of(sources), ingest, runs, props, settings, backlogService, closedJobs, scheduler);
    }

    @AfterEach
    void putBackTheClockAndTheSetting() {
        backlogService.setClock(Clock.systemUTC());
        settings.change(new AdminSettings.Change(null, 5, null));
        settings.change(new AdminSettings.Change(null, null, null, null, AdminSettings.DEFAULT_BACKLOG_PER_RUN));
        refresh.stop();
    }

    /** A backlog row as people's searches leave it. */
    private SearchBacklog searched(String query, int users, int searches, BacklogStatus status, Instant lastFetchedAt) {
        SearchBacklog row = new SearchBacklog(query);
        for (int i = 0; i < searches; i++) row.countSearch(0, users, NOW.minus(Duration.ofDays(1)));
        row.setStatus(status);
        row.setLastFetchedAt(lastFetchedAt);
        return backlog.save(row);
    }

    private void runTheScheduledRefresh() {
        runTheScheduledRefresh(refresh);
    }

    @Test
    void theScheduledRefreshExploresTheTopSearchesAndMarksThemFetched() {
        settings.change(new AdminSettings.Change(null, 3, null));
        SearchBacklog mostPeople = searched("data analyst", 4, 4, BacklogStatus.WAITING, null);
        SearchBacklog second = searched("hr recruiter", 2, 9, BacklogStatus.WAITING, null);
        SearchBacklog third = searched("sap fico", 2, 3, BacklogStatus.WAITING, null);
        SearchBacklog fourth = searched("tableau", 1, 50, BacklogStatus.WAITING, null);    // one person, many times

        runTheScheduledRefresh();

        assertThat(board.searches).containsExactly(List.of("data analyst", "hr recruiter", "sap fico"));
        for (SearchBacklog explored : List.of(mostPeople, second, third)) {
            SearchBacklog row = backlog.findById(explored.getId()).orElseThrow();
            assertThat(row.getStatus()).as(row.getQuery()).isEqualTo(BacklogStatus.FETCHED);
            assertThat(row.getLastFetchedAt()).as(row.getQuery()).isEqualTo(NOW);
        }
        assertThat(backlog.findById(fourth.getId()).orElseThrow().getStatus()).isEqualTo(BacklogStatus.WAITING);
    }

    @Test
    void anIgnoredSearchIsNeverExplored() {
        SearchBacklog ignored = searched("crypto trader", 9, 99, BacklogStatus.IGNORED, null);
        searched("java fresher", 1, 1, BacklogStatus.WAITING, null);

        runTheScheduledRefresh();

        assertThat(board.searches).containsExactly(List.of("java fresher"));
        SearchBacklog row = backlog.findById(ignored.getId()).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(BacklogStatus.IGNORED);
        assertThat(row.getLastFetchedAt()).isNull();
    }

    @Test
    void aFetchedSearchIsExploredAgainAfterSevenDaysOnlyWhenPeopleStillSearchIt() {
        // fetched 8 days ago and searched yesterday: due again
        searched("devops intern", 1, 1, BacklogStatus.FETCHED, NOW.minus(Duration.ofDays(8)));
        // fetched 8 days ago, nobody searched it since: not due
        SearchBacklog quiet = searched("cobol developer", 1, 1, BacklogStatus.FETCHED, NOW.minus(Duration.ofDays(8)));
        backlog.save(withLastSearchedAt(quiet, NOW.minus(Duration.ofDays(9))));
        // fetched 3 days ago: too soon
        searched("rust developer", 1, 1, BacklogStatus.FETCHED, NOW.minus(Duration.ofDays(3)));

        runTheScheduledRefresh();

        assertThat(board.searches).containsExactly(List.of("devops intern"));
    }

    private SearchBacklog withLastSearchedAt(SearchBacklog row, Instant at) {
        SearchBacklog fresh = backlog.findById(row.getId()).orElseThrow();
        fresh.countSearch(0, fresh.getUsers(), at);
        return fresh;
    }

    @Test
    void noBacklogSearchesPerRefreshLeavesTheBacklogAlone() {
        settings.change(new AdminSettings.Change(null, 0, null));
        searched("data analyst", 4, 4, BacklogStatus.WAITING, null);

        runTheScheduledRefresh();

        assertThat(board.searches).isEmpty();
    }

    @Test
    void fetchNowExploresOneSearchAtOnceAndAnIgnoredOneStaysIgnored() {
        SearchBacklog waiting = searched("ui designer", 1, 1, BacklogStatus.WAITING, null);
        SearchBacklog ignored = searched("astrologer", 1, 1, BacklogStatus.IGNORED, null);

        assertThat(refresh.exploreBacklogNow(waiting)).isTrue();
        await().atMost(Duration.ofSeconds(20)).until(() -> !refresh.running());
        assertThat(refresh.exploreBacklogNow(ignored)).isTrue();
        await().atMost(Duration.ofSeconds(20)).until(() -> !refresh.running());

        assertThat(board.searches).containsExactly(List.of("ui designer"), List.of("astrologer"));
        assertThat(backlog.findById(waiting.getId()).orElseThrow().getStatus()).isEqualTo(BacklogStatus.FETCHED);
        SearchBacklog stillIgnored = backlog.findById(ignored.getId()).orElseThrow();
        assertThat(stillIgnored.getStatus()).isEqualTo(BacklogStatus.IGNORED);
        assertThat(stillIgnored.getLastFetchedAt()).isEqualTo(NOW);
    }

    @Test
    void theBacklogIsNeverExploredWhileAnotherRefreshRuns() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        JobSource slowFeed = new JobSource() {
            @Override public String name() { return "slow-feed"; }
            @Override public String description() { return "test feed that waits"; }
            @Override public List<RawJob> fetch() throws InterruptedException {
                release.await();
                return List.of();
            }
        };
        RefreshService busy = refreshWith(board, slowFeed);
        SearchBacklog waiting = searched("ui designer", 1, 1, BacklogStatus.WAITING, null);
        try {
            assertThat(busy.start(null)).isTrue();                       // "Refresh all" is reading the slow feed

            assertThat(busy.exploreBacklogNow(waiting)).isFalse();      // "Fetch now" must wait for its turn
            busy.scheduled();                                            // the schedule skips this time
            release.countDown();
            await().atMost(Duration.ofSeconds(20)).until(() -> !busy.running());

            assertThat(board.searches).isEmpty();
            assertThat(backlog.findById(waiting.getId()).orElseThrow().getStatus()).isEqualTo(BacklogStatus.WAITING);
        } finally {
            release.countDown();
            busy.stop();
        }
    }

    @Test
    void aSourceRestingAfterThreeFailuresIsLeftAloneByTheScheduleButNotByFetchNow() {
        FakeBoard tired = new FakeBoard() {
            @Override public String name() { return "tired-board"; }
        };
        List<SourceRun> failures = new ArrayList<>();
        for (int minutes = 3; minutes >= 1; minutes--) failures.add(failedRun("tired-board", Duration.ofMinutes(minutes)));
        runs.saveAll(failures);
        RefreshService withTiredBoard = refreshWith(tired);
        SearchBacklog waiting = searched("ui designer", 1, 1, BacklogStatus.WAITING, null);
        try {
            withTiredBoard.scheduled();
            await().atMost(Duration.ofSeconds(20)).until(() -> !withTiredBoard.running());

            assertThat(tired.searches).isEmpty();                    // the schedule lets the failing board rest
            assertThat(backlog.findById(waiting.getId()).orElseThrow().getStatus()).isEqualTo(BacklogStatus.WAITING);

            assertThat(withTiredBoard.exploreBacklogNow(waiting)).isTrue();     // "Fetch now" is by hand: it asks
            await().atMost(Duration.ofSeconds(20)).until(() -> !withTiredBoard.running());

            assertThat(tired.searches).containsExactly(List.of("ui designer"));
            assertThat(backlog.findById(waiting.getId()).orElseThrow().getStatus()).isEqualTo(BacklogStatus.FETCHED);
        } finally {
            withTiredBoard.stop();
            runs.deleteAll(failures);
        }
    }

    /** A run of the source that failed this long ago. */
    private static SourceRun failedRun(String source, Duration ago) {
        SourceRun run = new SourceRun();
        run.setSource(source);
        run.setStartedAt(Instant.now().minus(ago));
        run.setFinishedAt(run.getStartedAt());
        run.setOutcome("error");
        return run;
    }

    @Test
    void theAdminListsTheBacklogMostSearchedFirstAndByStatus() throws Exception {
        searched("hr recruiter", 2, 9, BacklogStatus.WAITING, null);
        searched("data analyst", 4, 4, BacklogStatus.WAITING, null);
        searched("crypto trader", 1, 1, BacklogStatus.IGNORED, null);

        mvc.perform(get("/api/admin/search-backlog").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(PageResult.DEFAULT_SIZE))
                .andExpect(jsonPath("$.pages").value(1))
                .andExpect(jsonPath("$.items[0].query").value("data analyst"))
                .andExpect(jsonPath("$.items[0].users").value(4))
                .andExpect(jsonPath("$.items[0].searches").value(4))
                .andExpect(jsonPath("$.items[0].status").value("WAITING"))
                .andExpect(jsonPath("$.items[1].query").value("hr recruiter"));
        mvc.perform(get("/api/admin/search-backlog").param("status", "ignored").param("size", "1").with(as(admin)))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].query").value("crypto trader"));
        mvc.perform(get("/api/admin/search-backlog").param("status", "DONE").with(as(admin)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Status must be WAITING, FETCHED, FAILED or IGNORED"));
    }

    @Test
    void theAdminIgnoresAndRestoresASearchButCannotSetFetched() throws Exception {
        SearchBacklog row = searched("astrologer", 1, 1, BacklogStatus.WAITING, null);

        mvc.perform(patch("/api/admin/search-backlog/" + row.getId()).with(as(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"IGNORED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IGNORED"));
        assertThat(backlog.findById(row.getId()).orElseThrow().getStatus()).isEqualTo(BacklogStatus.IGNORED);

        mvc.perform(patch("/api/admin/search-backlog/" + row.getId()).with(as(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"waiting\"}"))
                .andExpect(jsonPath("$.status").value("WAITING"));
        mvc.perform(patch("/api/admin/search-backlog/" + row.getId()).with(as(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"FETCHED\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Status must be IGNORED or WAITING"));
        mvc.perform(patch("/api/admin/search-backlog/999999").with(as(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"IGNORED\"}"))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ explores in which every source failed

    private void runTheScheduledRefresh(RefreshService service) {
        service.scheduled();
        await().atMost(Duration.ofSeconds(20)).until(() -> !service.running());
    }

    @Test
    void whenEverySourceFailsTheSearchStaysWaitingWithOneMoreFailedAttemptAndTheReason() {
        // Arrange: the only searchable board fails every search
        FailingBoard failing = new FailingBoard();
        RefreshService withFailingBoard = refreshWith(failing);
        SearchBacklog waiting = searched("kotlin android", 1, 1, BacklogStatus.WAITING, null);
        try {
            // Act
            runTheScheduledRefresh(withFailingBoard);

            // Assert: it was asked, but nothing was fetched
            assertThat(failing.searches).containsExactly(List.of("kotlin android"));
            SearchBacklog row = backlog.findById(waiting.getId()).orElseThrow();
            assertThat(row.getStatus()).isEqualTo(BacklogStatus.WAITING);
            assertThat(row.getFailedAttempts()).isEqualTo(1);
            assertThat(row.getLastError()).contains("failing-board failed", "HTTP 503");
            assertThat(row.getLastFetchedAt()).isNull();
        } finally {
            withFailingBoard.stop();
        }
    }

    @Test
    void afterThreeFailedExploresInARowTheSearchIsFailedAndTheScheduleLeavesItAlone() {
        // Arrange
        FailingBoard failing = new FailingBoard();
        RefreshService withFailingBoard = refreshWith(failing);
        SearchBacklog waiting = searched("kotlin android", 1, 1, BacklogStatus.WAITING, null);
        try {
            // Act: one scheduled refresh more than the failures allowed
            for (int i = 0; i <= SearchBacklogService.MAX_FAILED_ATTEMPTS; i++) runTheScheduledRefresh(withFailingBoard);

            // Assert: the last refresh did not ask again
            assertThat(failing.searches).hasSize(SearchBacklogService.MAX_FAILED_ATTEMPTS);
            SearchBacklog row = backlog.findById(waiting.getId()).orElseThrow();
            assertThat(row.getStatus()).isEqualTo(BacklogStatus.FAILED);
            assertThat(row.getFailedAttempts()).isEqualTo(SearchBacklogService.MAX_FAILED_ATTEMPTS);
            assertThat(row.getLastError()).contains("HTTP 503");
            assertThat(row.getLastFetchedAt()).isNull();
        } finally {
            withFailingBoard.stop();
        }
    }

    @Test
    void oneSourceThatAnswersIsEnoughToFetchTheSearchAndItClearsEarlierFailures() {
        // Arrange: two failed attempts already; now one board fails and the other answers
        FailingBoard failing = new FailingBoard();
        RefreshService withBothBoards = refreshWith(failing, board);
        SearchBacklog row = searched("kotlin android", 1, 1, BacklogStatus.WAITING, null);
        row.failedAttempt("remotive failed (timeout)");
        row.failedAttempt("remotive failed (timeout)");
        backlog.save(row);
        try {
            // Act
            runTheScheduledRefresh(withBothBoards);

            // Assert
            SearchBacklog fetched = backlog.findById(row.getId()).orElseThrow();
            assertThat(fetched.getStatus()).isEqualTo(BacklogStatus.FETCHED);
            assertThat(fetched.getLastFetchedAt()).isEqualTo(NOW);
            assertThat(fetched.getFailedAttempts()).isZero();
            assertThat(fetched.getLastError()).isNull();
        } finally {
            withBothBoards.stop();
        }
    }

    @Test
    void theAdminSeesWhyASearchFailedAndRetriesItWithFreshAttempts() throws Exception {
        // Arrange: a search that failed three times
        SearchBacklog row = searched("kotlin android", 1, 1, BacklogStatus.WAITING, null);
        for (int i = 0; i < SearchBacklogService.MAX_FAILED_ATTEMPTS; i++) {
            backlogService.markFailed(List.of(row.getId()), "remotive failed (HTTP 503)");
        }
        assertThat(backlogService.dueForExplore(10)).extracting(SearchBacklog::getId).doesNotContain(row.getId());

        // Act + Assert: the admin's list shows the reason; FAILED cannot be chosen; WAITING is the retry
        mvc.perform(get("/api/admin/search-backlog").param("status", "FAILED").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].status").value("FAILED"))
                .andExpect(jsonPath("$.items[0].failedAttempts").value(SearchBacklogService.MAX_FAILED_ATTEMPTS))
                .andExpect(jsonPath("$.items[0].lastError").value("remotive failed (HTTP 503)"));
        mvc.perform(patch("/api/admin/search-backlog/" + row.getId()).with(as(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"FAILED\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Status must be IGNORED or WAITING"));
        mvc.perform(patch("/api/admin/search-backlog/" + row.getId()).with(as(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"WAITING\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WAITING"))
                .andExpect(jsonPath("$.failedAttempts").value(0));
        SearchBacklog retried = backlog.findById(row.getId()).orElseThrow();
        assertThat(retried.getLastError()).isNull();
        assertThat(backlogService.dueForExplore(10)).extracting(SearchBacklog::getId).contains(row.getId());
    }

    // ------------------------------------------------------------------ the light backlog search (every 30 minutes)

    @Test
    void theLightBacklogSearchExploresTheNextTwoSearchesOnly() {
        // Arrange: three waiting searches; the default is 2 each time
        searched("data analyst", 4, 4, BacklogStatus.WAITING, null);
        searched("hr recruiter", 2, 9, BacklogStatus.WAITING, null);
        SearchBacklog third = searched("sap fico", 1, 3, BacklogStatus.WAITING, null);

        // Act
        refresh.scheduledBacklogSearch();
        await().atMost(Duration.ofSeconds(20)).until(() -> !refresh.running());

        // Assert: one explore of the two most searched, the third waits for the next time
        assertThat(board.searches).containsExactly(List.of("data analyst", "hr recruiter"));
        assertThat(backlog.findById(third.getId()).orElseThrow().getStatus()).isEqualTo(BacklogStatus.WAITING);
        assertThat(backlogService.dueForExplore(10)).extracting(SearchBacklog::getQuery).containsExactly("sap fico");
    }

    @Test
    void theLightBacklogSearchFollowsTheSearchesPerRunSetting() {
        settings.change(new AdminSettings.Change(null, null, null, null, 1));
        searched("data analyst", 4, 4, BacklogStatus.WAITING, null);
        searched("hr recruiter", 2, 9, BacklogStatus.WAITING, null);

        refresh.scheduledBacklogSearch();
        await().atMost(Duration.ofSeconds(20)).until(() -> !refresh.running());

        assertThat(board.searches).containsExactly(List.of("data analyst"));
    }

    @Test
    void theLightBacklogSearchSkipsWhileAnotherRefreshRuns() {
        // Arrange: "Refresh all" is reading a slow feed
        CountDownLatch release = new CountDownLatch(1);
        RefreshService busy = refreshWith(board, slowFeed(release, new AtomicInteger()));
        SearchBacklog waiting = searched("ui designer", 1, 1, BacklogStatus.WAITING, null);
        try {
            assertThat(busy.start(null)).isTrue();

            // Act: the light backlog search comes in the middle of it
            busy.scheduledBacklogSearch();
            release.countDown();
            await().atMost(Duration.ofSeconds(20)).until(() -> !busy.running());

            // Assert: it skipped this time; the search waits for the next one
            assertThat(board.searches).isEmpty();
            assertThat(backlog.findById(waiting.getId()).orElseThrow().getStatus()).isEqualTo(BacklogStatus.WAITING);
        } finally {
            release.countDown();
            busy.stop();
        }
    }

    @Test
    void aScheduledRefreshThatComesDuringALightBacklogSearchRunsRightAfterIt() throws Exception {
        // Arrange: the light backlog search is asking a slow board; the refresh of every source comes meanwhile
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch searching = new CountDownLatch(1);
        AtomicInteger feedReads = new AtomicInteger();
        FakeBoard slowBoard = new FakeBoard() {
            @Override public String name() { return "slow-board"; }
            @Override public List<RawJob> search(List<String> terms) throws IOException {
                searching.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return super.search(terms);
            }
        };
        RefreshService both = refreshWith(slowBoard, slowFeed(new CountDownLatch(0), feedReads));
        searched("ui designer", 1, 1, BacklogStatus.WAITING, null);
        try {
            both.scheduledBacklogSearch();
            assertThat(searching.await(20, TimeUnit.SECONDS)).isTrue();

            // Act: the scheduled refresh cannot start now, so it waits (it must not be lost for 4 hours)
            both.scheduled();
            assertThat(feedReads.get()).isZero();
            release.countDown();

            // Assert: right after the backlog search, the refresh read every source
            await().atMost(Duration.ofSeconds(20)).until(() -> feedReads.get() == 1 && !both.running());
            assertThat(slowBoard.searches).containsExactly(List.of("ui designer"));
        } finally {
            release.countDown();
            both.stop();
        }
    }

    @Test
    void aBacklogSearchStoresTheJobsItFoundWithTheSearchAsFoundBySoTheJobsPageFindsThem() throws Exception {
        // Arrange: a board that finds one job for every search word
        String word = "zorblax";
        FakeBoard finding = new FakeBoard() {
            @Override public String name() { return "finding-board"; }
            @Override public List<RawJob> search(List<String> terms) throws IOException {
                super.search(terms);
                List<RawJob> found = new ArrayList<>();
                for (String term : terms) {
                    found.add(RawJob.of("finding-board").detail("Finding board").company("Acme " + word)
                            .title("Java Internship " + word).location("Pune, India")
                            .url("https://boards.example.com/acme/jobs/" + System.nanoTime()).term(term).build());
                }
                return found;
            }
        };
        RefreshService withFindingBoard = refreshWith(finding);
        String query = "java internship " + word;
        SearchBacklog waiting = searched(query, 1, 1, BacklogStatus.WAITING, null);
        try {
            // Act
            withFindingBoard.scheduledBacklogSearch();
            await().atMost(Duration.ofSeconds(20)).until(() -> !withFindingBoard.running());

            // Assert: FETCHED, the job is stored with the backlog's text as "found by", and the Jobs page lists it
            assertThat(backlog.findById(waiting.getId()).orElseThrow().getStatus()).isEqualTo(BacklogStatus.FETCHED);
            Job stored = jobs.findAll().stream().filter(j -> j.getTitle().endsWith(word)).findFirst().orElseThrow();
            assertThat(stored.getFoundBy()).isEqualTo(query);
            mvc.perform(get("/api/jobs").param("q", query).param("status", "ALL").param("mode", "all")
                            .param("days", "0").param("where", "all").with(as(admin)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].title").value("Java Internship " + word))
                    .andExpect(jsonPath("$.items[0].foundBy").value(query));
            mvc.perform(get("/api/jobs").param("foundBy", query).param("status", "ALL").param("mode", "all")
                            .param("days", "0").param("where", "all").with(as(admin)))
                    .andExpect(jsonPath("$.total").value(1));
        } finally {
            withFindingBoard.stop();
            jobs.deleteAll(jobs.findAll().stream().filter(j -> j.getTitle().endsWith(word)).toList());
        }
    }

    /** A feed of the refresh of every source that waits until released, and counts its reads. */
    private static JobSource slowFeed(CountDownLatch release, AtomicInteger reads) {
        return new JobSource() {
            @Override public String name() { return "slow-feed"; }
            @Override public String description() { return "test feed that waits"; }
            @Override public List<RawJob> fetch() throws InterruptedException {
                release.await();
                reads.incrementAndGet();
                return List.of();
            }
        };
    }
}
