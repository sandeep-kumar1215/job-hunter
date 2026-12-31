package com.jobhunter.model;

/**
 * The stage of one of your applications: NEW (not applied yet), then APPLIED, ASSESSMENT, INTERVIEW, OFFER or REJECTED.
 * Saving and hiding a job are separate yes/no flags (userdata.UserJob), so they never change the stage: an application
 * you save or hide stays an application.
 *
 * SAVED and HIDDEN are left from the time when saving and hiding replaced the stage. They stay so that old data can
 * still be read: old rows (moved to the flags at start-up by userdata.SavedHiddenMigration), the single-user columns
 * of Job, and old requests such as {"status":"SAVED"}. The Jobs page also names its Saved and Hidden lists with them
 * (userdata.JobFilter).
 */
public enum JobStatus {
    NEW, SAVED, APPLIED, ASSESSMENT, INTERVIEW, OFFER, REJECTED, HIDDEN;

    /** Rank of the stage, used when an e-mail moves an application forward (NEW = 0, and SAVED / HIDDEN, no stages, 0). */
    public int stage() {
        return switch (this) {
            case APPLIED -> 1;
            case ASSESSMENT -> 2;
            case INTERVIEW -> 3;
            case OFFER -> 5;
            case REJECTED -> 4;
            default -> 0;
        };
    }

    /** True for SAVED and HIDDEN: the old values that are flags now, not stages. */
    public boolean isFlag() {
        return this == SAVED || this == HIDDEN;
    }
}
