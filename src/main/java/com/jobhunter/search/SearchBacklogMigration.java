package com.jobhunter.search;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Lets a database made by an earlier version store the backlog status FAILED. That version created search_backlog
 * with a check that allowed only WAITING, FETCHED and IGNORED (Hibernate adds such a list to an enum column without a
 * column definition; PostgreSQL names it search_backlog_status_check). The column is plain varchar(20) now, so a new
 * database gets no list; this removes the old one. Plain SQL that H2 and PostgreSQL both understand; it does nothing
 * when the check is not there.
 */
@Component
class SearchBacklogMigration {

    @PersistenceContext
    private EntityManager em;

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void dropOldStatusCheck() {
        em.createNativeQuery("alter table search_backlog drop constraint if exists search_backlog_status_check")
                .executeUpdate();
    }
}
