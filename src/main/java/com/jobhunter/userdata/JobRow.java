package com.jobhunter.userdata;

import java.time.Instant;

import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;

/**
 * One line of a user's Jobs page, as the page query returns it: the shared job plus that user's score (match)
 * and own state (stage, saved, hidden, notes). Either may be null: not scored yet means score 0, never changed means
 * NEW, not saved and not hidden.
 */
public record JobRow(Job job, JobMatch match, UserJob state) {

    public int score() {
        return match == null ? 0 : match.getScore();
    }

    public boolean relevant() {
        return match != null && match.isRelevant();
    }

    public String matchedSkills() {
        return match == null ? null : match.getMatchedSkills();
    }

    /** The application stage (NEW = not applied yet). */
    public JobStatus status() {
        return state == null ? JobStatus.NEW : state.getStatus();
    }

    public boolean saved() {
        return state != null && state.isSaved();
    }

    public boolean hidden() {
        return state != null && state.isHidden();
    }

    public String notes() {
        return state == null ? null : state.getNotes();
    }

    public Instant appliedAt() {
        return state == null ? null : state.getAppliedAt();
    }

    public Instant statusChangedAt() {
        return state == null ? null : state.getStatusChangedAt();
    }
}
