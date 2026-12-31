package com.jobhunter.userdata;

import com.jobhunter.model.JobStatus;

/**
 * What a user changes on one of his jobs (PATCH /api/jobs/{id}, then UserJobService.update); null = leave it as it is.
 * Saving and hiding are flags of their own, so neither ever changes the application stage.
 *
 * @param stage  the new application stage (NEW = not applied yet, APPLIED ... REJECTED), or null
 * @param saved  true = save the job (bookmark), false = unsave it, or null
 * @param hidden true = hide it from the job list, false = show it again, or null
 * @param notes  the new notes, or null
 */
public record JobChange(JobStatus stage, Boolean saved, Boolean hidden, String notes) {

    public JobChange {
        if (stage != null && stage.isFlag()) throw new IllegalArgumentException(stage + " is not an application stage");
    }

    /**
     * The change a request asks for. Before saving and hiding became flags, the dashboard sent them as a status:
     * {"status":"SAVED"} and {"status":"HIDDEN"} still work, and set their flag without touching the stage.
     */
    public static JobChange of(JobStatus status, Boolean saved, Boolean hidden, String notes) {
        if (status == JobStatus.SAVED) return new JobChange(null, true, hidden, notes);
        if (status == JobStatus.HIDDEN) return new JobChange(null, saved, true, notes);
        return new JobChange(status, saved, hidden, notes);
    }
}
