package com.jobhunter.security.protection;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.security.AppUserRepository;

/**
 * Start-up move of the old "disabled" flag to the account status (AppUser.status).
 * Hibernate adds the status column with the default ACTIVE, so an account that the admin had disabled before
 * would look active there. This one plain JPQL update marks those DISABLED (H2 and PostgreSQL run it alike).
 * Safe at every start: afterwards no account is both disabled and ACTIVE, so the next run changes nothing.
 */
@Component
public class AccountStatusMigration {

    private static final Logger log = LoggerFactory.getLogger(AccountStatusMigration.class);

    private final AppUserRepository users;

    public AccountStatusMigration(AppUserRepository users) {
        this.users = users;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void moveDisabledFlagToStatus() {
        int moved = users.markOldDisabledAccounts();
        if (moved > 0) log.info("Account status: {} disabled account(s) are now DISABLED", moved);
    }
}
