package com.jobhunter.repo;

import java.time.Instant;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import com.jobhunter.userdata.JobFilter;
import com.jobhunter.userdata.JobRow;

/**
 * The query behind each user's Jobs page. A separate interface because its query is built in Java from the filters
 * the user set (see JobPageQueryImpl); JobRepository extends it, so callers simply use JobRepository.pageForUser.
 */
public interface JobPageQuery {

    /** One page of the user's jobs for the given filter: one query for the rows, and one for the total when needed. */
    Page<JobRow> pageForUser(Long userId, JobFilter filter, Pageable pageable);

    /**
     * How many open jobs of the whole catalogue, every place, a search of the Jobs page finds: its words as the page
     * looks for them (userdata.SearchWords), without anybody's skills, score or date filter. The stock of a search
     * for the search backlog; 0 for a text without words.
     */
    long countOpenForSearch(String typed);

    /**
     * How many jobs of the user's Jobs page for this filter were first seen after the given time: the same conditions
     * as pageForUser, plus one on Job.firstSeen. The "N new" of a saved search (savedsearch.SavedSearchService).
     */
    long countNewForUser(Long userId, JobFilter filter, Instant seenAfter);

    /** True when an open job's company has this name inside ("%acme tech%", JobFilter.withCompanyPhrase). */
    boolean anyOpenJobAtCompany(String companyPattern);
}
