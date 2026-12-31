package com.jobhunter.userdata;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Database access for JobMatch (each user's score per job). */
public interface JobMatchRepository extends JpaRepository<JobMatch, Long> {

    Optional<JobMatch> findByUserIdAndJobId(Long userId, Long jobId);

    List<JobMatch> findByUserIdAndJobIdIn(Long userId, Collection<Long> jobIds);

    /** Jobs first seen since the given time that fit the user's skills ("new today"). */
    @Query("""
            select count(m) from JobMatch m, Job j
            where j.id = m.jobId and m.userId = :userId and m.relevant = true and j.firstSeen >= :since
            """)
    long countRelevantSince(@Param("userId") Long userId, @Param("since") Instant since);

    /** Jobs first seen since the given time that score at least minScore for the user ("strong today"). */
    @Query("""
            select count(m) from JobMatch m, Job j
            where j.id = m.jobId and m.userId = :userId and m.score >= :minScore and j.firstSeen >= :since
            """)
    long countScoringSince(@Param("userId") Long userId, @Param("minScore") int minScore, @Param("since") Instant since);

    /** Housekeeping removed these jobs: their rows go too (one statement). */
    @Modifying
    @Query("delete from JobMatch m where m.jobId in :jobIds")
    int deleteForJobs(@Param("jobIds") Collection<Long> jobIds);
}
