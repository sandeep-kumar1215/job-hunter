package com.jobhunter.search;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.admin.AdminSettings;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.service.RefreshService;

/**
 * Logs the searches users make on the Jobs page, and keeps the backlog of searches that found few jobs (the backlog
 * searches and the scheduled refresh explore those, see RefreshService). Called by GET /api/jobs, only for a search
 * the page says the user committed (record=1: Enter, the Search button or a pause in typing), never for every
 * keystroke. It must never slow that request down or break it: a repeat is not logged again, and an error is only
 * written to the log file.
 * <p>
 * What is logged is the cleaned text (SearchText.forBacklog): "b;", "jo" or "jobs in" is not logged at all. A search
 * that types the previous one on, cuts it back or corrects it within REFINE_WINDOW (SearchRefinement) replaces it:
 * "python dev", then "python developer", is one log row and one backlog search, "python developer".
 * <p>
 * "Found few jobs" is measured on the stock, not on what this person's page showed: the open jobs of the whole
 * catalogue that the Jobs page's search finds for the text (its words with their synonyms, in the title, company,
 * place or description: userdata.SearchWords). The person's own filters (Match my skills, minimum score, "found
 * within") only narrow what they see; a search for "java" with a minimum score of 100 shows nothing, yet the
 * catalogue has plenty of Java jobs, and fetching more of them would not help.
 */
@Service
public class SearchLogService {

    private static final Logger log = LoggerFactory.getLogger(SearchLogService.class);

    /** The same user making the same search again within this time is one search (paging, filters, reloads). */
    static final Duration REPEAT_WINDOW = Duration.ofMinutes(10);
    /**
     * A search made within this time of the same user's previous one, that types it on, cuts it back or corrects
     * it (SearchRefinement), replaces that one instead of being a second search.
     */
    public static final Duration REFINE_WINDOW = Duration.ofMinutes(2);
    /** A user's searches logged per hour at most, so a flood of searches cannot fill the backlog. */
    static final int MAX_LOGGED_PER_HOUR = 100;
    /** How far down the explore queue statusOf looks to tell when a waiting search has its turn. */
    static final int QUEUE_LOOKED_AT = 100;
    /** The stock of a search that is not counted: a repeat, over the hourly limit, or one just replaced. */
    private static final int NOT_COUNTED = -1;

    /**
     * What saveLog did.
     *
     * @param stock           the open jobs for the new search, or NOT_COUNTED when it does not count (again)
     * @param replaced        the text of the log row the new search replaced; null when it replaced none
     * @param replacedCounted whether that replaced search had counted in the backlog (it had little stock)
     */
    private record Logged(int stock, String replaced, boolean replacedCounted) {
        static Logged nothing() {
            return new Logged(NOT_COUNTED, null, false);
        }

        boolean changedAnything() {
            return stock != NOT_COUNTED || replaced != null;
        }
    }

    /**
     * What the Jobs page tells the visitor about a search that is in the backlog (GET /api/jobs, "searchStatus"):
     * "We are searching more job sites for ...". Only for a search that is WAITING, FETCHED or FAILED; never for
     * one the admin ignored.
     *
     * @param queued        always true: the search is in the backlog
     * @param query         the search as the backlog keeps it (SearchText.forBacklog)
     * @param status        WAITING, FETCHED or FAILED
     * @param nextExploreAt about when the job sites are searched for it: for a WAITING search (or a FETCHED one due
     *                      again) the backlog search that has its turn; null when none is planned (FAILED, a FETCHED
     *                      one not due again, or the backlog searches are off with the scheduled refresh)
     * @param lastFetchedAt when the job sites were last searched for it; null = not yet
     */
    public record SearchStatus(boolean queued, String query, String status, Instant nextExploreAt,
                               Instant lastFetchedAt) {}

    private final SearchLogRepository logs;
    private final SearchBacklogRepository backlog;
    private final SearchBacklogService backlogService;
    private final JobRepository jobs;
    private final AdminSettings settings;
    private final RefreshService refresh;
    private final TransactionTemplate tx;
    private Clock clock = Clock.systemUTC();

    public SearchLogService(SearchLogRepository logs, SearchBacklogRepository backlog,
                            SearchBacklogService backlogService, JobRepository jobs, AdminSettings settings,
                            RefreshService refresh, PlatformTransactionManager txManager) {
        this.logs = logs;
        this.backlog = backlog;
        this.backlogService = backlogService;
        this.jobs = jobs;
        this.settings = settings;
        this.refresh = refresh;
        this.tx = new TransactionTemplate(txManager);
        // Its own transaction: the log is written even when the request reads inside a read-only one
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Tests move the clock forward instead of waiting 10 minutes. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    // ------------------------------------------------------------------ logging a committed search

    /**
     * Logs one committed search of the Jobs page with the stock it has (see the class comment). Nothing happens for
     * a search not worth keeping (SearchText.forBacklog) or a repeat.
     */
    public void record(Long userId, String typed) {
        String query = SearchText.forBacklog(typed);
        if (userId == null || query.isEmpty()) return;
        try {
            Instant now = clock.instant();
            Logged logged = tx.execute(status -> saveLog(userId, query, now));
            if (logged != null && logged.changedAnything()) updateBacklog(query, logged, now);
        } catch (RuntimeException e) {
            // The Jobs page matters more than its log (the search text is not written out: it is the user's)
            log.warn("Could not log a search: {}", e.toString());
        }
    }

    /**
     * Logs the search with its stock: as a refinement of the user's previous search (it replaces that row), or as a
     * new search unless it is a repeat within 10 minutes or the user is flooding. The stock is counted only here, so
     * a repeated search (the next page, a reload: the usual case) costs no count.
     */
    private Logged saveLog(Long userId, String query, Instant now) {
        Optional<SearchLog> previous = logs.findFirstByUserIdAndCreatedAtAfterOrderByCreatedAtDescIdDesc(userId,
                now.minus(REFINE_WINDOW));
        if (previous.isPresent() && SearchRefinement.refines(previous.get().getQuery(), query)) {
            return replace(previous.get(), query, now);
        }
        if (searchedLately(userId, query, now)) return Logged.nothing();
        if (logs.countByUserIdAndCreatedAtAfter(userId, now.minus(Duration.ofHours(1))) >= MAX_LOGGED_PER_HOUR) {
            return Logged.nothing();
        }
        int stock = stockFor(query);
        logs.save(new SearchLog(userId, query, stock, now));
        return new Logged(stock, null, false);
    }

    /**
     * The user typed the previous search on or corrected it: its row becomes the new search. When the user made the
     * new search a moment ago already (back to it after a detour), the half-typed row simply goes.
     */
    private Logged replace(SearchLog previous, String query, Instant now) {
        String replaced = previous.getQuery();
        boolean replacedCounted = previous.getResults() < settings.backlogMinResults();
        if (searchedLately(previous.getUserId(), query, now)) {
            logs.delete(previous);
            return new Logged(NOT_COUNTED, replaced, replacedCounted);
        }
        int stock = stockFor(query);
        previous.refine(query, stock, now);
        logs.save(previous);
        return new Logged(stock, replaced, replacedCounted);
    }

    private boolean searchedLately(Long userId, String query, Instant now) {
        return logs.existsByUserIdAndQueryAndCreatedAtAfter(userId, query, now.minus(REPEAT_WINDOW));
    }

    /**
     * The open jobs of the whole catalogue, every place, that the Jobs page finds for the search: the same words,
     * synonyms and texts as the page (repo.JobPageQuery.countOpenForSearch, userdata.SearchWords), so a search the
     * page answers well is never queued as "found few", and one it cannot answer is.
     */
    private int stockFor(String query) {
        long open = jobs.countOpenForSearch(query);
        return (int) Math.min(open, Integer.MAX_VALUE);
    }

    /**
     * synchronized: two requests at the same moment must not both create the backlog row of one search (its text is
     * unique). The log above needs no lock, so a repeated search (the next page, a reload: the usual case) never waits.
     */
    private synchronized void updateBacklog(String query, Logged logged, Instant now) {
        tx.executeWithoutResult(status -> {
            if (logged.replaced() != null) forgetReplacedSearch(logged, query);
            if (logged.stock() != NOT_COUNTED) countInBacklog(query, logged.stock(), now);
        });
    }

    /**
     * The replaced search no longer counts in the backlog. A WAITING row that nobody searches any more (no log row
     * has its text) was there only because of the half-typed search: it becomes the new search when that one goes
     * into the backlog and has no row yet, otherwise it goes. A row other people searched, or one already explored,
     * stays, one search less.
     */
    private void forgetReplacedSearch(Logged logged, String query) {
        Optional<SearchBacklog> found = backlog.findByQuery(logged.replaced());
        if (found.isEmpty()) return;
        SearchBacklog row = found.get();
        int searchedBy = (int) logs.countUsersWhoSearched(row.getQuery());
        boolean onlyTheReplacedSearch = searchedBy == 0 && row.getStatus() == BacklogStatus.WAITING;
        if (!onlyTheReplacedSearch) {
            if (logged.replacedCounted()) row.uncountSearch(searchedBy);
            backlog.save(row);
            return;
        }
        boolean newSearchTakesItsPlace = logged.stock() != NOT_COUNTED && belongsInBacklog(query, logged.stock())
                && backlog.findByQuery(query).isEmpty();
        if (newSearchTakesItsPlace) {
            row.renameTo(query);
            if (logged.replacedCounted()) row.uncountSearch(0);   // countInBacklog counts the new search next
            backlog.saveAndFlush(row);
        } else {
            backlog.delete(row);
            backlog.flush();
        }
    }

    /**
     * A search with less stock than the threshold (fewer open jobs, so 1 job counts too) is counted in the backlog
     * (a new search starts as WAITING). One with enough stock only updates "last results" of a search already there,
     * so the admin sees that it is solved; it does not count as "still searched" (that would make the refresh
     * explore it again).
     */
    private void countInBacklog(String query, int results, Instant now) {
        Optional<SearchBacklog> existing = backlog.findByQuery(query);
        if (results >= settings.backlogMinResults()) {
            existing.ifPresent(row -> {
                row.setLastResults(results);
                backlog.save(row);
            });
            return;
        }
        if (!belongsInBacklog(query, results)) return;
        SearchBacklog row = existing.orElseGet(() -> new SearchBacklog(query));
        row.countSearch(results, (int) logs.countUsersWhoSearched(query), now);
        backlog.save(row);
    }

    /**
     * Little stock, and the job sites can be asked for it: "Find jobs" sends only short words to the job sites (a
     * longer search could never be explored), and contact details or a link may be personal (the admin's backlog
     * never shows them and no job site is sent them; forBacklog already keeps them out of the log).
     */
    private boolean belongsInBacklog(String query, int results) {
        return results < settings.backlogMinResults() && query.length() <= RefreshService.MAX_TERM_LENGTH
                && !SearchText.looksPersonal(query);
    }

    // ------------------------------------------------------------------ what the visitor is told

    /**
     * Whether this search is in the backlog, and about when the job sites are searched for it (see SearchStatus).
     * Empty for a search not worth keeping, one not in the backlog, and one the admin ignored. Never throws: the
     * Jobs page works without it.
     */
    public Optional<SearchStatus> statusOf(String typed) {
        String query = SearchText.forBacklog(typed);
        if (query.isEmpty()) return Optional.empty();
        try {
            Optional<SearchBacklog> found = backlog.findByQuery(query);
            if (found.isEmpty() || found.get().getStatus() == BacklogStatus.IGNORED) return Optional.empty();
            SearchBacklog row = found.get();
            Instant next = row.getStatus() == BacklogStatus.FAILED ? null : nextExploreOf(row);
            return Optional.of(new SearchStatus(true, row.getQuery(), row.getStatus().name(), next, row.getLastFetchedAt()));
        } catch (RuntimeException e) {
            log.warn("Could not read the backlog status of a search: {}", e.toString());
            return Optional.empty();
        }
    }

    /**
     * The backlog search that has this one's turn: each one explores the next backlogPerRun searches of the queue
     * (most searched first), every backlogEveryMinutes. Null when no backlog search is planned, and for a FETCHED
     * search that is not due again.
     */
    private Instant nextExploreOf(SearchBacklog row) {
        Instant nextRun = refresh.nextBacklogSearch();
        if (nextRun == null) return null;
        List<SearchBacklog> queue = backlogService.dueForExplore(QUEUE_LOOKED_AT);
        int place = placeInQueue(queue, row.getId());
        if (place < 0 && row.getStatus() != BacklogStatus.WAITING) return null;
        if (place < 0) place = queue.size();                  // further down than the part looked at
        int runsBefore = place / settings.backlogPerRun();
        return nextRun.plus(Duration.ofMinutes((long) runsBefore * settings.backlogEveryMinutes()));
    }

    private static int placeInQueue(List<SearchBacklog> queue, Long id) {
        for (int i = 0; i < queue.size(); i++) {
            if (queue.get(i).getId().equals(id)) return i;
        }
        return -1;
    }
}
