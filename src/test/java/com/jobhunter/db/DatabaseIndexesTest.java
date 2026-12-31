package com.jobhunter.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Every lookup the visitors' pages make often has an index (DESIGN-B, B5), so the database finds the rows directly
 * instead of reading whole tables. The indexes come from the @Index annotations of the entities; this test reads them
 * back from the database's own description of its tables (JDBC metadata works on H2 and PostgreSQL alike).
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:db-tests;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file=",
        "spring.jpa.properties.hibernate.session_factory.statement_inspector=com.jobhunter.userdata.SqlRecorder"
})
class DatabaseIndexesTest {

    @Autowired DataSource dataSource;

    @Test
    void everyPerUserLookupHasAnIndexThatStartsWithTheUser() throws SQLException {
        assertThat(indexesOf("job_match")).contains(List.of("user_id", "score"), List.of("user_id", "job_id"));
        assertThat(indexesOf("user_job")).contains(List.of("user_id", "job_id"), List.of("user_id", "status"));
        assertThat(indexesOf("contact")).contains(List.of("owner_user_id"));
        assertThat(indexesOf("research_status")).contains(List.of("user_id", "row_id"));
        assertThat(indexesOf("application_event")).contains(List.of("user_id", "occurred_at"));
        assertThat(indexesOf("skill")).contains(List.of("user_id", "key_name"));
    }

    @Test
    void theJobsCatalogueIsIndexedForItsFiltersAndHousekeeping() throws SQLException {
        assertThat(indexesOf("job")).contains(List.of("first_seen"), List.of("company"), List.of("source"),
                List.of("url"), List.of("dedupe_key"));
        // removing a job looks up every user's rows for it
        assertThat(indexesOf("job_match")).contains(List.of("job_id"));
        assertThat(indexesOf("user_job")).contains(List.of("job_id"));
    }

    @Test
    void eachSourcesLastRunIsFoundByIndex() throws SQLException {
        // the admin's sidebar asks for the newest run of every source; the table grows with every refresh
        assertThat(indexesOf("source_run")).contains(List.of("source", "started_at"));
    }

    /** The column lists of every index of the table, in index order, in lower case. */
    private Set<List<String>> indexesOf(String table) throws SQLException {
        Map<String, List<String>> columnsByIndex = new TreeMap<>();
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            // H2 keeps unquoted names in upper case, PostgreSQL in lower case
            String name = meta.storesUpperCaseIdentifiers() ? table.toUpperCase(Locale.ROOT) : table;
            try (ResultSet rows = meta.getIndexInfo(null, null, name, false, false)) {
                while (rows.next()) {
                    String index = rows.getString("INDEX_NAME");
                    String column = rows.getString("COLUMN_NAME");
                    if (index == null || column == null) continue;      // a table statistics row
                    // the rows come ordered by index name and column position
                    columnsByIndex.computeIfAbsent(index, key -> new ArrayList<>()).add(column.toLowerCase(Locale.ROOT));
                }
            }
        }
        return new HashSet<>(columnsByIndex.values());
    }
}
