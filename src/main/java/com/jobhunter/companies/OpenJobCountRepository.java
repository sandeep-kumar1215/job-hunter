package com.jobhunter.companies;

import java.util.List;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import com.jobhunter.model.Job;

/**
 * The open jobs per company name for one job seeker, in ONE grouped query, for the company directory. It counts the
 * jobs his Jobs page lists for a company ("Active", any place, any date, every score): open postings only, not the
 * ones he hid or was rejected for, and somebody's application e-mail only for that person (as repo.JobPageQueryImpl).
 */
public interface OpenJobCountRepository extends Repository<Job, Long> {

    @Query("""
            select new com.jobhunter.companies.CompanyJobCount(j.company, count(j))
            from Job j
            left join UserJob u on u.jobId = j.id and u.userId = :userId
            where j.company is not null and j.closedAt is null
              and (j.source <> :privateSource or u.id is not null)
              and (u.status is null or (u.hidden = false and u.status <> com.jobhunter.model.JobStatus.REJECTED))
            group by j.company
            """)
    List<CompanyJobCount> countOpenJobsByCompany(@Param("userId") Long userId, @Param("privateSource") String privateSource);
}
