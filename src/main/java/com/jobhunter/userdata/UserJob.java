package com.jobhunter.userdata;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import com.jobhunter.model.JobStatus;

/**
 * One user's own state for one job of the shared catalogue: his application stage (status), whether he saved or hid
 * the job, his notes and dates. Saved and hidden are flags of their own, so saving or hiding never changes the stage.
 * The row is created the first time the user changes something, so "no row" simply means NEW, not saved, not hidden.
 */
@Entity
@Table(name = "user_job", indexes = {
        @Index(name = "ux_user_job", columnList = "userId, jobId", unique = true),
        @Index(name = "ix_user_job_status", columnList = "userId, status"),
        @Index(name = "ix_user_job_job", columnList = "jobId")       // housekeeping looks rows up by job
})
public class UserJob {

    /** Longest notes text kept per job. */
    public static final int MAX_NOTES = 4000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long userId;

    @Column(nullable = false)
    private Long jobId;

    /** The application stage: NEW (not applied yet), APPLIED ... REJECTED. Never SAVED or HIDDEN (the flags below). */
    // Plain varchar (no generated CHECK list), so adding a status later never breaks an existing database
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, columnDefinition = "varchar(20)")
    private JobStatus status = JobStatus.NEW;

    /** Bookmarked by the user (his Saved list). */
    // "default false" fills the rows of an existing table when the column is added (H2 and PostgreSQL alike)
    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean saved;

    /** Hidden from the user's job list (his Hidden list). */
    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean hidden;

    @Column(length = MAX_NOTES)
    private String notes;

    private Instant statusChangedAt;

    /** When the user applied (from a confirmation e-mail or when he marked it Applied). */
    private Instant appliedAt;

    protected UserJob() {
        // for JPA
    }

    public UserJob(Long userId, Long jobId) {
        this.userId = userId;
        this.jobId = jobId;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public Long getJobId() { return jobId; }
    public JobStatus getStatus() { return status; }
    public void setStatus(JobStatus v) { this.status = v; }
    public boolean isSaved() { return saved; }
    public void setSaved(boolean v) { this.saved = v; }
    public boolean isHidden() { return hidden; }
    public void setHidden(boolean v) { this.hidden = v; }
    public String getNotes() { return notes; }
    public void setNotes(String v) { this.notes = v; }
    public Instant getStatusChangedAt() { return statusChangedAt; }
    public void setStatusChangedAt(Instant v) { this.statusChangedAt = v; }
    public Instant getAppliedAt() { return appliedAt; }
    public void setAppliedAt(Instant v) { this.appliedAt = v; }
}
