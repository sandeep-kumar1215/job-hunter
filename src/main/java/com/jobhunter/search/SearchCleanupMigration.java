package com.jobhunter.search;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Start-up clean-up of the searches logged keystroke by keystroke. Before searches were logged only when the user
 * committed them (record=1, SearchLogService), the Jobs page logged every step of the typing: "java i", "java in",
 * "java int" ... "java internship", and scraps such as "b;" or "b;o". They filled the backlog, and the backlog
 * searches sent them to the job sites ("block" brought 438 jobs that had nothing to do with blockchain).
 * <p>
 * It applies today's rules to the old rows:
 * <ol>
 *   <li>a log row whose text SearchText.forBacklog refuses ("b;", "jo", contact details) goes; a text with
 *       punctuation noise is written cleaned ("react, angular" is "react angular");</li>
 *   <li>a log row that the same user's next search typed on, cut back or corrected within
 *       SearchLogService.REFINE_WINDOW (SearchRefinement) goes: of the chain "java i" ... "java internship" only the
 *       last search stays, as SearchLogService keeps it today;</li>
 *   <li>a backlog search goes when forBacklog refuses its text, or when its text was only such a half-typed search
 *       (no log row has it any more). The jobs it found stay (they are real postings; the closed-job rules age them
 *       out), but no longer say "Found by" that text (Job.foundBy is cleared);</li>
 *   <li>a backlog search with punctuation noise is written cleaned, or added to the clean row of the same search;
 *       so is one with a stray single letter ("java i" is "java", SearchText.forBacklog);</li>
 *   <li>a backlog search whose last word is still half typed ("blockchain develope") is added to the fuller search
 *       with the same other words ("blockchain developer"; halfTypedOf), its log rows and "Found by" too.</li>
 * </ol>
 * Safe at every start: once cleaned, the rows follow today's rules, so the next run changes nothing. A search the
 * user made on its own (not typed on within the window) is never touched. Plain JPA, so H2 and PostgreSQL run it
 * alike. Runs before the refresh plans its schedule (RefreshService.onStartup, order 10), so no backlog search
 * explores a scrap first. One transaction: all of it or nothing; a problem is written to the log and the app starts
 * as usual (the next start tries again).
 */
@Component
class SearchCleanupMigration {

    private static final Logger log = LoggerFactory.getLogger(SearchCleanupMigration.class);

    /** How many of the removed backlog searches the log file names (the admin's backlog showed them all anyway). */
    private static final int NAMED_IN_LOG = 30;
    /**
     * A last word is half typed when the fuller search's word only adds this many letters ("develope" of
     * "developer"). More letters, and it is a search of its own: "python dev" and "python developer" both stay.
     */
    private static final int MAX_MISSING_LETTERS = 2;

    private final SearchLogRepository logs;
    private final SearchBacklogRepository backlog;
    private final TransactionTemplate tx;

    @PersistenceContext
    private EntityManager em;

    SearchCleanupMigration(SearchLogRepository logs, SearchBacklogRepository backlog,
                           PlatformTransactionManager txManager) {
        this.logs = logs;
        this.backlog = backlog;
        this.tx = new TransactionTemplate(txManager);
    }

    /** What one clean-up did (for the log line and the tests). */
    record Result(int logRowsRemoved, int logRowsCleaned, List<String> backlogRemoved, int backlogCleaned,
                  int jobsUnlabelled, int backlogMerged) {
        boolean changedAnything() {
            return logRowsRemoved + logRowsCleaned + backlogRemoved.size() + backlogCleaned + jobsUnlabelled
                    + backlogMerged > 0;
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    @Order(6)
    public void onStartup() {
        Result result;
        try {
            result = tx.execute(status -> cleanUp());
        } catch (RuntimeException e) {
            // The Jobs page matters more than this clean-up: the rows stay as they were, the next start tries again
            log.error("The search clean-up could not run; nothing was changed", e);
            return;
        }
        if (result == null || !result.changedAnything()) return;
        List<String> named = result.backlogRemoved().subList(0, Math.min(NAMED_IN_LOG, result.backlogRemoved().size()));
        log.info("Search clean-up (keystroke-by-keystroke searches of the old Jobs page): {} search-log row(s) removed, "
                        + "{} written cleaned; {} backlog search(es) removed {}, {} written cleaned; {} job(s) no "
                        + "longer show \"Found by\" one of them (the jobs stay); {} half-typed backlog search(es) "
                        + "added to the fuller one",
                result.logRowsRemoved(), result.logRowsCleaned(), result.backlogRemoved().size(), named,
                result.backlogCleaned(), result.jobsUnlabelled(), result.backlogMerged());
    }

    /** What steps 1 and 2 did to the search log. */
    private record LogCleanup(int removed, int cleaned) {}

    /** The whole clean-up in the caller's transaction (see the class comment). */
    @Transactional
    public Result cleanUp() {
        Set<String> removedFromLog = new LinkedHashSet<>();
        LogCleanup logCleanup = cleanTheLog(removedFromLog);
        List<String> removed = removeBacklogScraps(removedFromLog);
        backlog.flush();                          // the removed texts are free before a cleaned row may take one
        int backlogCleaned = cleanBacklogTexts();
        backlog.flush();
        int merged = mergeHalfTypedSearches();
        int unlabelled = removed.isEmpty() ? 0 : em.createQuery("update Job j set j.foundBy = null where j.foundBy in :texts")
                .setParameter("texts", removed)
                .executeUpdate();
        return new Result(logCleanup.removed(), logCleanup.cleaned(), removed, backlogCleaned, unlabelled, merged);
    }

    /**
     * Steps 1 and 2 on the search log, user by user in time order. The texts of the removed rows (as stored, and as
     * cleaned) are collected in removedTexts, for step 3.
     */
    private LogCleanup cleanTheLog(Set<String> removedTexts) {
        int removed = 0, cleaned = 0;
        SearchLog previous = null;
        String previousStored = null;
        for (SearchLog row : logs.findAllByOrderByUserIdAscCreatedAtAscIdAsc()) {
            String stored = row.getQuery();
            String clean = SearchText.forBacklog(stored);
            if (clean.isEmpty()) {
                removedTexts.add(stored);
                logs.delete(row);
                removed++;
                continue;                         // a scrap is no step of a chain: the previous one stays previous
            }
            if (!clean.equals(stored)) {
                row.cleanedTo(clean);
                cleaned++;
            }
            if (typedOnBy(previous, row)) {
                removedTexts.add(previousStored);
                removedTexts.add(previous.getQuery());
                logs.delete(previous);
                removed++;
            }
            previous = row;
            previousStored = stored;
        }
        return new LogCleanup(removed, cleaned);
    }

    /** The same user, within the window, and the same text again or typed on, cut back or corrected. */
    private static boolean typedOnBy(SearchLog previous, SearchLog next) {
        if (previous == null || !previous.getUserId().equals(next.getUserId())) return false;
        Duration gap = Duration.between(previous.getCreatedAt(), next.getCreatedAt());
        if (gap.compareTo(SearchLogService.REFINE_WINDOW) > 0) return false;
        return previous.getQuery().equals(next.getQuery()) || SearchRefinement.refines(previous.getQuery(), next.getQuery());
    }

    /**
     * Step 3: the backlog searches whose text forBacklog refuses, and those that were only a half-typed search (it was
     * removed from the log and no log row has the text any more). A search other people made too stays.
     *
     * @return the texts removed, as they were stored (Job.foundBy holds that text)
     */
    private List<String> removeBacklogScraps(Set<String> removedFromLog) {
        List<String> removed = new ArrayList<>();
        for (SearchBacklog row : backlog.findAll()) {
            String text = row.getQuery();
            boolean scrap = SearchText.forBacklog(text).isEmpty();
            boolean onlyHalfTyped = removedFromLog.contains(text) && logs.countUsersWhoSearched(text) == 0;
            if (scrap || onlyHalfTyped) {
                removed.add(text);
                backlog.delete(row);
            }
        }
        return removed;
    }

    /** Step 4: an old backlog text with punctuation noise is written cleaned, or added to the clean row. */
    private int cleanBacklogTexts() {
        List<SearchBacklog> rows = backlog.findAll();
        Map<String, SearchBacklog> byText = new HashMap<>();
        for (SearchBacklog row : rows) byText.put(row.getQuery(), row);
        int cleaned = 0;
        for (SearchBacklog row : rows) {
            String clean = SearchText.forBacklog(row.getQuery());
            if (clean.equals(row.getQuery())) continue;
            SearchBacklog sameSearch = byText.get(clean);
            if (sameSearch != null && sameSearch != row) {
                sameSearch.absorb(row, (int) logs.countUsersWhoSearched(clean));
                backlog.delete(row);
            } else {
                byText.remove(row.getQuery());
                row.cleanedTo(clean);
                byText.put(clean, row);
            }
            cleaned++;
        }
        return cleaned;
    }

    /**
     * Step 6: each backlog search whose last word is half typed (halfTypedOf) goes into the fuller one: its counts
     * (SearchBacklog.absorb), its log rows and the jobs it found ("Found by"). The shortest texts first, so a chain
     * "blockchain develo", "blockchain develop", "blockchain develope" ends in the fullest one.
     */
    private int mergeHalfTypedSearches() {
        List<SearchBacklog> rows = new ArrayList<>(backlog.findAll());
        rows.sort(Comparator.comparingInt((SearchBacklog row) -> row.getQuery().length())
                .thenComparing(SearchBacklog::getQuery));
        Set<SearchBacklog> gone = new HashSet<>();
        int merged = 0;
        for (SearchBacklog row : rows) {
            SearchBacklog fuller = fullerSearch(row, rows, gone);
            if (fuller == null) continue;
            String kept = fuller.getQuery();
            em.createQuery("update SearchLog l set l.query = :kept where l.query = :gone")
                    .setParameter("kept", kept).setParameter("gone", row.getQuery()).executeUpdate();
            em.createQuery("update Job j set j.foundBy = :kept where j.foundBy = :gone")
                    .setParameter("kept", kept).setParameter("gone", row.getQuery()).executeUpdate();
            fuller.absorb(row, (int) logs.countUsersWhoSearched(kept));
            backlog.delete(row);
            gone.add(row);
            merged++;
        }
        return merged;
    }

    /** The search this one's half-typed last word belongs to (the most searched one), or null. */
    private static SearchBacklog fullerSearch(SearchBacklog row, List<SearchBacklog> rows, Set<SearchBacklog> gone) {
        SearchBacklog best = null;
        for (SearchBacklog other : rows) {
            if (other == row || gone.contains(other) || !halfTypedOf(row.getQuery(), other.getQuery())) continue;
            if (best == null || other.getSearches() > best.getSearches()) best = other;
        }
        return best;
    }

    /**
     * True when the search is the fuller one with its last word still half typed: at least two words, the same
     * other words, and the last word the start of the fuller one's last word, which adds at most
     * MAX_MISSING_LETTERS letters ("blockchain develope" of "blockchain developer"). "java" and "java internship",
     * or "python dev" and "python developer", are different searches.
     */
    static boolean halfTypedOf(String search, String fuller) {
        String[] words = search.split(" ");
        String[] fullerWords = fuller.split(" ");
        if (words.length < 2 || words.length != fullerWords.length) return false;
        int last = words.length - 1;
        for (int i = 0; i < last; i++) {
            if (!words[i].equals(fullerWords[i])) return false;
        }
        String typed = words[last];
        String whole = fullerWords[last];
        return whole.length() > typed.length() && whole.startsWith(typed)
                && whole.length() - typed.length() <= MAX_MISSING_LETTERS;
    }
}
