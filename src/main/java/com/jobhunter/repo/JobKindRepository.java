package com.jobhunter.repo;

import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import com.jobhunter.model.Job;
import com.jobhunter.model.ProfileSetting.JobType;

/**
 * The queries of service.JobKindBackfill, which works out the kind of the stored jobs (region, years asked, type) a
 * batch at a time. A second repository of the Job table, kept apart because it reads and writes only these few
 * columns: it reads plain values (JobText, JobPlace), not whole jobs, and its updates change only the kind columns,
 * so a refresh that changes the same job meanwhile (seen again, closed) keeps its own changes.
 */
public interface JobKindRepository extends Repository<Job, Long> {

    /** The next jobs without a kind (stored before kinds existed), by id: the page gives the batch size. */
    @Query("""
            select new com.jobhunter.repo.JobText(j.id, j.title, j.description, j.location, j.overseas, j.expMin, j.expMax)
            from Job j where j.jobType is null and j.id > :afterId order by j.id
            """)
    List<JobText> withoutKindAfter(@Param("afterId") long afterId, Pageable batch);

    /** The next jobs abroad, by id, with their place and region (the regions are worked out again after a change). */
    @Query("""
            select new com.jobhunter.repo.JobPlace(j.id, j.location, j.region)
            from Job j where j.overseas = true and j.id > :afterId order by j.id
            """)
    List<JobPlace> abroadAfter(@Param("afterId") long afterId, Pageable batch);

    @Modifying
    @Query("""
            update Job j set j.region = :region, j.expMinYears = :expMinYears, j.expMaxYears = :expMaxYears,
                             j.jobType = :jobType
            where j.id = :id
            """)
    int saveKind(@Param("id") Long id, @Param("region") String region, @Param("expMinYears") Integer expMinYears,
                 @Param("expMaxYears") Integer expMaxYears, @Param("jobType") JobType jobType);

    @Modifying
    @Query("update Job j set j.region = :region where j.id = :id")
    int saveRegion(@Param("id") Long id, @Param("region") String region);

    /** How many stored jobs have no kind yet (0 once the backfill is done). */
    @Query("select count(j) from Job j where j.jobType is null")
    long countWithoutKind();
}
