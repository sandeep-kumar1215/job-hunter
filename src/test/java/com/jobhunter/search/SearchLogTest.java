package com.jobhunter.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.assertj.core.data.TemporalUnitOffset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jobhunter.admin.AdminSettings;
import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.service.ClosedJobService;
import com.jobhunter.service.RefreshService;

/**
 * Searches the user committed on the Jobs page (record=1) go into the search log, cleaned (SearchText.forBacklog),
 * once per user and search within 10 minutes, a search typed on or corrected within 2 minutes replacing the one
 * before it; the ones that find few jobs go into the backlog as WAITING, and the jobs answer says so (searchStatus).
 */
class SearchLogTest extends AdminTestSupport {

    /** A planned time read back from the scheduler: now + the delay, to the millisecond. */
    private static final TemporalUnitOffset ABOUT = within(2, ChronoUnit.SECONDS);

    @Autowired SearchLogService searchLog;
    @Autowired SearchLogRepository logs;
    @Autowired SearchBacklogRepository backlog;
    @Autowired JobRepository jobs;
    @Autowired AdminSettings settings;
    @Autowired RefreshService refresh;

    @BeforeEach
    void emptyLogAndBacklog() {
        logs.deleteAll();
        backlog.deleteAll();
        settings.change(new AdminSettings.Change(null, null, 5));      // the default threshold: fewer than 5 jobs
    }

    @AfterEach
    void realClockAgain() {
        searchLog.setClock(Clock.systemUTC());
    }

    /** The Jobs page's request with a search the user committed (record=1): every job, any date, any score. */
    private static MockHttpServletRequestBuilder search(String q, AppUser user) {
        return typing(q, user).param("record", "1");
    }

    /** The Jobs page's request while the user is still typing: no record=1, so nothing is logged. */
    private static MockHttpServletRequestBuilder typing(String q, AppUser user) {
        return get("/api/jobs").param("q", q).param("status", "ALL").param("mode", "all").param("days", "0").with(as(user));
    }

    /**
     * A word no other test uses, so the search finds exactly the jobs a test makes. Letters only: a search with ten
     * or more digits looks like a phone number, and those never go into the backlog.
     */
    private static String unique(String word) {
        StringBuilder text = new StringBuilder(word);
        for (char digit : String.valueOf(System.nanoTime()).toCharArray()) text.append((char) ('a' + digit - '0'));
        return text.toString();
    }

    @Test
    void aSearchIsLoggedNormalisedWithWhoAndHowManyJobs() throws Exception {
        AppUser asha = visitor("log-asha");
        String word = unique("zebra");

        mvc.perform(search("  " + word.toUpperCase() + "   ANALYST ", asha)).andExpect(status().isOk());

        List<SearchLog> all = logs.findAll();
        assertThat(all).hasSize(1);
        assertThat(all.get(0).getUserId()).isEqualTo(asha.getId());
        assertThat(all.get(0).getQuery()).isEqualTo(word + " analyst");
        assertThat(all.get(0).getResults()).isZero();
        assertThat(all.get(0).getCreatedAt()).isNotNull();
    }

    @Test
    void onlyASearchWithTextIsLogged() throws Exception {
        AppUser asha = visitor("log-asha");

        mvc.perform(get("/api/jobs").with(as(asha))).andExpect(status().isOk());
        mvc.perform(search("", asha)).andExpect(status().isOk());
        mvc.perform(search("   \t ", asha)).andExpect(status().isOk());

        assertThat(logs.count()).isZero();
        assertThat(backlog.count()).isZero();
    }

    @Test
    void aTypoFixedAndTheSearchTypedOnWithinTwoMinutesIsOneSearch() throws Exception {
        // Arrange
        AppUser asha = visitor("log-kotlin");
        Instant start = Instant.parse("2026-12-23T10:00:00Z");
        String word = unique("kotlin");
        searchLog.setClock(Clock.fixed(start, ZoneOffset.UTC));
        mvc.perform(search(word + " multplatform", asha)).andExpect(status().isOk());

        // Act: a minute later, the typo fixed and a word more
        searchLog.setClock(Clock.fixed(start.plus(Duration.ofMinutes(1)), ZoneOffset.UTC));
        mvc.perform(search(word + " multiplatform developer", asha)).andExpect(status().isOk());

        // Assert
        assertThat(logs.findAll()).extracting(SearchLog::getQuery).containsExactly(word + " multiplatform developer");
    }

    @Test
    void theSameSearchWithinTenMinutesCountsOnce() throws Exception {
        AppUser asha = visitor("log-asha");
        Instant start = Instant.parse("2026-12-23T10:00:00Z");
        searchLog.setClock(Clock.fixed(start, ZoneOffset.UTC));
        String word = unique("quokka");

        // the next page, another filter, a reload: still the same search
        mvc.perform(search(word, asha).param("page", "1")).andExpect(status().isOk());
        mvc.perform(search(word.toUpperCase(), asha).param("minScore", "40")).andExpect(status().isOk());
        assertThat(logs.count()).isEqualTo(1);

        searchLog.setClock(Clock.fixed(start.plus(Duration.ofMinutes(11)), ZoneOffset.UTC));
        mvc.perform(search(word, asha)).andExpect(status().isOk());

        assertThat(logs.count()).isEqualTo(2);
        assertThat(backlog.findByQuery(word).orElseThrow().getSearches()).isEqualTo(2);
    }

    @Test
    void aSearchThatFindsFewJobsWaitsInTheBacklog() throws Exception {
        AppUser asha = visitor("log-asha");
        AppUser bilal = visitor("log-bilal");
        String word = unique("narwhal");

        mvc.perform(search(word, asha)).andExpect(jsonPath("$.total").value(0));
        mvc.perform(search(word, bilal)).andExpect(jsonPath("$.total").value(0));

        SearchBacklog row = backlog.findByQuery(word).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(BacklogStatus.WAITING);
        assertThat(row.getSearches()).isEqualTo(2);
        assertThat(row.getUsers()).isEqualTo(2);
        assertThat(row.getLastResults()).isZero();
        assertThat(row.getLastSearchedAt()).isNotNull();
        assertThat(row.getLastFetchedAt()).isNull();
    }

    @Test
    void aSearchThatFindsEnoughJobsStaysOutOfTheBacklog() throws Exception {
        AppUser asha = visitor("log-asha");
        String word = unique("pangolin");
        List<Job> found = new ArrayList<>();
        for (int i = 0; i < 5; i++) found.add(job(word + " developer " + i));
        jobs.saveAll(found);

        mvc.perform(search(word, asha)).andExpect(jsonPath("$.total").value(5));

        assertThat(logs.count()).isEqualTo(1);                            // logged, with its 5 jobs
        assertThat(logs.findAll().get(0).getResults()).isEqualTo(5);
        assertThat(backlog.findByQuery(word)).isEmpty();
    }

    @Test
    void aSearchInsideTheUsersOwnListsOrOfOneSourceOrCompanyIsNotLogged() throws Exception {
        AppUser asha = visitor("log-asha");
        String word = unique("tapir");

        mvc.perform(searchIn("SAVED", word, asha)).andExpect(status().isOk());                  // her own Saved list
        mvc.perform(searchIn("APPLIED", word, asha)).andExpect(status().isOk());
        mvc.perform(searchIn("ALL", word, asha).param("source", "remotive")).andExpect(status().isOk());
        mvc.perform(searchIn("ALL", word, asha).param("company", "Acme")).andExpect(status().isOk());
        mvc.perform(searchIn("ALL", word, asha).param("foundBy", "java")).andExpect(status().isOk());

        assertThat(logs.count()).isZero();
        assertThat(backlog.count()).isZero();

        mvc.perform(searchIn("NEW", word, asha)).andExpect(status().isOk());    // every job she has not acted on yet
        assertThat(logs.count()).isEqualTo(1);
    }

    /** The Jobs page's request with a search in one status list (ACTIVE, ALL, NEW, SAVED, ...). */
    private static MockHttpServletRequestBuilder searchIn(String status, String q, AppUser user) {
        return get("/api/jobs").param("q", q).param("status", status).param("mode", "all").param("days", "0")
                .param("record", "1").with(as(user));
    }

    @Test
    void theAdminLookingAtAnotherUsersPageIsNotASearch() throws Exception {
        AppUser asha = visitor("log-asha");

        mvc.perform(search(unique("okapi"), admin).param("userId", String.valueOf(asha.getId()))).andExpect(status().isOk());

        assertThat(logs.count()).isZero();
    }

    @Test
    void aFloodOfSearchesIsCappedPerUserAndHour() {
        AppUser asha = visitor("log-asha");

        for (int i = 0; i < SearchLogService.MAX_LOGGED_PER_HOUR + 30; i++) searchLog.record(asha.getId(), "flood " + i);

        assertThat(logs.count()).isEqualTo(SearchLogService.MAX_LOGGED_PER_HOUR);
    }

    @Test
    void loggingASearchTakesOnlyAFewMilliseconds() {
        AppUser asha = visitor("log-timing");
        searchLog.record(asha.getId(), "warm up");
        int searches = 50;

        long start = System.nanoTime();
        for (int i = 0; i < searches; i++) searchLog.record(asha.getId(), "timing search " + i);   // new: log + backlog
        double newSearchMs = (System.nanoTime() - start) / 1_000_000.0 / searches;
        start = System.nanoTime();
        for (int i = 0; i < searches; i++) searchLog.record(asha.getId(), "timing search " + i);   // repeats
        double repeatMs = (System.nanoTime() - start) / 1_000_000.0 / searches;
        System.out.printf("Search log: %.2f ms per new search, %.2f ms per repeat%n", newSearchMs, repeatMs);

        // generous limits (a busy test machine must not fail); the real times are printed
        assertThat(newSearchMs).isLessThan(50);
        assertThat(repeatMs).isLessThan(20);
    }

    @Test
    void contactDetailsTypedInTheSearchBoxNeverReachTheAdminOrTheJobSites() {
        AppUser asha = visitor("log-asha");

        searchLog.record(asha.getId(), "asha.rao@gmail.com");
        searchLog.record(asha.getId(), "+91 98765 43210");
        searchLog.record(asha.getId(), "https://example.com/my-cv");

        assertThat(logs.count()).isZero();               // not even her own log keeps them (SearchText.forBacklog)
        assertThat(backlog.count()).isZero();            // the admin's backlog (and so the job sites) never sees them
    }

    @Test
    void aSearchWithANulCharacterIsAnsweredAndLoggedClean() throws Exception {
        AppUser asha = visitor("log-asha");
        String word = unique("ocelot");

        // PostgreSQL refuses a NUL in a query: the search box must not turn it into an error page
        mvc.perform(search(word + "\u0000developer", asha)).andExpect(status().isOk());

        assertThat(logs.findAll()).extracting(SearchLog::getQuery).containsExactly(word + " developer");
    }

    @Test
    void loggingDoesNotSlowTheJobsPage() throws Exception {
        AppUser asha = visitor("log-speed");
        for (int i = 0; i < 5; i++) {                                     // warm up both kinds of request
            mvc.perform(search("same search", asha)).andExpect(status().isOk());
            mvc.perform(search("warm up " + i, asha)).andExpect(status().isOk());
        }
        List<Long> repeatNanos = new ArrayList<>();
        List<Long> newNanos = new ArrayList<>();

        // One after the other, so a busy moment of the machine slows both kinds alike
        for (int i = 0; i < 31; i++) {
            long start = System.nanoTime();
            mvc.perform(search("same search", asha)).andExpect(status().isOk());       // only "already logged?"
            repeatNanos.add(System.nanoTime() - start);
            start = System.nanoTime();
            mvc.perform(search("new search " + i, asha)).andExpect(status().isOk());   // log + backlog row
            newNanos.add(System.nanoTime() - start);
        }
        double repeatMs = medianMillis(repeatNanos);
        double newMs = medianMillis(newNanos);
        System.out.printf("GET /api/jobs with a search (median): %.2f ms repeated, %.2f ms new (logged)%n", repeatMs, newMs);

        // A person notices a delay of about a tenth of a second; the real times are printed
        assertThat(newMs - repeatMs).isLessThan(100);
    }

    /** The middle value: one slow moment of a busy machine does not move it. */
    private static double medianMillis(List<Long> nanos) {
        List<Long> sorted = new ArrayList<>(nanos);
        Collections.sort(sorted);
        return sorted.get(sorted.size() / 2) / 1_000_000.0;
    }

    @Test
    void aSearchTooLongForTheJobSitesIsLoggedButNotFetched() {
        AppUser asha = visitor("log-asha");
        String longSearch = "senior " + "very ".repeat(15) + "specific role";     // longer than the explore limit

        searchLog.record(asha.getId(), longSearch);

        assertThat(logs.count()).isEqualTo(1);
        assertThat(backlog.count()).isZero();
    }

    @Test
    void enoughJobsLaterUpdateTheBacklogsLastResultsOnly() {
        // Arrange: one open job for the search, so it goes into the backlog
        AppUser asha = visitor("log-asha");
        String word = unique("lilac");
        jobs.save(job(word + " android developer"));
        Instant start = Instant.parse("2026-12-23T10:00:00Z");
        searchLog.setClock(Clock.fixed(start, ZoneOffset.UTC));
        searchLog.record(asha.getId(), word);
        Instant firstSearch = backlog.findByQuery(word).orElseThrow().getLastSearchedAt();

        // Act: an hour later the catalogue has 40 such jobs
        List<Job> more = new ArrayList<>();
        for (int i = 0; i < 39; i++) more.add(job(word + " android developer " + i));
        jobs.saveAll(more);
        searchLog.setClock(Clock.fixed(start.plus(Duration.ofHours(1)), ZoneOffset.UTC));
        searchLog.record(asha.getId(), word);

        // Assert
        SearchBacklog row = backlog.findByQuery(word).orElseThrow();
        assertThat(row.getLastResults()).isEqualTo(40);                  // the admin sees it is solved
        assertThat(row.getSearches()).isEqualTo(1);                      // but it is not "still searched"
        assertThat(row.getLastSearchedAt()).isEqualTo(firstSearch);
    }

    @Test
    void theStockIsCountedInTheWholeCatalogueNotThroughThePersonsOwnFilters() throws Exception {
        // Arrange: 5 open Java jobs, first seen 3 days ago (the reproduced case: "java" with a minimum score of 100)
        AppUser asha = visitor("log-asha");
        String word = unique("java");
        List<Job> javaJobs = new ArrayList<>();
        for (int i = 0; i < 5; i++) javaJobs.add(job(word + " developer " + i, Instant.now().minus(Duration.ofDays(3))));
        jobs.saveAll(javaJobs);

        // Act: her page shows nothing: Match my skills, minimum score 100, found in the last day
        mvc.perform(get("/api/jobs").param("q", word).param("record", "1").param("status", "ACTIVE").param("mode", "skills")
                        .param("minScore", "100").param("days", "1").with(as(asha)))
                .andExpect(jsonPath("$.total").value(0));

        // Assert: the catalogue has 5, which is enough: nothing to fetch
        assertThat(logs.findAll()).extracting(SearchLog::getResults).containsExactly(5);
        assertThat(backlog.findByQuery(word)).isEmpty();
    }

    @Test
    void theStockCountsWhatThePageFindsForTheWordsAndTheirSynonymsNotTheWholePhrase() throws Exception {
        // Arrange: the reproduced case: titles say "Java Developer Intern", nobody writes "java internship"
        AppUser asha = visitor("log-asha");
        String word = unique("orchid");
        List<Job> interns = new ArrayList<>();
        for (int i = 0; i < 5; i++) interns.add(job(word + " Java Developer Intern " + i));
        jobs.saveAll(interns);

        // Act: the page finds the 5; the committed search is logged with the same 5
        mvc.perform(search(word + " java internship", asha)).andExpect(jsonPath("$.total").value(5));

        // Assert: enough stock, so nothing is queued (the old count looked for the whole phrase and found 0)
        assertThat(logs.findAll()).extracting(SearchLog::getResults).containsExactly(5);
        assertThat(backlog.findByQuery(word + " java internship")).isEmpty();
    }

    @Test
    void aSearchThePageFindsTooFewJobsForIsQueuedWithThatStock() throws Exception {
        // Arrange: one job has every word, two others only some of them
        AppUser asha = visitor("log-asha");
        String word = unique("lilac");
        Job both = job(word + " Android Developer");
        both.setDescription("Kotlin and Jetpack Compose.");
        jobs.saveAll(List.of(both, job(word + " Android Tester"), job(word + " Kotlin Backend")));

        // Act: the page finds 1 job (every word must be found, the description counts)
        mvc.perform(search(word + " android compose", asha)).andExpect(jsonPath("$.total").value(1));

        // Assert: too few: it waits in the backlog with the stock the page showed
        SearchBacklog row = backlog.findByQuery(word + " android compose").orElseThrow();
        assertThat(row.getStatus()).isEqualTo(BacklogStatus.WAITING);
        assertThat(row.getLastResults()).isEqualTo(1);
    }

    @Test
    void aSearchWithOnlyOneOpenJobGoesIntoTheBacklog() throws Exception {
        AppUser asha = visitor("log-asha");
        String word = unique("tableau");
        jobs.save(job(word + " analyst"));

        mvc.perform(search(word, asha)).andExpect(jsonPath("$.total").value(1));

        SearchBacklog row = backlog.findByQuery(word).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(BacklogStatus.WAITING);
        assertThat(row.getLastResults()).isEqualTo(1);
    }

    @Test
    void closedJobsAreNoStock() {
        // Arrange: 5 jobs for the search, 4 of them closed
        AppUser asha = visitor("log-asha");
        String word = unique("cobol");
        for (int i = 0; i < 5; i++) {
            Job j = job(word + " developer " + i);
            if (i > 0) j.close(Instant.now(), ClosedJobService.NOT_SEEN);
            jobs.save(j);
        }

        // Act
        searchLog.record(asha.getId(), word);

        // Assert: one open job is too few, so the search waits in the backlog
        SearchBacklog row = backlog.findByQuery(word).orElseThrow();
        assertThat(row.getLastResults()).isEqualTo(1);
        assertThat(row.getStatus()).isEqualTo(BacklogStatus.WAITING);
    }

    private static Job job(String title) {
        return job(title, Instant.now());
    }

    private static Job job(String title, Instant firstSeen) {
        Job j = new Job();
        long n = System.nanoTime();
        j.setDedupeKey("search-log-test|" + title + "|" + n);
        j.setSource("greenhouse");
        j.setCompany("Logco");
        j.setTitle(title);
        j.setLocation("Pune, India");
        j.setUrl("https://boards.example.com/logco/jobs/" + n);
        j.setFirstSeen(firstSeen);
        j.setLastSeen(Instant.now());
        return j;
    }

    // ------------------------------------------------------------------ only committed searches (record=1)

    @Test
    void withoutRecordNothingIsLogged() throws Exception {
        AppUser asha = visitor("log-asha");
        String word = unique("marmot");

        mvc.perform(typing(word + " developer", asha)).andExpect(status().isOk());
        mvc.perform(typing(word + " developer", asha).param("record", "0")).andExpect(status().isOk());
        assertThat(logs.count()).isZero();
        assertThat(backlog.count()).isZero();

        mvc.perform(search(word + " developer", asha)).andExpect(status().isOk());
        assertThat(logs.findAll()).extracting(SearchLog::getQuery).containsExactly(word + " developer");
    }

    @Test
    void theKeystrokesBeforeTheCommitAreNotLoggedOnlyTheCommittedSearch() throws Exception {
        AppUser asha = visitor("log-asha");
        String typed = "";

        // the page asks for the list at every keystroke while she types "python developer", then she presses Enter
        for (char letter : "python developer".toCharArray()) {
            typed += letter;
            mvc.perform(typing(typed, asha)).andExpect(status().isOk());
        }
        mvc.perform(search(typed, asha)).andExpect(status().isOk());

        assertThat(logs.findAll()).extracting(SearchLog::getQuery).containsExactly("python developer");
    }

    @Test
    void scrapsOfTypingAreNeverLoggedEvenWhenCommitted() throws Exception {
        AppUser asha = visitor("log-asha");

        for (String scrap : List.of("b;", "b;o", "b;p", "jo", "jobs in", ";;;")) {
            mvc.perform(search(scrap, asha)).andExpect(status().isOk());
        }

        assertThat(logs.count()).isZero();
        assertThat(backlog.count()).isZero();
    }

    @Test
    void aSearchIsLoggedCleaned() throws Exception {
        AppUser asha = visitor("log-asha");
        String word = unique("lemur");

        mvc.perform(search(word + "/Spring, BOOT!", asha)).andExpect(status().isOk());

        assertThat(logs.findAll()).extracting(SearchLog::getQuery).containsExactly(word + " spring boot");
        assertThat(backlog.findByQuery(word + " spring boot")).isPresent();
    }

    // ------------------------------------------------------------------ refinements: one search, not one per step

    @Test
    void aSearchTypedOnStepByStepWithinTwoMinutesIsOneSearch() {
        // Arrange: the real chain, committed by pauses in typing, a few seconds apart. A word of its own first: the
        // stock counts every open job with the words, and other tests keep Java internships in the shared database
        AppUser asha = visitor("log-asha");
        Instant start = Instant.parse("2026-12-28T10:00:00Z");
        String word = unique("quill");
        List<String> chain = new ArrayList<>();
        for (String typed : List.of("java i", "java in", "java int", "java inter", "java interns", "java internsh",
                "java internship")) {
            chain.add(word + " " + typed);
        }
        String finished = word + " java internship";

        // Act
        for (int i = 0; i < chain.size(); i++) {
            searchLog.setClock(Clock.fixed(start.plusSeconds(5L * i), ZoneOffset.UTC));
            searchLog.record(asha.getId(), chain.get(i));
        }

        // Assert: one log row and one backlog search, the finished one
        assertThat(logs.findAll()).extracting(SearchLog::getQuery).containsExactly(finished);
        assertThat(backlog.findAll()).extracting(SearchBacklog::getQuery).containsExactly(finished);
        SearchBacklog row = backlog.findByQuery(finished).orElseThrow();
        assertThat(row.getSearches()).isEqualTo(1);
        assertThat(row.getUsers()).isEqualTo(1);
        assertThat(row.getStatus()).isEqualTo(BacklogStatus.WAITING);
    }

    @Test
    void aWaitingBacklogSearchOfOnlyThisUserBecomesTheFinishedSearch() {
        AppUser asha = visitor("log-asha");
        Instant start = Instant.parse("2026-12-28T10:00:00Z");
        searchLog.setClock(Clock.fixed(start, ZoneOffset.UTC));
        searchLog.record(asha.getId(), "python dev");
        SearchBacklog first = backlog.findByQuery("python dev").orElseThrow();

        searchLog.setClock(Clock.fixed(start.plusSeconds(30), ZoneOffset.UTC));
        searchLog.record(asha.getId(), "python developer");

        // the same backlog row, now with the finished text: one search, not two
        assertThat(backlog.findAll()).extracting(SearchBacklog::getQuery).containsExactly("python developer");
        SearchBacklog row = backlog.findById(first.getId()).orElseThrow();
        assertThat(row.getQuery()).isEqualTo("python developer");
        assertThat(row.getSearches()).isEqualTo(1);
        assertThat(row.getUsers()).isEqualTo(1);
        assertThat(row.getLastSearchedAt()).isEqualTo(start.plusSeconds(30));
        assertThat(logs.findAll()).extracting(SearchLog::getQuery).containsExactly("python developer");
    }

    @Test
    void aCorrectedTypoReplacesTheSearch() {
        AppUser asha = visitor("log-asha");
        Instant start = Instant.parse("2026-12-28T10:00:00Z");
        searchLog.setClock(Clock.fixed(start, ZoneOffset.UTC));
        searchLog.record(asha.getId(), "pyhton developer");
        searchLog.setClock(Clock.fixed(start.plusSeconds(20), ZoneOffset.UTC));
        searchLog.record(asha.getId(), "blockchain develp");
        searchLog.setClock(Clock.fixed(start.plusSeconds(40), ZoneOffset.UTC));
        searchLog.record(asha.getId(), "blockchain developer");

        // "pyhton developer" stays: the search after it was a different one
        assertThat(logs.findAll()).extracting(SearchLog::getQuery)
                .containsExactlyInAnyOrder("pyhton developer", "blockchain developer");
        assertThat(backlog.findAll()).extracting(SearchBacklog::getQuery)
                .containsExactlyInAnyOrder("pyhton developer", "blockchain developer");

        searchLog.setClock(Clock.fixed(start.plusSeconds(60), ZoneOffset.UTC));
        searchLog.record(asha.getId(), "pyhton developer");      // a repeat within 10 minutes: nothing changes
        assertThat(logs.count()).isEqualTo(2);
    }

    @Test
    void differentSearchesWithinTwoMinutesStayTwoSearches() {
        // Arrange: a word of its own first (other tests keep Java and Python developers in the shared database,
        // so "java developer" alone would have stock and stay out of the backlog)
        AppUser asha = visitor("log-asha");
        Instant start = Instant.parse("2026-12-28T10:00:00Z");
        String word = unique("tern");

        // Act
        searchLog.setClock(Clock.fixed(start, ZoneOffset.UTC));
        searchLog.record(asha.getId(), word + " java developer");
        searchLog.setClock(Clock.fixed(start.plusSeconds(10), ZoneOffset.UTC));
        searchLog.record(asha.getId(), word + " python developer");
        searchLog.setClock(Clock.fixed(start.plusSeconds(20), ZoneOffset.UTC));
        searchLog.record(asha.getId(), word + " javascript developer");

        // Assert
        assertThat(logs.findAll()).extracting(SearchLog::getQuery).containsExactlyInAnyOrder(
                word + " java developer", word + " python developer", word + " javascript developer");
        assertThat(backlog.count()).isEqualTo(3);
    }

    @Test
    void aRefinementOfAnotherUserIsNoRefinement() {
        AppUser asha = visitor("log-asha");
        AppUser bilal = visitor("log-bilal");
        Instant start = Instant.parse("2026-12-28T10:00:00Z");
        searchLog.setClock(Clock.fixed(start, ZoneOffset.UTC));
        searchLog.record(asha.getId(), "python dev");
        searchLog.setClock(Clock.fixed(start.plusSeconds(10), ZoneOffset.UTC));
        searchLog.record(bilal.getId(), "python developer");

        assertThat(logs.findAll()).extracting(SearchLog::getQuery).containsExactlyInAnyOrder("python dev", "python developer");
        assertThat(backlog.findAll()).extracting(SearchBacklog::getQuery)
                .containsExactlyInAnyOrder("python dev", "python developer");
    }

    @Test
    void aRefinementAfterTwoMinutesIsANewSearch() {
        AppUser asha = visitor("log-asha");
        Instant start = Instant.parse("2026-12-28T10:00:00Z");
        searchLog.setClock(Clock.fixed(start, ZoneOffset.UTC));
        searchLog.record(asha.getId(), "python dev");
        searchLog.setClock(Clock.fixed(start.plus(SearchLogService.REFINE_WINDOW).plusSeconds(1), ZoneOffset.UTC));
        searchLog.record(asha.getId(), "python developer");

        assertThat(logs.count()).isEqualTo(2);
        assertThat(backlog.count()).isEqualTo(2);
    }

    @Test
    void aBacklogSearchSomebodyElseMadeStaysWhenOneUserTypesOn() {
        // Arrange: Bilal searched "python dev"; then Asha did, and typed on
        AppUser asha = visitor("log-asha");
        AppUser bilal = visitor("log-bilal");
        Instant start = Instant.parse("2026-12-28T10:00:00Z");
        searchLog.setClock(Clock.fixed(start, ZoneOffset.UTC));
        searchLog.record(bilal.getId(), "python dev");
        searchLog.setClock(Clock.fixed(start.plusSeconds(10), ZoneOffset.UTC));
        searchLog.record(asha.getId(), "python dev");
        assertThat(backlog.findByQuery("python dev").orElseThrow().getSearches()).isEqualTo(2);

        // Act
        searchLog.setClock(Clock.fixed(start.plusSeconds(20), ZoneOffset.UTC));
        searchLog.record(asha.getId(), "python developer");

        // Assert: Bilal's search stays, without Asha's; hers is the finished one
        SearchBacklog his = backlog.findByQuery("python dev").orElseThrow();
        assertThat(his.getSearches()).isEqualTo(1);
        assertThat(his.getUsers()).isEqualTo(1);
        SearchBacklog hers = backlog.findByQuery("python developer").orElseThrow();
        assertThat(hers.getSearches()).isEqualTo(1);
        assertThat(hers.getUsers()).isEqualTo(1);
    }

    @Test
    void anExploredBacklogSearchStaysWhenItsUserTypesOn() {
        AppUser asha = visitor("log-asha");
        Instant start = Instant.parse("2026-12-28T10:00:00Z");
        searchLog.setClock(Clock.fixed(start, ZoneOffset.UTC));
        searchLog.record(asha.getId(), "python dev");
        SearchBacklog explored = backlog.findByQuery("python dev").orElseThrow();
        explored.setStatus(BacklogStatus.FETCHED);
        backlog.save(explored);

        searchLog.setClock(Clock.fixed(start.plusSeconds(30), ZoneOffset.UTC));
        searchLog.record(asha.getId(), "python developer");

        assertThat(backlog.findAll()).extracting(SearchBacklog::getQuery)
                .containsExactlyInAnyOrder("python dev", "python developer");
        assertThat(backlog.findByQuery("python dev").orElseThrow().getStatus()).isEqualTo(BacklogStatus.FETCHED);
    }

    @Test
    void aFinishedSearchWithEnoughJobsTakesNoBacklogPlace() {
        // Arrange: "kotlin dev" finds nothing, the finished search finds 5 jobs
        AppUser asha = visitor("log-asha");
        String word = unique("lilac");
        List<Job> found = new ArrayList<>();
        for (int i = 0; i < 5; i++) found.add(job(word + " developer " + i));
        jobs.saveAll(found);
        Instant start = Instant.parse("2026-12-28T10:00:00Z");
        searchLog.setClock(Clock.fixed(start, ZoneOffset.UTC));
        searchLog.record(asha.getId(), word + " devx");
        assertThat(backlog.findByQuery(word + " devx")).isPresent();

        // Act
        searchLog.setClock(Clock.fixed(start.plusSeconds(30), ZoneOffset.UTC));
        searchLog.record(asha.getId(), word + " developer");

        // Assert: the half-typed search goes, the finished one needs no fetching
        assertThat(backlog.count()).isZero();
        assertThat(logs.findAll()).extracting(SearchLog::getResults).containsExactly(5);
    }

    // ------------------------------------------------------------------ what the visitor is told (searchStatus)

    @Test
    void theJobsAnswerTellsTheVisitorThatTheSearchIsQueued() throws Exception {
        AppUser asha = visitor("log-asha");
        String word = unique("ibex");

        // the committed search's own answer already says it, and so does every later answer for the same text
        mvc.perform(search(word + " Developer", asha))
                .andExpect(jsonPath("$.searchStatus.queued").value(true))
                .andExpect(jsonPath("$.searchStatus.status").value("WAITING"))
                .andExpect(jsonPath("$.searchStatus.query").value(word + " developer"))
                .andExpect(jsonPath("$.searchStatus.nextExploreAt").isEmpty())      // no schedule in the tests
                .andExpect(jsonPath("$.searchStatus.lastFetchedAt").isEmpty());
        mvc.perform(typing(word + "  developer!", asha))
                .andExpect(jsonPath("$.searchStatus.status").value("WAITING"));
    }

    @Test
    void aSearchNotInTheBacklogOrIgnoredHasNoSearchStatus() throws Exception {
        AppUser asha = visitor("log-asha");
        String word = unique("yak");
        SearchBacklog ignored = new SearchBacklog(word + " trader");
        ignored.setStatus(BacklogStatus.IGNORED);
        backlog.save(ignored);

        mvc.perform(typing(word + " analyst", asha)).andExpect(jsonPath("$.searchStatus").doesNotExist());
        mvc.perform(typing(word + " trader", asha)).andExpect(jsonPath("$.searchStatus").doesNotExist());
        mvc.perform(typing("", asha)).andExpect(jsonPath("$.searchStatus").doesNotExist());
    }

    @Test
    void aFetchedSearchSaysWhenTheJobSitesWereSearched() throws Exception {
        AppUser asha = visitor("log-asha");
        String word = unique("gnu");
        SearchBacklog fetched = new SearchBacklog(word + " developer");
        fetched.setStatus(BacklogStatus.FETCHED);
        fetched.setLastFetchedAt(Instant.parse("2026-12-28T09:30:00Z"));
        backlog.save(fetched);

        mvc.perform(typing(word + " developer", asha))
                .andExpect(jsonPath("$.searchStatus.status").value("FETCHED"))
                .andExpect(jsonPath("$.searchStatus.lastFetchedAt").value("2026-12-28T09:30:00Z"))
                .andExpect(jsonPath("$.searchStatus.nextExploreAt").isEmpty());
    }

    @Test
    void nextExploreAtIsTheBacklogSearchThatHasTheSearchsTurn() {
        // Arrange: three waiting searches, the light backlog search planned (every 30 minutes, 2 each time)
        SearchBacklog first = waiting("data analyst", 5);
        SearchBacklog second = waiting("hr recruiter", 4);
        SearchBacklog third = waiting("sap fico", 3);
        settings.change(new AdminSettings.Change(farAwaySchedule(), null, null));    // 30 minutes, 2 each time: the defaults
        refresh.reschedule();
        try {
            Instant nextRun = refresh.nextBacklogSearch();
            assertThat(nextRun).isNotNull();

            // Act + Assert: the first two have the next run, the third the one after
            assertThat(searchLog.statusOf("Data Analyst").orElseThrow().nextExploreAt()).isCloseTo(nextRun, ABOUT);
            assertThat(searchLog.statusOf("hr recruiter").orElseThrow().nextExploreAt()).isCloseTo(nextRun, ABOUT);
            assertThat(searchLog.statusOf("sap fico").orElseThrow().nextExploreAt())
                    .isCloseTo(nextRun.plus(Duration.ofMinutes(30)), ABOUT);
            assertThat(List.of(first, second, third)).extracting(SearchBacklog::getStatus).containsOnly(BacklogStatus.WAITING);
        } finally {
            settings.change(new AdminSettings.Change(AdminSettings.TURNED_OFF, null, null));
            refresh.reschedule();
        }
        assertThat(refresh.nextBacklogSearch()).isNull();
    }

    /** A WAITING backlog search that this many people searched. */
    private SearchBacklog waiting(String query, int people) {
        SearchBacklog row = new SearchBacklog(query);
        row.countSearch(0, people, Instant.now());
        return backlog.save(row);
    }

    /** A yearly schedule about six months from now: the scheduled refresh is on, but never starts in a test. */
    private static String farAwaySchedule() {
        java.time.LocalDate day = java.time.LocalDate.now().plusMonths(6);
        return "0 0 3 " + Math.min(day.getDayOfMonth(), 28) + " " + day.getMonthValue() + " *";
    }
}
