package com.jobhunter.contacts;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Database access for contacts. Every query about "my contacts" takes the owner's user id, so one user can never
 * read or change another user's contacts by accident. The HR directory queries read PUBLIC contacts only.
 */
public interface ContactRepository extends JpaRepository<Contact, Long> {

    // ------------------------------------------------------------------ one user's own contacts

    /** One of the owner's contacts; another user's contact id finds nothing (the API answers 404). */
    Optional<Contact> findByIdAndOwnerUserId(Long id, Long ownerUserId);

    List<Contact> findByOwnerUserId(Long ownerUserId);

    /** The owner's contacts with this e-mail / phone, oldest first (a shared mailbox or switchboard can belong to several people). */
    List<Contact> findByOwnerUserIdAndEmailIgnoreCaseOrderByIdAsc(Long ownerUserId, String email);

    List<Contact> findByOwnerUserIdAndPhoneOrderByIdAsc(Long ownerUserId, String phone);

    Optional<Contact> findFirstByOwnerUserIdAndLinkedinUrl(Long ownerUserId, String linkedinUrl);

    /** One company name per company (companyKey) among the owner's contacts, for the company filter of the Contacts tab. */
    @Query("""
            select min(c.company) from Contact c
            where c.ownerUserId = :owner and c.companyKey is not null and c.company is not null
            group by c.companyKey
            """)
    List<String> companyNames(@Param("owner") Long ownerUserId);

    /** [jobId, number of the owner's contacts] for the given jobs (one query for a whole page of jobs). */
    @Query("select c.jobId, count(c) from Contact c where c.ownerUserId = :owner and c.jobId in :ids group by c.jobId")
    List<Object[]> countByJobIds(@Param("owner") Long ownerUserId, @Param("ids") Collection<Long> ids);

    /** The owner's contacts whose follow-up date has come (today or earlier) and that are not done or dropped. */
    @Query("""
            select count(c) from Contact c
            where c.ownerUserId = :owner
              and c.nextFollowUp is not null and c.nextFollowUp <= :today
              and (c.status is null or c.status not in ('Referred', 'Not useful'))
            """)
    long countDue(@Param("owner") Long ownerUserId, @Param("today") LocalDate today);

    /** The owner's contact list: every filter that is null (due = false) is ignored. q and digits are lower-case LIKE patterns. */
    @Query("""
            select c from Contact c
            where c.ownerUserId = :owner
              and (:jobId is null or c.jobId = :jobId)
              and (:companyKey is null or c.companyKey = :companyKey)
              and (:status is null or c.status = :status)
              and (:due = false or (c.nextFollowUp is not null and c.nextFollowUp <= :today
                                    and (c.status is null or c.status not in ('Referred', 'Not useful'))))
              and (:q is null
                   or lower(c.name) like :q escape '\\' or lower(c.role) like :q escape '\\'
                   or lower(c.company) like :q escape '\\' or lower(c.email) like :q escape '\\'
                   or lower(c.phone) like :q escape '\\' or lower(c.notes) like :q escape '\\'
                   or (:digits is not null and c.phone like :digits))
            """)
    List<Contact> search(@Param("owner") Long ownerUserId, @Param("q") String q, @Param("digits") String digits,
                         @Param("companyKey") String companyKey, @Param("jobId") Long jobId, @Param("status") String status,
                         @Param("due") boolean due, @Param("today") LocalDate today);

    /** [jobId, status] of the user's own job statuses (UserJob) for these jobs; a job without a row is NEW. */
    @Query("select uj.jobId, uj.status from UserJob uj where uj.userId = :userId and uj.jobId in :ids")
    List<Object[]> jobStatuses(@Param("userId") Long userId, @Param("ids") Collection<Long> ids);

    // ------------------------------------------------------------------ the HR directory and the admin's approval list

    Optional<Contact> findByIdAndVisibility(Long id, ContactVisibility visibility);

    /** Contacts with this visibility, the most recently changed first (the admin's list of suggestions). */
    Page<Contact> findByVisibilityOrderByUpdatedAtDescIdDesc(ContactVisibility visibility, Pageable page);

    /** PUBLIC contacts matching the filters (null = any), by company and name. q is a lower-case LIKE pattern. */
    @Query(value = """
            select c from Contact c
            where c.visibility = com.jobhunter.contacts.ContactVisibility.PUBLIC
              and (:companyKey is null or c.companyKey = :companyKey)
              and (:q is null
                   or lower(c.name) like :q escape '\\' or lower(c.role) like :q escape '\\'
                   or lower(c.company) like :q escape '\\' or lower(c.email) like :q escape '\\')
            order by lower(c.company) nulls last, lower(c.name) nulls last, c.id
            """,
            countQuery = """
            select count(c) from Contact c
            where c.visibility = com.jobhunter.contacts.ContactVisibility.PUBLIC
              and (:companyKey is null or c.companyKey = :companyKey)
              and (:q is null
                   or lower(c.name) like :q escape '\\' or lower(c.role) like :q escape '\\'
                   or lower(c.company) like :q escape '\\' or lower(c.email) like :q escape '\\')
            """)
    Page<Contact> directory(@Param("q") String q, @Param("companyKey") String companyKey, Pageable page);

    /** One company name per company among the PUBLIC contacts (the directory's company filter). */
    @Query("""
            select min(c.company) from Contact c
            where c.visibility = com.jobhunter.contacts.ContactVisibility.PUBLIC
              and c.companyKey is not null and c.company is not null
            group by c.companyKey
            """)
    List<String> directoryCompanyNames();

    // ------------------------------------------------------------------ the admin's review of many suggestions (SuggestionReview)

    /**
     * [companyKey, company name in lower case] of every company with contacts of this visibility from this source,
     * A to Z, one page at a time. q: a lower-case LIKE pattern for the company's name, or null for any.
     */
    @Query(value = """
            select c.companyKey as companyKey, min(lower(c.company)) as sortName from Contact c
            where c.visibility = :visibility and c.source = :source and c.companyKey is not null
              and (:q is null or lower(c.company) like :q escape '\\')
            group by c.companyKey
            order by sortName, c.companyKey
            """,
            countQuery = """
            select count(distinct c.companyKey) from Contact c
            where c.visibility = :visibility and c.source = :source and c.companyKey is not null
              and (:q is null or lower(c.company) like :q escape '\\')
            """)
    Page<Object[]> waitingCompanies(@Param("visibility") ContactVisibility visibility, @Param("source") String source,
                                    @Param("q") String q, Pageable page);

    /** The contacts of these companies with this visibility from this source (one query for a page of companies). */
    List<Contact> findByVisibilityAndSourceAndCompanyKeyInOrderByIdAsc(ContactVisibility visibility, String source,
                                                                      Collection<String> companyKeys);

    List<Contact> findByVisibilityAndSourceAndCompanyKeyOrderByIdAsc(ContactVisibility visibility, String source,
                                                                    String companyKey);

    long countByVisibilityAndSource(ContactVisibility visibility, String source);

    // ------------------------------------------------------------------ one-time migration (ContactsMigration)

    /** Gives every contact without an owner whose source is one of these to the owner, with this visibility. */
    @Modifying
    @Query("""
            update Contact c set c.ownerUserId = :owner, c.visibility = :visibility
            where c.ownerUserId is null and c.source in :sources
            """)
    int adoptOwnerless(@Param("owner") Long ownerUserId, @Param("visibility") ContactVisibility visibility,
                       @Param("sources") Collection<String> sources);

    /** Gives every remaining contact without an owner to the owner, with this visibility. */
    @Modifying
    @Query("update Contact c set c.ownerUserId = :owner, c.visibility = :visibility where c.ownerUserId is null")
    int adoptAllOwnerless(@Param("owner") Long ownerUserId, @Param("visibility") ContactVisibility visibility);
}
