package com.jobhunter.search;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * A search that found few jobs: one row per search text, counted every time somebody makes it again.
 * The backlog searches (every 30 minutes by default) and the scheduled refresh explore the most searched ones
 * (RefreshService), so the next search finds more.
 * An explore in which every source failed is counted as a failed attempt, with the reason (lastError).
 */
@Entity
@Table(name = "search_backlog", indexes = {
        @Index(name = "ux_search_backlog_query", columnList = "query", unique = true),
        @Index(name = "ix_search_backlog_status", columnList = "status")
})
public class SearchBacklog {

    /** The longest lastError kept. */
    public static final int MAX_ERROR_LENGTH = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The cleaned search text (see SearchText.forBacklog). */
    @Column(nullable = false, length = SearchText.MAX_QUERY_LENGTH)
    private String query;

    /** How many times it was searched with few results. */
    private int searches;

    /** How many different users searched it. */
    private int users;

    private Instant lastSearchedAt;

    /** The stock of the latest search: how many open jobs matched it (see SearchLogService). */
    private int lastResults;

    /** When it was last explored; null = never. */
    private Instant lastFetchedAt;

    // Plain varchar (no generated CHECK list), so adding a status never breaks an existing database
    // (SearchBacklogMigration removes the list that the first version of this table was created with)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, columnDefinition = "varchar(20)")
    private BacklogStatus status = BacklogStatus.WAITING;

    /**
     * Explores in a row in which every source failed; back to 0 when one answers or the admin retries.
     * "default 0" fills the rows of a database that existed before this column.
     */
    @Column(columnDefinition = "integer default 0")
    private int failedAttempts;

    /** What the sources said the last time all of them failed; null when the last explore worked. */
    @Column(length = MAX_ERROR_LENGTH)
    private String lastError;

    protected SearchBacklog() {
        // for JPA
    }

    public SearchBacklog(String query) {
        this.query = query;
    }

    /** Somebody made this search again and found few jobs. */
    void countSearch(int results, int distinctUsers, Instant at) {
        searches++;
        users = distinctUsers;
        lastResults = results;
        lastSearchedAt = at;
    }

    /**
     * One search that counted here was replaced (the user typed it on or corrected it, SearchLogService): one search
     * less, never below 0, and the number of different people as the log has it now.
     */
    void uncountSearch(int distinctUsers) {
        searches = Math.max(0, searches - 1);
        users = distinctUsers;
    }

    /**
     * The search that put this row here was half typed, and nobody else made it: the row becomes the finished search
     * (SearchLogService). That text was never explored, so the explores count from zero.
     */
    void renameTo(String finishedQuery) {
        query = finishedQuery;
        lastFetchedAt = null;
        clearFailures();
    }

    /**
     * The start-up clean-up (SearchCleanupMigration) found two rows for one search (an old one with punctuation,
     * "react, angular", and the clean one): this row takes over the other's searches.
     */
    void absorb(SearchBacklog other, int distinctUsers) {
        searches += other.searches;
        users = distinctUsers;
        if (lastSearchedAt == null || (other.lastSearchedAt != null && other.lastSearchedAt.isAfter(lastSearchedAt))) {
            lastSearchedAt = other.lastSearchedAt;
            lastResults = other.lastResults;
        }
    }

    /** The start-up clean-up writes an old row's text as SearchText.forBacklog cleans it today. */
    void cleanedTo(String cleanedQuery) {
        query = cleanedQuery;
    }

    /** An explore in which at least one source answered. */
    void fetched(Instant at) {
        lastFetchedAt = at;
        clearFailures();
    }

    /** An explore in which every source asked failed. */
    void failedAttempt(String reason) {
        failedAttempts++;
        lastError = reason;
    }

    /** A fresh start: the next explores count from zero again. */
    void clearFailures() {
        failedAttempts = 0;
        lastError = null;
    }

    public Long getId() { return id; }
    public String getQuery() { return query; }
    public int getSearches() { return searches; }
    public int getUsers() { return users; }
    public Instant getLastSearchedAt() { return lastSearchedAt; }
    public int getLastResults() { return lastResults; }
    public void setLastResults(int v) { this.lastResults = v; }
    public Instant getLastFetchedAt() { return lastFetchedAt; }
    public void setLastFetchedAt(Instant v) { this.lastFetchedAt = v; }
    public BacklogStatus getStatus() { return status; }
    public void setStatus(BacklogStatus v) { this.status = v; }
    public int getFailedAttempts() { return failedAttempts; }
    public String getLastError() { return lastError; }
}
