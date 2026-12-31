package com.jobhunter.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/** Remembers which e-mails were already handled, so each one is processed once. */
@Entity
@Table(name = "processed_email", indexes = @Index(name = "ix_processed_key", columnList = "accountId, messageKey", unique = true))
public class ProcessedEmail {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long accountId;

    @Column(nullable = false, length = 300)
    private String messageKey;

    /** alert, status or other */
    @Column(length = 20)
    private String kind;

    private Instant processedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getAccountId() { return accountId; }
    public void setAccountId(Long v) { this.accountId = v; }
    public String getMessageKey() { return messageKey; }
    public void setMessageKey(String v) { this.messageKey = v; }
    public String getKind() { return kind; }
    public void setKind(String v) { this.kind = v; }
    public Instant getProcessedAt() { return processedAt; }
    public void setProcessedAt(Instant v) { this.processedAt = v; }
}
