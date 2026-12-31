package com.jobhunter.repo;

import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * A trigram index on the jobs' descriptions, so that PostgreSQL finds a search word inside them without reading every
 * description (the Jobs page's search, JobPageQueryImpl: "lower(t.description) like '%kafka%'"). PostgreSQL keeps a
 * long description compressed: reading all of them takes about 2 seconds for 60,000 jobs; with the index a rare word
 * takes about 0.1 s and a word in nearly every description about 1 s (measured on synthetic data, 4.3 KB per
 * description). Titles, companies and places are short and need no index.
 * <p>
 * PostgreSQL only, with its pg_trgm extension (it comes with PostgreSQL; creating it needs the database's owner). H2
 * (the tests, the app without PostgreSQL) gets nothing. Made once, in the background after the start; until the index
 * is there (ready), and on a database where it cannot be made, the search reads the descriptions as before: slower,
 * never wrong. A refusal is written to the log once, with what to do.
 */
@Component
public class JobTextIndexes {

    private static final Logger log = LoggerFactory.getLogger(JobTextIndexes.class);

    static final String INDEX_NAME = "ix_job_description_trgm";
    static final String CREATE_EXTENSION = "create extension if not exists pg_trgm";
    /** The same expression as the search's test ("lower(description) like ..."), or PostgreSQL could not use it. */
    static final String CREATE_INDEX = "create index if not exists " + INDEX_NAME
            + " on job using gin (lower(description) gin_trgm_ops)";
    /** The same on Job.searchText (the search's words: "like '% intern %'", no lower() at search time). */
    static final String SEARCH_TEXT_INDEX = "ix_job_search_text_trgm";
    static final String CREATE_SEARCH_TEXT_INDEX = "create index if not exists " + SEARCH_TEXT_INDEX
            + " on job using gin (search_text gin_trgm_ops)";
    private static final String IS_VALID = """
            select count(*) from pg_index i join pg_class c on c.oid = i.indexrelid
            where c.relname = ? and i.indisvalid
            """;

    /** True once the index is there and valid: the search then looks in the descriptions through it. */
    private static volatile boolean ready;
    /** True once the index on Job.searchText is there and valid. */
    private static volatile boolean searchTextReady;

    private final DataSource dataSource;
    private final JdbcTemplate jdbc;

    public JobTextIndexes(DataSource dataSource, JdbcTemplate jdbc) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
    }

    /** Whether the search may count on the index (JobPageQueryImpl). */
    public static boolean ready() {
        return ready;
    }

    /** Whether the search may count on the index of Job.searchText (JobPageQueryImpl). */
    public static boolean searchTextReady() {
        return searchTextReady;
    }

    /** Tests switch the search's form without a PostgreSQL database. */
    static void markReady(boolean isReady) {
        ready = isReady;
        searchTextReady = isReady;
    }

    /**
     * After the start, in the background: the first time, building the index on 12,000 jobs takes a few seconds
     * (meanwhile new jobs wait to be stored); later starts find it there at once.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void makeInTheBackground() {
        Thread worker = new Thread(this::makeWhenPostgres, "search-index");
        worker.setDaemon(true);
        worker.start();
    }

    /** Creates the extension and the index on PostgreSQL; never throws (the search works without them). */
    void makeWhenPostgres() {
        try {
            if (!isPostgres()) return;
            jdbc.execute(CREATE_EXTENSION);
            jdbc.execute(CREATE_INDEX);
            Integer valid = jdbc.queryForObject(IS_VALID, Integer.class, INDEX_NAME);
            ready = valid != null && valid > 0;
            if (ready) log.info("Search: the descriptions' trigram index {} is ready", INDEX_NAME);
            jdbc.execute(CREATE_SEARCH_TEXT_INDEX);
            Integer validText = jdbc.queryForObject(IS_VALID, Integer.class, SEARCH_TEXT_INDEX);
            searchTextReady = validText != null && validText > 0;
            if (searchTextReady) log.info("Search: the search text's trigram index {} is ready", SEARCH_TEXT_INDEX);
        } catch (RuntimeException e) {
            log.warn("Search: no trigram index on the descriptions ({}): searches read every description, which is slower"
                    + " with many jobs. To add it, run as the database's owner: {}; then restart Job Hunter.",
                    e.getMessage(), CREATE_EXTENSION);
        }
    }

    private boolean isPostgres() {
        try (Connection connection = dataSource.getConnection()) {
            return "PostgreSQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName());
        } catch (SQLException e) {
            return false;
        }
    }
}
