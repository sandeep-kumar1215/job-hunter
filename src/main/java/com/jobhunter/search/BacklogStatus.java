package com.jobhunter.search;

/**
 * Where a search of the backlog stands.
 * WAITING: found few jobs, the next light backlog search (every 30 minutes) or scheduled refresh may explore it.
 * FETCHED: explored, and at least one source answered (explored again after 7 days when people still search it).
 * FAILED: explored 3 times in a row and every source asked failed each time; the backlog searches and the scheduled
 * refresh leave it alone until the admin retries it (back to WAITING).
 * IGNORED: the admin said "not worth fetching"; no backlog search or scheduled refresh ever explores it.
 * Stored as plain text (SearchBacklog.status), so adding a status never breaks an existing database.
 */
public enum BacklogStatus {
    WAITING, FETCHED, FAILED, IGNORED
}
