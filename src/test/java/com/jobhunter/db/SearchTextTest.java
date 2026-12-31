package com.jobhunter.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.service.SearchTextBackfill;
import com.jobhunter.userdata.JobFilter;
import com.jobhunter.userdata.JobRow;

/**
 * Job.searchText: the description's words as the search reads them, kept on every save and filled once for the jobs
 * stored before it existed (service.SearchTextBackfill). Both ways of reading the description find the same jobs.
 */
class SearchTextTest extends AdminTestSupport {

    @Autowired JobRepository jobs;
    @Autowired SearchTextBackfill backfill;
    @Autowired JdbcTemplate jdbc;

    @AfterEach
    void searchTextAgain() {
        SearchTextBackfill.markDone(true);
    }

    @Test
    void theSearchTextIsTheDescriptionsWordsInLowerCaseWithASpaceAtEachEnd() {
        assertThat(Job.searchTextOf("Java Developer (C++), node.js!\nPune")).isEqualTo(" java developer c++ node js pune ");
        assertThat(Job.searchTextOf("  !! ")).isNull();
        assertThat(Job.searchTextOf(null)).isNull();
    }

    @Test
    void savingAJobKeepsItsSearchTextUpToDate() {
        Job job = DbTestData.job(DbTestData.uniqueWord("sorb") + " Engineer", "Acme", "greenhouse", 0);
        job.setDescription("Kotlin and Compose.");
        jobs.save(job);
        assertThat(jobs.findById(job.getId()).orElseThrow().getSearchText()).isEqualTo(" kotlin and compose ");

        Job stored = jobs.findById(job.getId()).orElseThrow();
        stored.setDescription("Rust, now.");
        jobs.save(stored);
        assertThat(jobs.findById(job.getId()).orElseThrow().getSearchText()).isEqualTo(" rust now ");
    }

    @Test
    void theJobsStoredBeforeTheSearchTextGetItOnceAndBothWaysFindTheSameJobs() {
        // Arrange: two jobs as an older version stored them: no search text
        AppUser asha = visitor(DbTestData.uniqueWord("text-asha"));
        String w = DbTestData.uniqueWord("larch");
        Job intern = DbTestData.job(w + " Graduate Engineer", "Acme", "greenhouse", 0);
        intern.setDescription("A paid intern role.");
        Job internal = DbTestData.job(w + " Tools Engineer", "Acme", "greenhouse", 0);
        internal.setDescription("Our internal platform.");
        jobs.saveAll(List.of(intern, internal));
        jdbc.update("update job set search_text = null where id in (?, ?)", intern.getId(), internal.getId());
        SearchTextBackfill.markDone(false);
        List<String> readingDescriptions = titlesFor(asha, w + " intern");

        // Act
        int filled = backfill.fillStoredJobs();
        SearchTextBackfill.markDone(true);

        // Assert
        assertThat(filled).isGreaterThanOrEqualTo(2);
        assertThat(jobs.findById(intern.getId()).orElseThrow().getSearchText()).isEqualTo(" a paid intern role ");
        assertThat(readingDescriptions).containsExactly(intern.getTitle());
        assertThat(titlesFor(asha, w + " intern")).containsExactly(intern.getTitle());
        assertThat(titlesFor(asha, w + " internal")).containsExactly(internal.getTitle());
    }

    private List<String> titlesFor(AppUser user, String q) {
        JobFilter filter = JobFilter.of("ALL", 0, false, null, null, null, q, null, "score", "all");
        List<String> titles = new ArrayList<>();
        for (JobRow row : jobs.pageForUser(user.getId(), filter, PageRequest.of(0, 50)).getContent()) {
            titles.add(row.job().getTitle());
        }
        return titles;
    }
}
