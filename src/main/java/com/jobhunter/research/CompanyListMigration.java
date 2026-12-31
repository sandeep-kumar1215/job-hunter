package com.jobhunter.research;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.service.SettingsStore;

/**
 * One-time move from the two fixed lists (ResearchList SALESFORCE and SDE) to company lists the admin manages
 * (CompanyList). The first time it runs it creates the two lists, with the words that told a Salesforce job before as
 * their keywords, and gives every existing row its list; the row ids stay the same, so every user's "My status"
 * (ResearchStatus, by row id) stays too. Safe to run any number of times: it only touches rows without a list, and a
 * default list the admin deleted later is not created again (unless rows from before still need it).
 * Runs at start-up before the workbook import (ResearchService.onStartup, order 5).
 */
@Component
public class CompanyListMigration {

    private static final Logger log = LoggerFactory.getLogger(CompanyListMigration.class);
    /** Set once the two default lists were created: after that a deleted default list stays deleted. */
    static final String DONE = "companyLists.created";
    static final String CREATED_BY = "Job Hunter";

    private final CompanyListRepository lists;
    private final ResearchRowRepository rows;
    private final ResearchTextRepository texts;
    private final SettingsStore settings;
    private final TransactionTemplate tx;

    public CompanyListMigration(CompanyListRepository lists, ResearchRowRepository rows, ResearchTextRepository texts,
                                SettingsStore settings, PlatformTransactionManager tm) {
        this.lists = lists;
        this.rows = rows;
        this.texts = texts;
        this.settings = settings;
        this.tx = new TransactionTemplate(tm);
    }

    @EventListener(ApplicationReadyEvent.class)
    @Order(4)
    public void onStartup() {
        try {
            int moved = migrate();
            if (moved > 0) log.info("Company lists: {} companies now belong to a list", moved);
        } catch (RuntimeException e) {
            // never stops the app: the next start tries again
            log.warn("Could not move the company lists to the managed lists: {}", e.toString());
        }
    }

    /** @return how many rows got their list now */
    public int migrate() {
        Integer moved = tx.execute(status -> {
            boolean firstRun = settings.get(DONE).isEmpty();
            int count = 0;
            for (ResearchList sheet : ResearchList.WORKBOOK_SHEETS) {
                count += adoptRows(sheet, firstRun);
            }
            if (firstRun) settings.set(DONE, Instant.now().toString());
            return count;
        });
        return moved == null ? 0 : moved;
    }

    private int adoptRows(ResearchList sheet, boolean firstRun) {
        List<ResearchRow> orphans = rows.findByListAndListIdIsNull(sheet);
        Optional<CompanyList> found = lists.findFirstByWorkbookSheetOrderByIdAsc(sheet);
        if (found.isEmpty() && !firstRun && orphans.isEmpty()) return 0;       // the admin deleted it: it stays deleted
        CompanyList list = found.orElseGet(() -> lists.save(CompanyList.forWorkbookSheet(sheet, nextSortOrder(), CREATED_BY)));
        if (list.getColumns() == null) {
            // the columns of the last import were kept as a text of their own before
            texts.findById("columns:" + sheet).ifPresent(t -> {
                list.setColumns(t.getBody());
                lists.save(list);
            });
        }
        for (ResearchRow row : orphans) row.setListId(list.getId());
        rows.saveAll(orphans);
        return orphans.size();
    }

    private int nextSortOrder() {
        int next = 0;
        for (CompanyList l : lists.findAll()) next = Math.max(next, l.getSortOrder() + 1);
        return next;
    }
}
