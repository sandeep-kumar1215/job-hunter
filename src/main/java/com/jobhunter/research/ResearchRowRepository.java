package com.jobhunter.research;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Database access for the Company lists' companies (shared by everybody) and their live job counts for one user. */
public interface ResearchRowRepository extends JpaRepository<ResearchRow, Long> {

    List<ResearchRow> findByListOrderByRankAsc(ResearchList list);

    long countByList(ResearchList list);

    List<ResearchRow> findByListIdOrderByRankAscIdAsc(Long listId);

    long countByListId(Long listId);

    /** Rows from before the lists were managed in the app (CompanyListMigration gives them their list). */
    List<ResearchRow> findByListAndListIdIsNull(ResearchList list);

    /** Rows whose status was set in the app before users existed (ResearchMigration). */
    List<ResearchRow> findByStatusChangedAtIsNotNull();

    /**
     * One line per company name among the jobs this user has not hidden or rejected (no UserJob row = NEW = open):
     * [company, open jobs, jobs relevant to the user's skills scoring at least minScore (his JobMatch), newest firstSeen].
     */
    @Query("""
            select j.company, count(j),
                   sum(case when m.relevant = true and m.score >= :minScore then 1 else 0 end),
                   max(j.firstSeen)
            from Job j
            left join UserJob uj on uj.jobId = j.id and uj.userId = :userId
            left join JobMatch m on m.jobId = j.id and m.userId = :userId
            where j.company is not null
              and (uj.status is null or (uj.hidden = false and uj.status <> com.jobhunter.model.JobStatus.REJECTED))
            group by j.company
            """)
    List<Object[]> openJobsByCompany(@Param("userId") Long userId, @Param("minScore") int minScore);
}
