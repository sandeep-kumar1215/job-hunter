package com.jobhunter.research;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * One user's "My status" for one company of the Company lists ("Applied", "Referral asked", ...).
 * The lists themselves (ResearchRow) are shared by everybody; each user keeps his own statuses here.
 * No row = the user never set one ("Not checked", or for the admin the value in his workbook).
 */
@Entity
@Table(name = "research_status", indexes = {
        @Index(name = "ux_research_status", columnList = "userId, rowId", unique = true)
})
public class ResearchStatus {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long userId;

    /** The ResearchRow this status is for. */
    @Column(nullable = false)
    private Long rowId;

    /** One of ResearchService.STATUSES, or a value of the user's own (at most 60 characters). */
    @Column(nullable = false, length = 60)
    private String status;

    private Instant changedAt;

    public ResearchStatus() {}

    public ResearchStatus(Long userId, Long rowId, String status, Instant changedAt) {
        this.userId = userId;
        this.rowId = rowId;
        this.status = status;
        this.changedAt = changedAt;
    }

    public Long getId() { return id; }
    public void setId(Long v) { this.id = v; }
    public Long getUserId() { return userId; }
    public void setUserId(Long v) { this.userId = v; }
    public Long getRowId() { return rowId; }
    public void setRowId(Long v) { this.rowId = v; }
    public String getStatus() { return status; }
    public void setStatus(String v) { this.status = v; }
    public Instant getChangedAt() { return changedAt; }
    public void setChangedAt(Instant v) { this.changedAt = v; }
}
