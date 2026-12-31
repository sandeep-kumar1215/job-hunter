package com.jobhunter.search;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Database access for the search backlog. */
public interface SearchBacklogRepository extends JpaRepository<SearchBacklog, Long> {

    Optional<SearchBacklog> findByQuery(String query);

    Page<SearchBacklog> findByStatus(BacklogStatus status, Pageable page);

    long countByStatus(BacklogStatus status);

    /**
     * The searches the scheduled refresh may explore: every WAITING one, and a FETCHED one again when it was fetched
     * before the given time and somebody searched it (with few results) after that fetch. IGNORED ones never.
     * The order and the number of rows come from the Pageable.
     */
    @Query("""
            select b from SearchBacklog b
            where b.status = com.jobhunter.search.BacklogStatus.WAITING
               or (b.status = com.jobhunter.search.BacklogStatus.FETCHED
                   and b.lastFetchedAt < :fetchedBefore and b.lastSearchedAt > b.lastFetchedAt)
            """)
    List<SearchBacklog> findDueForExplore(@Param("fetchedBefore") Instant fetchedBefore, Pageable page);
}
