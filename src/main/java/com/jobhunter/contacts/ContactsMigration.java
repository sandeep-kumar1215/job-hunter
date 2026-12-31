package com.jobhunter.contacts;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.security.FirstAdminCreatedEvent;

/**
 * One-time move of the contacts from before users existed to the first admin.
 * Contacts captured from posts and e-mails become SUGGESTED (the admin decides which join the HR directory);
 * contacts typed by hand stay PRIVATE. Safe to run twice: only contacts without an owner are changed.
 */
@Component
public class ContactsMigration {

    private static final Logger log = LoggerFactory.getLogger(ContactsMigration.class);
    private static final List<String> CAPTURED_SOURCES = List.of(Contact.SOURCE_POST, Contact.SOURCE_EMAIL);

    private final ContactRepository contacts;

    public ContactsMigration(ContactRepository contacts) {
        this.contacts = contacts;
    }

    /** Runs inside the setup's transaction: when it fails, the admin is not created either and setup can be retried. */
    @EventListener
    @Transactional
    public void onFirstAdminCreated(FirstAdminCreatedEvent event) {
        Long adminId = event.adminId();
        int captured = contacts.adoptOwnerless(adminId, ContactVisibility.SUGGESTED, CAPTURED_SOURCES);
        int typed = contacts.adoptAllOwnerless(adminId, ContactVisibility.PRIVATE);
        log.info("Contacts: {} captured contact(s) wait for approval for the HR directory, {} typed contact(s) stay private; "
                + "all now belong to the admin", captured, typed);
    }
}
