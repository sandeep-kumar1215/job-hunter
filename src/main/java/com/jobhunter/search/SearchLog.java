package com.jobhunter.search;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * One search a user made in the Jobs page's search box (one the page says he committed: Enter, the Search button or
 * a pause in typing), and the stock it has: how many open jobs of the whole catalogue match it (SearchLogService).
 * The backlog (SearchBacklog) is built from the searches with little stock.
 */
@Entity
@Table(name = "search_log", indexes = {
        @Index(name = "ix_search_log_user_time", columnList = "userId, createdAt"),   // "same search in the last 10 minutes?"
        @Index(name = "ix_search_log_query", columnList = "query")                   // "how many people searched this?"
})
public class SearchLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long userId;

    /** Cleaned (SearchText.forBacklog): lower case, single spaces, no punctuation noise, at most 100 characters. */
    @Column(nullable = false, length = SearchText.MAX_QUERY_LENGTH)
    private String query;

    /** How many open jobs of the whole catalogue match the search text (not only what this user's filters showed). */
    private int results;

    @Column(nullable = false)
    private Instant createdAt;

    protected SearchLog() {
        // for JPA
    }

    public SearchLog(Long userId, String query, int results, Instant createdAt) {
        this.userId = userId;
        this.query = query;
        this.results = results;
        this.createdAt = createdAt;
    }

    /**
     * The user typed this search on, cut it back or corrected it a moment later (SearchRefinement): this row is the
     * new search now, with its own stock and time. So "python dev", then "python developer", is one search.
     */
    void refine(String newQuery, int newResults, Instant at) {
        this.query = newQuery;
        this.results = newResults;
        this.createdAt = at;
    }

    /** The start-up clean-up (SearchCleanupMigration) writes an old row's text as forBacklog cleans it today. */
    void cleanedTo(String cleanedQuery) {
        this.query = cleanedQuery;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public String getQuery() { return query; }
    public int getResults() { return results; }
    public Instant getCreatedAt() { return createdAt; }
}
