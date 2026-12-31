package com.jobhunter.companies;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * A one-time switch that runs "Check all now" (CompanyDiscovery.startCheckAll) when the app starts, without anybody
 * signing in: useful right after a big import into the import folder on a PC where nobody is at the keyboard.
 * Start the app once with --jobhunter.discovery.check-all-at-start=true; it is off by default, and the admin's
 * "Check all now" button in Admin -> Companies does the same while the app runs.
 */
@Component
public class CheckAllAtStart {

    private static final Logger log = LoggerFactory.getLogger(CheckAllAtStart.class);

    /** After the import folder (ImportFolder.STARTUP_ORDER = 5), so the companies it just imported are checked too. */
    static final int STARTUP_ORDER = 8;

    private final CompanyDiscovery discovery;
    private final boolean switchedOn;

    public CheckAllAtStart(CompanyDiscovery discovery,
                           @Value("${jobhunter.discovery.check-all-at-start:false}") boolean switchedOn) {
        this.discovery = discovery;
        this.switchedOn = switchedOn;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Order(STARTUP_ORDER)
    public void onStartup() {
        if (!switchedOn) return;
        if (!discovery.isSwitchedOn()) {
            log.info("Company discovery: \"Check all now\" at start-up did not start: {}", CompanyDiscovery.SWITCHED_OFF);
            return;
        }
        if (discovery.startCheckAll()) {
            log.info("Company discovery: \"Check all now\" started at start-up (jobhunter.discovery.check-all-at-start)");
        } else {
            log.info("Company discovery: \"Check all now\" at start-up did not start, a check is already running");
        }
    }
}
