package com.jobhunter.search;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.util.Text;

/**
 * The search backlog for the admin (list, ignore, restore, retry) and for the backlog searches and the scheduled
 * refresh (which searches to explore, and marking them fetched or failed). The searches get into the backlog through
 * SearchLogService.
 */
@Service
public class SearchBacklogService {

    /** A FETCHED search is explored again after this long, when people still search it and find few jobs. */
    static final Duration REFETCH_AFTER = Duration.ofDays(7);
    /** After this many explores in a row in which every source failed, a search is FAILED (out of the queue). */
    static final int MAX_FAILED_ATTEMPTS = 3;

    /**
     * Most searched first: by the number of different people, then by the number of searches (so one person
     * repeating a search cannot push it to the top), then the most recent; the id keeps the order stable.
     */
    static final Sort MOST_SEARCHED_FIRST = Sort.by(Sort.Order.desc("users"), Sort.Order.desc("searches"),
            Sort.Order.desc("lastSearchedAt"), Sort.Order.asc("id"));

    /**
     * One backlog row as the admin's table shows it.
     *
     * @param failedAttempts explores in a row in which every source failed
     * @param lastError      what the sources said the last time they all failed (null when the last explore worked)
     */
    public record BacklogView(Long id, String query, int searches, int users, int lastResults, Instant lastSearchedAt,
                              Instant lastFetchedAt, String status, int failedAttempts, String lastError) {
        static BacklogView of(SearchBacklog row) {
            return new BacklogView(row.getId(), row.getQuery(), row.getSearches(), row.getUsers(), row.getLastResults(),
                    row.getLastSearchedAt(), row.getLastFetchedAt(), row.getStatus().name(), row.getFailedAttempts(),
                    row.getLastError());
        }
    }

    private final SearchBacklogRepository backlog;
    private Clock clock = Clock.systemUTC();

    public SearchBacklogService(SearchBacklogRepository backlog) {
        this.backlog = backlog;
    }

    /** Tests set the time. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    // ------------------------------------------------------------------ the admin's table

    /** One page of the backlog, most searched first. status: WAITING, FETCHED, FAILED, IGNORED, or blank for all. */
    @Transactional(readOnly = true)
    public PageResult<BacklogView> page(String status, int page, int size) {
        PageRequest request = PageResult.request(page, size, MOST_SEARCHED_FIRST);
        Page<SearchBacklog> found = Text.blank(status) ? backlog.findAll(request)
                : backlog.findByStatus(parseStatus(status), request);
        return PageResult.of(found).map(BacklogView::of);
    }

    public Optional<SearchBacklog> find(Long id) {
        return backlog.findById(id);
    }

    /**
     * The admin's decision: IGNORED (the scheduled refresh never explores it) or WAITING (back in the queue; for a
     * FAILED search that is "retry": its failed attempts start from zero again). FETCHED and FAILED are not a choice:
     * only an explore sets them.
     *
     * @return empty when there is no backlog row with this id
     */
    @Transactional
    public Optional<BacklogView> setStatus(Long id, String status) {
        BacklogStatus wanted = parseStatus(status);
        if (wanted == BacklogStatus.FETCHED || wanted == BacklogStatus.FAILED) {
            throw new IllegalArgumentException("Status must be IGNORED or WAITING");
        }
        Optional<SearchBacklog> found = backlog.findById(id);
        found.ifPresent(row -> {
            row.setStatus(wanted);
            if (wanted == BacklogStatus.WAITING) row.clearFailures();
            backlog.save(row);
        });
        return found.map(BacklogView::of);
    }

    static BacklogStatus parseStatus(String status) {
        String name = status == null ? "" : status.strip().toUpperCase(Locale.ROOT);
        for (BacklogStatus s : BacklogStatus.values()) if (s.name().equals(name)) return s;
        throw new IllegalArgumentException("Status must be WAITING, FETCHED, FAILED or IGNORED");
    }

    public long countWaiting() {
        return backlog.countByStatus(BacklogStatus.WAITING);
    }

    // ------------------------------------------------------------------ the backlog searches and the scheduled refresh

    /**
     * The searches the light backlog search (every 30 minutes) or the scheduled refresh explores now, at most
     * {@code limit}, most searched first: the WAITING ones, and FETCHED ones fetched more than 7 days ago that people
     * searched again since. Never the IGNORED ones.
     */
    @Transactional(readOnly = true)
    public List<SearchBacklog> dueForExplore(int limit) {
        if (limit <= 0) return List.of();
        Instant fetchedBefore = clock.instant().minus(REFETCH_AFTER);
        return backlog.findDueForExplore(fetchedBefore, PageRequest.of(0, limit, MOST_SEARCHED_FIRST));
    }

    /**
     * After an explore in which at least one source answered: these searches are FETCHED, now, and their failed
     * attempts start from zero. One the admin ignored and then fetched by hand stays IGNORED, so the scheduled
     * refreshes still leave it alone.
     */
    @Transactional
    public void markFetched(Collection<Long> ids) {
        Instant now = clock.instant();
        for (SearchBacklog row : backlog.findAllById(ids)) {
            if (row.getStatus() != BacklogStatus.IGNORED) row.setStatus(BacklogStatus.FETCHED);
            row.fetched(now);
            backlog.save(row);
        }
    }

    /**
     * After an explore in which every source asked failed: nothing was fetched, so the status stays (WAITING stays
     * WAITING, for the next refresh) and the attempt is counted with the reason. After MAX_FAILED_ATTEMPTS in a row
     * the search is FAILED: the scheduled refresh leaves it alone and the admin sees why. One the admin ignored stays
     * IGNORED.
     */
    @Transactional
    public void markFailed(Collection<Long> ids, String reason) {
        for (SearchBacklog row : backlog.findAllById(ids)) {
            row.failedAttempt(Text.cut(reason, SearchBacklog.MAX_ERROR_LENGTH));
            boolean tooMany = row.getFailedAttempts() >= MAX_FAILED_ATTEMPTS;
            if (tooMany && row.getStatus() != BacklogStatus.IGNORED) row.setStatus(BacklogStatus.FAILED);
            backlog.save(row);
        }
    }
}
