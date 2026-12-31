package com.jobhunter.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A feed you added: an RSS/Atom URL. (Kind TELEGRAM rows are from older versions and are no longer read: Telegram's terms forbid automated reading of public channels.) */
@Entity
@Table(name = "feed_source")
public class FeedSource {

    public static final String RSS = "RSS";
    public static final String TELEGRAM = "TELEGRAM";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** RSS (also Atom) or TELEGRAM */
    @Column(nullable = false, length = 20)
    private String kind;

    @Column(length = 120)
    private String name;

    /** Feed URL, or the channel username for Telegram. */
    @Column(nullable = false, length = 1000)
    private String url;

    private boolean enabled = true;
    private Instant lastFetched;
    private Integer lastCount;

    @Column(length = 500)
    private String lastError;

    private Instant createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getKind() { return kind; }
    public void setKind(String v) { this.kind = v; }
    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public String getUrl() { return url; }
    public void setUrl(String v) { this.url = v; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean v) { this.enabled = v; }
    public Instant getLastFetched() { return lastFetched; }
    public void setLastFetched(Instant v) { this.lastFetched = v; }
    public Integer getLastCount() { return lastCount; }
    public void setLastCount(Integer v) { this.lastCount = v; }
    public String getLastError() { return lastError; }
    public void setLastError(String v) { this.lastError = v; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant v) { this.createdAt = v; }
}
