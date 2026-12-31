package com.jobhunter.research;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Repository;

import com.jobhunter.search.SearchText;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;

/**
 * The open jobs whose title has one of a list's keywords, for the "Matching" count of the Company lists
 * (ResearchService). One query for all companies: the title must contain a keyword (SQL LIKE, so the database sends
 * only those jobs); ResearchService then keeps the whole-word matches ("java" is not in "JavaScript") and matches the
 * company names to the list's rows. Standard JPQL with one bound parameter per keyword (works on H2 and PostgreSQL).
 */
@Repository
public class ListJobCounts {

    /** A job that may match: its company, its title and when Job Hunter first saw it. */
    public record TitleHit(String company, String title, Instant firstSeen) {}

    private final EntityManager em;

    public ListJobCounts(EntityManager em) {
        this.em = em;
    }

    /**
     * The jobs this user has not hidden or rejected (the same "open" as ResearchRowRepository.openJobsByCompany) whose
     * title contains one of the keywords (lower case, at most CompanyListService.MAX_KEYWORDS of them).
     */
    public List<TitleHit> openJobsWithTitleWords(Long userId, List<String> keywords) {
        if (keywords.isEmpty()) return List.of();
        StringBuilder jpql = new StringBuilder("""
                select j.company, j.title, j.firstSeen
                from Job j
                left join UserJob uj on uj.jobId = j.id and uj.userId = :userId
                where j.company is not null
                  and (uj.status is null or (uj.hidden = false and uj.status <> com.jobhunter.model.JobStatus.REJECTED))
                  and (""");
        for (int i = 0; i < keywords.size(); i++) {
            if (i > 0) jpql.append(" or ");
            jpql.append("lower(j.title) like :k").append(i).append(" escape '\\'");
        }
        jpql.append(")");
        TypedQuery<Object[]> query = em.createQuery(jpql.toString(), Object[].class);
        query.setParameter("userId", userId);
        for (int i = 0; i < keywords.size(); i++) {
            query.setParameter("k" + i, "%" + SearchText.escapeLike(keywords.get(i)) + "%");
        }
        List<TitleHit> out = new ArrayList<>();
        for (Object[] o : query.getResultList()) {
            out.add(new TitleHit((String) o[0], (String) o[1], (Instant) o[2]));
        }
        return out;
    }
}
