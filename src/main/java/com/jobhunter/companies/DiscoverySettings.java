package com.jobhunter.companies;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.service.SettingsStore;

/**
 * The admin's setting of the company discovery (Admin → Companies → Finding the companies' job systems): how many
 * careers pages every refresh checks. Saved as an AppSetting row; until the admin saves it, DEFAULT_PER_RUN applies.
 * With the polite pause after each request, 100 pages take a few minutes of each refresh; "Check all now" checks every
 * waiting company at once instead (CompanyDiscovery.startCheckAll).
 */
@Service
public class DiscoverySettings {

    /** Careers pages each refresh checks until the admin chooses another number. */
    public static final int DEFAULT_PER_RUN = 100;
    /** Fewer would leave a list of 1,000 companies waiting for weeks. */
    public static final int MIN_PER_RUN = 10;
    /** More would make every refresh last too long (one request per company, with the polite pause after each). */
    public static final int MAX_PER_RUN = 500;

    static final String PER_RUN = "discovery.per-run";

    private final SettingsStore settings;

    public DiscoverySettings(SettingsStore settings) {
        this.settings = settings;
    }

    /** Careers pages to check per refresh, kept within the form's limits (also for a value edited in the database). */
    public int perRun() {
        int stored;
        try {
            stored = settings.get(PER_RUN).map(Integer::parseInt).orElse(DEFAULT_PER_RUN);
        } catch (NumberFormatException e) {
            stored = DEFAULT_PER_RUN;      // edited by hand in the database: the default is safer than an error
        }
        return Math.max(MIN_PER_RUN, Math.min(MAX_PER_RUN, stored));
    }

    /** Saves a new number; the next refresh uses it. */
    @Transactional
    public void changePerRun(Integer perRun) {
        if (perRun == null || perRun < MIN_PER_RUN || perRun > MAX_PER_RUN) {
            throw new IllegalArgumentException("Careers pages to check per run must be between " + MIN_PER_RUN + " and "
                    + MAX_PER_RUN);
        }
        settings.set(PER_RUN, String.valueOf(perRun));
    }
}
