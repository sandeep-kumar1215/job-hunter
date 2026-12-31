package com.jobhunter.search;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;

/**
 * The start-up clean-up of the searches the old Jobs page logged keystroke by keystroke (SearchCleanupMigration), on
 * a sample shaped like the real database: the "java i" ... "java internship" and "b;" ... "blockchain developer"
 * chains of one user, a search another user made on its own, and old texts with punctuation.
 */
class SearchCleanupMigrationTest extends AdminTestSupport {

    private static final Instant START = Instant.parse("2026-12-20T10:00:00Z");
    private static final String TEST_JOB = "cleanup-test|";

    @Autowired SearchCleanupMigration migration;
    @Autowired SearchLogRepository logs;
    @Autowired SearchBacklogRepository backlog;
    @Autowired JobRepository jobs;

    private final List<Job> madeJobs = new ArrayList<>();

    @BeforeEach
    void emptyLogAndBacklog() {
        logs.deleteAll();
        backlog.deleteAll();
    }

    @AfterEach
    void removeTheTestJobs() {
        jobs.deleteAll(madeJobs);
        madeJobs.clear();
    }

    /** One search of the user, this many seconds after START, as the old Jobs page logged it (not cleaned). */
    private void logged(AppUser user, long seconds, String query) {
        logs.save(new SearchLog(user.getId(), query, 0, START.plusSeconds(seconds)));
    }

    /** One backlog row for each text, as the old logging left them. */
    private SearchBacklog inBacklog(String query, BacklogStatus status, int searches, int users) {
        SearchBacklog row = new SearchBacklog(query);
        for (int i = 0; i < searches; i++) row.countSearch(0, users, START);
        row.setStatus(status);
        return backlog.save(row);
    }

    private Job jobFoundBy(String foundBy) {
        Job j = new Job();
        long n = System.nanoTime();
        j.setDedupeKey(TEST_JOB + foundBy + "|" + n);
        j.setSource("remotive");
        j.setCompany("Cleanco");
        j.setTitle("Some job " + n);
        j.setLocation("Pune, India");
        j.setUrl("https://boards.example.com/cleanco/jobs/" + n);
        j.setFirstSeen(Instant.now());
        j.setLastSeen(Instant.now());
        j.setFoundBy(foundBy);
        Job saved = jobs.save(j);
        madeJobs.add(saved);
        return saved;
    }

    @Test
    void theKeystrokeChainsAndTheScrapsGoAndTheFinishedSearchesStay() {
        // Arrange: Asha's two chains, a second apart; Bilal's own searches
        AppUser asha = visitor("cleanup-asha");
        AppUser bilal = visitor("cleanup-bilal");
        List<String> javaChain = List.of("java i", "java in", "java int", "java inter", "java interns", "java internsh",
                "java internship");
        List<String> blockChain = List.of("b;", "b;o", "b;p", "blo", "block", "blockchain de", "blockchain deve",
                "blockchain develp", "blockchain develo", "blockchain developer");
        for (int i = 0; i < javaChain.size(); i++) {
            logged(asha, i, javaChain.get(i));
            inBacklog(javaChain.get(i), BacklogStatus.WAITING, 1, 1);
        }
        for (int i = 0; i < blockChain.size(); i++) {
            logged(asha, 3600 + i, blockChain.get(i));
            inBacklog(blockChain.get(i), BacklogStatus.WAITING, 1, 1);
        }
        // the old explores went to the job sites with some of them
        for (String explored : List.of("java internship", "block", "b;")) {
            SearchBacklog row = backlog.findByQuery(explored).orElseThrow();
            row.setStatus(BacklogStatus.FETCHED);
            backlog.save(row);
        }
        logged(bilal, 0, "python developer");
        inBacklog("python developer", BacklogStatus.WAITING, 1, 1);
        Job foundByBlock = jobFoundBy("block");
        Job foundByScrap = jobFoundBy("b;");
        Job foundByJavaInternship = jobFoundBy("java internship");
        Job foundByPython = jobFoundBy("python developer");

        // Act
        SearchCleanupMigration.Result result = migration.cleanUp();

        // Assert: one log row per finished search
        assertThat(logs.findAll()).extracting(SearchLog::getQuery)
                .containsExactlyInAnyOrder("java internship", "blockchain developer", "python developer");
        assertThat(backlog.findAll()).extracting(SearchBacklog::getQuery)
                .containsExactlyInAnyOrder("java internship", "blockchain developer", "python developer");
        assertThat(backlog.findByQuery("java internship").orElseThrow().getStatus()).isEqualTo(BacklogStatus.FETCHED);
        assertThat(result.backlogRemoved()).contains("java i", "java internsh", "b;", "b;o", "blo", "block",
                "blockchain develp").hasSize(15);
        // the jobs stay; only "Found by" a scrap is gone
        assertThat(jobs.findById(foundByBlock.getId()).orElseThrow().getFoundBy()).isNull();
        assertThat(jobs.findById(foundByScrap.getId()).orElseThrow().getFoundBy()).isNull();
        assertThat(jobs.findById(foundByJavaInternship.getId()).orElseThrow().getFoundBy()).isEqualTo("java internship");
        assertThat(jobs.findById(foundByPython.getId()).orElseThrow().getFoundBy()).isEqualTo("python developer");
        assertThat(result.jobsUnlabelled()).isEqualTo(2);
    }

    @Test
    void theRealLeftoversLoseTheirHalfTypedRowsAndTheDifferentSearchesStay() {
        // Arrange: the backlog as the real data had it, plus the fuller search of "blockchain develope"
        AppUser asha = visitor("cleanup-asha");
        AppUser bilal = visitor("cleanup-bilal");
        List<String> leftovers = List.of("java", "java i", "java internship", "blockchain", "blockchain e",
                "blockchain develope", "blockchain developer", "solan", "emba");
        for (int i = 0; i < leftovers.size(); i++) {
            logged(i % 2 == 0 ? asha : bilal, 3600L * i, leftovers.get(i));      // hours apart: no typing chains
            inBacklog(leftovers.get(i), BacklogStatus.WAITING, 2, 1);
        }
        Job foundByHalfTyped = jobFoundBy("blockchain develope");

        // Act
        SearchCleanupMigration.Result result = migration.cleanUp();

        // Assert: "java i" is java, "blockchain e" is blockchain, "blockchain develope" joined the fuller search
        assertThat(backlog.findAll()).extracting(SearchBacklog::getQuery).containsExactlyInAnyOrder("java",
                "java internship", "blockchain", "blockchain developer", "solan", "emba");
        assertThat(backlog.findByQuery("java").orElseThrow().getSearches()).isEqualTo(4);
        assertThat(backlog.findByQuery("blockchain").orElseThrow().getSearches()).isEqualTo(4);
        SearchBacklog developer = backlog.findByQuery("blockchain developer").orElseThrow();
        assertThat(developer.getSearches()).isEqualTo(4);
        assertThat(developer.getUsers()).isEqualTo(2);
        assertThat(logs.findAll()).extracting(SearchLog::getQuery).doesNotContain("java i", "blockchain e",
                "blockchain develope");
        assertThat(jobs.findById(foundByHalfTyped.getId()).orElseThrow().getFoundBy()).isEqualTo("blockchain developer");
        assertThat(result.backlogMerged()).isEqualTo(1);
        // and the next start changes nothing
        assertThat(migration.cleanUp().changedAnything()).isFalse();
    }

    @Test
    void halfTypedMeansTheSameOtherWordsAndAFewMissingLettersOfTheLastOne() {
        assertThat(SearchCleanupMigration.halfTypedOf("blockchain develope", "blockchain developer")).isTrue();
        assertThat(SearchCleanupMigration.halfTypedOf("java", "java internship")).isFalse();
        assertThat(SearchCleanupMigration.halfTypedOf("python dev", "python developer")).isFalse();
        assertThat(SearchCleanupMigration.halfTypedOf("solan", "solana")).isFalse();        // one word: its own search
        assertThat(SearchCleanupMigration.halfTypedOf("react develope", "java developer")).isFalse();
        assertThat(SearchCleanupMigration.halfTypedOf("blockchain developer", "blockchain developer")).isFalse();
    }

    @Test
    void theCleanUpIsSafeAtEveryStart() {
        // Arrange: a chain, cleaned once
        AppUser asha = visitor("cleanup-asha");
        List<String> chain = List.of("python d", "python dev", "python developer");
        for (int i = 0; i < chain.size(); i++) {
            logged(asha, 10L * i, chain.get(i));
            inBacklog(chain.get(i), BacklogStatus.WAITING, 1, 1);
        }
        assertThat(migration.cleanUp().changedAnything()).isTrue();

        // Act: the next start
        SearchCleanupMigration.Result again = migration.cleanUp();

        // Assert
        assertThat(again.changedAnything()).isFalse();
        assertThat(logs.findAll()).extracting(SearchLog::getQuery).containsExactly("python developer");
        assertThat(backlog.findAll()).extracting(SearchBacklog::getQuery).containsExactly("python developer");
    }

    @Test
    void aHalfTypedSearchSomebodyElseMadeOnItsOwnStays() {
        // Arrange: "block" was a step of Asha's typing, but Bilal searched "block" itself
        AppUser asha = visitor("cleanup-asha");
        AppUser bilal = visitor("cleanup-bilal");
        logged(asha, 0, "blo");
        logged(asha, 1, "block");
        logged(asha, 2, "blockchain");
        logged(bilal, 7200, "block");
        inBacklog("blo", BacklogStatus.WAITING, 1, 1);
        inBacklog("block", BacklogStatus.FETCHED, 2, 2);
        inBacklog("blockchain", BacklogStatus.WAITING, 1, 1);
        Job foundByBlock = jobFoundBy("block");

        // Act
        migration.cleanUp();

        // Assert
        assertThat(logs.findAll()).extracting(SearchLog::getQuery).containsExactlyInAnyOrder("blockchain", "block");
        assertThat(backlog.findAll()).extracting(SearchBacklog::getQuery).containsExactlyInAnyOrder("block", "blockchain");
        assertThat(jobs.findById(foundByBlock.getId()).orElseThrow().getFoundBy()).isEqualTo("block");
    }

    @Test
    void searchesMoreThanTwoMinutesApartAreTwoSearchesAndStay() {
        AppUser asha = visitor("cleanup-asha");
        logged(asha, 0, "python dev");
        logged(asha, Duration.ofMinutes(5).toSeconds(), "python developer");
        inBacklog("python dev", BacklogStatus.WAITING, 1, 1);
        inBacklog("python developer", BacklogStatus.WAITING, 1, 1);

        SearchCleanupMigration.Result result = migration.cleanUp();

        assertThat(result.changedAnything()).isFalse();
        assertThat(logs.count()).isEqualTo(2);
        assertThat(backlog.count()).isEqualTo(2);
    }

    @Test
    void oldTextsWithPunctuationAreWrittenCleanedAndTwoRowsOfOneSearchBecomeOne() {
        // Arrange: the old logging kept the punctuation, so one search could have two backlog rows
        AppUser asha = visitor("cleanup-asha");
        AppUser bilal = visitor("cleanup-bilal");
        logged(asha, 0, "react, angular");
        logged(bilal, 600, "react angular");
        inBacklog("react, angular", BacklogStatus.WAITING, 1, 1);
        inBacklog("react angular", BacklogStatus.WAITING, 1, 1);
        inBacklog("node.js / express", BacklogStatus.WAITING, 3, 2);

        // Act
        SearchCleanupMigration.Result result = migration.cleanUp();

        // Assert
        assertThat(logs.findAll()).extracting(SearchLog::getQuery).containsExactly("react angular", "react angular");
        assertThat(backlog.findAll()).extracting(SearchBacklog::getQuery)
                .containsExactlyInAnyOrder("react angular", "node.js express");
        SearchBacklog merged = backlog.findByQuery("react angular").orElseThrow();
        assertThat(merged.getSearches()).isEqualTo(2);
        assertThat(merged.getUsers()).isEqualTo(2);
        assertThat(backlog.findByQuery("node.js express").orElseThrow().getSearches()).isEqualTo(3);
        assertThat(result.logRowsCleaned()).isEqualTo(1);
        assertThat(result.backlogCleaned()).isEqualTo(2);
    }
}
