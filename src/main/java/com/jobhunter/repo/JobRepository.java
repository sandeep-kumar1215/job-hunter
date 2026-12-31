package com.jobhunter.repo;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.jobhunter.model.Job;

/**
 * Database access for the shared job catalogue. The query behind each user's Jobs page (pageForUser) comes from
 * JobPageQuery, because it is built from the filters the user set.
 */
public interface JobRepository extends JpaRepository<Job, Long>, JobPageQuery {

    Optional<Job> findByDedupeKey(String dedupeKey);

    Optional<Job> findFirstByUrl(String url);

    /** The stored jobs with one of these links (IngestService: a job the rules leave out now may be stored already). */
    List<Job> findByUrlIn(Collection<String> urls);

    List<Job> findTop100ByCompanyContainingIgnoreCaseOrderByFirstSeenDesc(String company);

    /** The next batch of jobs below the given id, newest first (re-scoring walks the whole catalogue this way). */
    List<Job> findTop500ByIdLessThanOrderByIdDesc(Long beforeId);

    /** Jobs with a status or notes from the single-user version (read once by the migration). */
    @Query("select j from Job j where j.legacyStatus <> com.jobhunter.model.JobStatus.NEW or j.legacyNotes is not null")
    List<Job> findWithLegacyState();

    /** The open jobs of one company's careers board: its job system (the source) and the company (the detail). */
    List<Job> findBySourceAndSourceDetailAndClosedAtIsNull(String source, String sourceDetail);

    /**
     * Closes every open job not seen since the given time, with the given reason. A job made from someone's
     * application e-mail (privateSource) is not a posting, so it is never closed.
     */
    @Modifying
    @Query("""
            update Job j set j.closedAt = :at, j.closedReason = :reason
            where j.closedAt is null and j.lastSeen < :before and j.source <> :privateSource
            """)
    int closeNotSeenSince(@Param("before") Instant before, @Param("at") Instant at, @Param("reason") String reason,
                          @Param("privateSource") String privateSource);

    // The stock of a search (how many open jobs a search of the Jobs page finds) is JobPageQuery.countOpenForSearch:
    // the same words, synonyms and texts as the page itself (userdata.SearchWords).
}
