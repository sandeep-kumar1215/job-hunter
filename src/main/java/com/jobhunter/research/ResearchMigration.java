package com.jobhunter.research;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.security.FirstAdminCreatedEvent;

/**
 * One-time move of the Company-list statuses from before users existed to the first admin.
 * Before, each ResearchRow held the one status of the app (myStatus); a status set in the app had statusChangedAt.
 * Those become the admin's ResearchStatus rows. The others were the workbook's own values, which the admin still
 * sees through ResearchRow.sheetStatus, so they need no copy. Safe to run twice: an existing status is never copied again.
 */
@Component
public class ResearchMigration {

    private static final Logger log = LoggerFactory.getLogger(ResearchMigration.class);

    private final ResearchRowRepository rows;
    private final ResearchStatusRepository statuses;

    public ResearchMigration(ResearchRowRepository rows, ResearchStatusRepository statuses) {
        this.rows = rows;
        this.statuses = statuses;
    }

    /** Runs inside the setup's transaction: when it fails, the admin is not created either and setup can be retried. */
    @EventListener
    @Transactional
    public void onFirstAdminCreated(FirstAdminCreatedEvent event) {
        Long adminId = event.adminId();
        int moved = 0;
        for (ResearchRow row : rows.findByStatusChangedAtIsNotNull()) {
            if (row.getMyStatus() == null || statuses.existsByUserIdAndRowId(adminId, row.getId())) continue;
            statuses.save(new ResearchStatus(adminId, row.getId(), row.getMyStatus(), row.getStatusChangedAt()));
            moved++;
        }
        log.info("Company lists: {} status(es) set in the app now belong to the admin", moved);
    }
}
