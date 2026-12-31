package com.jobhunter.model;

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

/**
 * One step in one user's application timeline: applied, assessment, interview, rejected, offer, viewed or a note.
 * E-mail events belong to the owner of the mailbox they came from; manual ones to the user who added them.
 */
@Entity
@Table(name = "application_event", indexes = {
        @Index(name = "ix_event_job", columnList = "jobId"),
        @Index(name = "ix_event_user", columnList = "userId, occurredAt")
})
public class ApplicationEvent {

    public enum Kind { APPLIED, VIEWED, ASSESSMENT, INTERVIEW, REJECTED, OFFER, NOTE }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The owner. Null only in a database from before multi-user, until the migration gives the rows to the admin. */
    private Long userId;

    private Long jobId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, columnDefinition = "varchar(20)")
    private Kind kind;

    @Column(length = 200)
    private String company;

    @Column(length = 300)
    private String title;

    /** E-mail subject (or your note). */
    @Column(length = 500)
    private String subject;

    @Column(length = 200)
    private String sender;

    /** "email" (found in a mailbox) or "manual" (you added it). */
    @Column(length = 20)
    private String origin;

    @Column(length = 80)
    private String accountLabel;

    @Column(length = 600)
    private String snippet;

    private Instant occurredAt;
    private Instant createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long v) { this.userId = v; }
    public Long getJobId() { return jobId; }
    public void setJobId(Long v) { this.jobId = v; }
    public Kind getKind() { return kind; }
    public void setKind(Kind v) { this.kind = v; }
    public String getCompany() { return company; }
    public void setCompany(String v) { this.company = v; }
    public String getTitle() { return title; }
    public void setTitle(String v) { this.title = v; }
    public String getSubject() { return subject; }
    public void setSubject(String v) { this.subject = v; }
    public String getSender() { return sender; }
    public void setSender(String v) { this.sender = v; }
    public String getOrigin() { return origin; }
    public void setOrigin(String v) { this.origin = v; }
    public String getAccountLabel() { return accountLabel; }
    public void setAccountLabel(String v) { this.accountLabel = v; }
    public String getSnippet() { return snippet; }
    public void setSnippet(String v) { this.snippet = v; }
    public Instant getOccurredAt() { return occurredAt; }
    public void setOccurredAt(Instant v) { this.occurredAt = v; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant v) { this.createdAt = v; }
}
