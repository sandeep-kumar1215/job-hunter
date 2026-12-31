package com.jobhunter.userdata;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Start-up move of the old SAVED and HIDDEN statuses to the saved and hidden flags of UserJob.
 * Before, saving or hiding a job replaced its status, so "Save" on an applied job wiped the application. Now the
 * status is the application stage only: a row that says SAVED becomes saved = true with the stage NEW, one that says
 * HIDDEN becomes hidden = true with the stage NEW; notes and dates stay as they are.
 *
 * Hibernate adds the two columns before this runs ("boolean default false" fills the existing rows). The two updates
 * are plain JPQL, so H2 and PostgreSQL run them alike. Safe at every start: once moved, no row says SAVED or HIDDEN,
 * so the next run changes nothing.
 */
@Component
public class SavedHiddenMigration {

    private static final Logger log = LoggerFactory.getLogger(SavedHiddenMigration.class);

    private final UserJobRepository userJobs;

    public SavedHiddenMigration(UserJobRepository userJobs) {
        this.userJobs = userJobs;
    }

    /**
     * Runs right after the company files are loaded and before the refresh and the housekeeping (docs/HOW-IT-WORKS.md,
     * start-up order), so they never see an old status.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Order(1)
    @Transactional
    public void moveOldStatusesToFlags() {
        long wereApplications = userJobs.countOldStatusesWithAppliedDate();
        int saved = userJobs.moveOldSavedStatusToFlag();
        int hidden = userJobs.moveOldHiddenStatusToFlag();
        if (saved + hidden == 0) return;
        log.info("Saved and hidden are flags now: {} saved and {} hidden job(s) moved, their stage is NEW", saved, hidden);
        if (wereApplications > 0) {
            log.info("Applied date on {} of them: they were applications until the old Save or Hide replaced the stage. "
                    + "Their timeline is kept; mark them Applied again from the Saved or Hidden list.", wereApplications);
        }
    }
}
