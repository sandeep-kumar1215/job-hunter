package com.jobhunter.userdata;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.jobhunter.model.JobStatus;

/** Database access for UserJob (each user's application stage, saved and hidden flags, and notes per job). */
public interface UserJobRepository extends JpaRepository<UserJob, Long> {

    Optional<UserJob> findByUserIdAndJobId(Long userId, Long jobId);

    List<UserJob> findByUserIdAndJobIdIn(Long userId, Collection<Long> jobIds);

    /**
     * The user's jobs in these statuses, most recently changed first. "nulls last" because H2 and PostgreSQL disagree
     * on where a missing date goes (PostgreSQL would put it first in a descending order).
     */
    @Query("""
            select u from UserJob u
            where u.userId = :userId and u.status in :statuses
            order by u.statusChangedAt desc nulls last, u.id desc
            """)
    List<UserJob> findByUserIdAndStatusIn(@Param("userId") Long userId,
                                          @Param("statuses") Collection<JobStatus> statuses);

    /** The user's jobs in these stages plus the ones he saved: the jobs he acted on, most recently changed first. */
    @Query("""
            select u from UserJob u
            where u.userId = :userId and (u.status in :stages or u.saved = true)
            order by u.statusChangedAt desc nulls last, u.id desc
            """)
    List<UserJob> findInStagesOrSaved(@Param("userId") Long userId, @Param("stages") Collection<JobStatus> stages);

    /** [stage, saved, hidden, count] for every combination the user has at least one job in. */
    @Query("""
            select u.status, u.saved, u.hidden, count(u) from UserJob u
            where u.userId = :userId
            group by u.status, u.saved, u.hidden
            """)
    List<Object[]> countByStageAndFlags(@Param("userId") Long userId);

    /**
     * How many of the user's jobs are in these stages. As in the Applications list (findByUserIdAndStatusIn with
     * its jobs), a job that no longer exists does not count.
     */
    @Query("""
            select count(u) from UserJob u
            where u.userId = :userId and u.status in :statuses
              and exists (select j.id from Job j where j.id = u.jobId)
            """)
    long countInStages(@Param("userId") Long userId, @Param("statuses") Collection<JobStatus> statuses);

    /** Start-up migration: an old SAVED status becomes the saved flag, the stage NEW (SavedHiddenMigration). */
    @Modifying
    @Query("""
            update UserJob u set u.saved = true, u.status = com.jobhunter.model.JobStatus.NEW
            where u.status = com.jobhunter.model.JobStatus.SAVED
            """)
    int moveOldSavedStatusToFlag();

    /** Start-up migration: an old HIDDEN status becomes the hidden flag, the stage NEW (SavedHiddenMigration). */
    @Modifying
    @Query("""
            update UserJob u set u.hidden = true, u.status = com.jobhunter.model.JobStatus.NEW
            where u.status = com.jobhunter.model.JobStatus.HIDDEN
            """)
    int moveOldHiddenStatusToFlag();

    /** Rows with an old SAVED or HIDDEN status that also have an applied date (SavedHiddenMigration reports them). */
    @Query("""
            select count(u) from UserJob u
            where u.status in (com.jobhunter.model.JobStatus.SAVED, com.jobhunter.model.JobStatus.HIDDEN)
              and u.appliedAt is not null
            """)
    long countOldStatusesWithAppliedDate();

    /** Housekeeping removed these jobs: their rows go too (one statement). */
    @Modifying
    @Query("delete from UserJob u where u.jobId in :jobIds")
    int deleteForJobs(@Param("jobIds") Collection<Long> jobIds);
}
