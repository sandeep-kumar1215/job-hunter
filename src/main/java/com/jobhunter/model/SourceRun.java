package com.jobhunter.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/** One run of one source: how many jobs it fetched, matched and added. */
@Entity
// Every refresh adds a row per source; the status sidebar asks for each source's last run (newest startedAt first)
@Table(name = "source_run", indexes = @Index(name = "ix_source_run_source", columnList = "source, startedAt"))
public class SourceRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 60)
    private String source;

    private Instant startedAt;
    private Instant finishedAt;
    private int fetched;
    private int matched;
    private int added;

    /** ok, skipped (not configured) or error */
    @Column(length = 20)
    private String outcome;

    @Column(length = 1000)
    private String message;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getSource() { return source; }
    public void setSource(String v) { this.source = v; }
    public Instant getStartedAt() { return startedAt; }
    public void setStartedAt(Instant v) { this.startedAt = v; }
    public Instant getFinishedAt() { return finishedAt; }
    public void setFinishedAt(Instant v) { this.finishedAt = v; }
    public int getFetched() { return fetched; }
    public void setFetched(int v) { this.fetched = v; }
    public int getMatched() { return matched; }
    public void setMatched(int v) { this.matched = v; }
    public int getAdded() { return added; }
    public void setAdded(int v) { this.added = v; }
    public String getOutcome() { return outcome; }
    public void setOutcome(String v) { this.outcome = v; }
    public String getMessage() { return message; }
    public void setMessage(String v) { this.message = v; }
}
