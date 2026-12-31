package com.jobhunter.search;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Database access for the search log. Spring Data writes most queries from the method names. */
public interface SearchLogRepository extends JpaRepository<SearchLog, Long> {

    /** Did this user make this search after the given time? (A repeat is not logged again.) */
    boolean existsByUserIdAndQueryAndCreatedAtAfter(Long userId, String query, Instant after);

    /** How many searches of this user were logged after the given time (the flood guard). */
    long countByUserIdAndCreatedAtAfter(Long userId, Instant after);

    /**
     * This user's latest search after the given time (the newest row first; with equal times the last one saved):
     * the one a new search may type on or correct (SearchRefinement).
     */
    Optional<SearchLog> findFirstByUserIdAndCreatedAtAfterOrderByCreatedAtDescIdDesc(Long userId, Instant after);

    /** Every search, user by user, in the order they were made (the start-up clean-up, SearchCleanupMigration). */
    List<SearchLog> findAllByOrderByUserIdAscCreatedAtAscIdAsc();

    /** How many different users made this search. */
    @Query("select count(distinct s.userId) from SearchLog s where s.query = :query")
    long countUsersWhoSearched(@Param("query") String query);
}
