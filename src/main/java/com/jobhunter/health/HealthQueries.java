package com.jobhunter.health;

import java.util.List;

import org.springframework.stereotype.Repository;

import com.jobhunter.model.Company;
import com.jobhunter.model.ProfileSetting;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * The few counts of the self-test that the Jobs page query (repo.JobPageQuery) does not give. Read-only, standard
 * JPQL, so they run the same on H2 and PostgreSQL.
 */
@Repository
public class HealthQueries {

    @PersistenceContext
    private EntityManager em;

    /** Every open job: the database's quick answer (the "database answers" check times it). */
    public long countOpenJobs() {
        return em.createQuery("select count(j) from Job j where j.closedAt is null", Long.class).getSingleResult();
    }

    /**
     * Open jobs that clearly take freshers: they ask for 0 years (service.ExperienceClassifier) and are not an
     * internship (internships have their own check). Jobs that do not say how many years they ask are not counted:
     * the Jobs page shows them for every band, so they would hide a broken classifier.
     */
    public long countOpenFresherJobs() {
        return em.createQuery("""
                        select count(j) from Job j
                        where j.closedAt is null and j.expMinYears = 0 and (j.jobType is null or j.jobType <> :internship)
                        """, Long.class)
                .setParameter("internship", ProfileSetting.JobType.INTERNSHIP)
                .getSingleResult();
    }

    /** Switched-on companies whose last successful read found 0 jobs while the read before found some (Company.previousCount). */
    public List<Company> companiesDroppedToZero() {
        return em.createQuery("""
                        select c from Company c
                        where c.enabled = true and c.lastCount = 0 and c.previousCount > 0
                        order by c.name
                        """, Company.class)
                .getResultList();
    }
}
