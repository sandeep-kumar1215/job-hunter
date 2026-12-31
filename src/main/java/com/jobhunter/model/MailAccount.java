package com.jobhunter.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * A mailbox the app reads (read-only) for job alerts and application e-mails. Mailboxes are managed by the admin;
 * the application e-mails found in one update its owner's applications.
 */
@Entity
@Table(name = "mail_account")
public class MailAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Whose applications its status e-mails update. Null (a mailbox from before multi-user) means the admin. */
    private Long ownerUserId;

    @Column(length = 80)
    private String label;

    /** gmail, yahoo, zoho, icloud, outlook, custom */
    @Column(length = 20)
    private String provider;

    @Column(nullable = false, length = 120)
    private String host;

    private int port = 993;

    @Column(nullable = false, length = 200)
    private String username;

    /** App password, encrypted by SecretBox with the key in your private folder (never sent back to the browser). */
    @Column(length = 500)
    private String passwordEnc;

    /** Folders to read, comma separated (default INBOX). */
    @Column(length = 200)
    private String folders = "INBOX";

    /** How far back the first check looks. */
    private int firstSyncDays = 30;

    private boolean enabled = true;
    private boolean trackApplications = true;
    private boolean readAlerts = true;

    private Instant lastChecked;
    private Integer lastMessages;
    private Integer lastAlertJobs;
    private Integer lastStatusEvents;

    @Column(length = 500)
    private String lastError;

    private Instant createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getOwnerUserId() { return ownerUserId; }
    public void setOwnerUserId(Long v) { this.ownerUserId = v; }
    public String getLabel() { return label; }
    public void setLabel(String v) { this.label = v; }
    public String getProvider() { return provider; }
    public void setProvider(String v) { this.provider = v; }
    public String getHost() { return host; }
    public void setHost(String v) { this.host = v; }
    public int getPort() { return port; }
    public void setPort(int v) { this.port = v; }
    public String getUsername() { return username; }
    public void setUsername(String v) { this.username = v; }
    public String getPasswordEnc() { return passwordEnc; }
    public void setPasswordEnc(String v) { this.passwordEnc = v; }
    public String getFolders() { return folders; }
    public void setFolders(String v) { this.folders = v; }
    public int getFirstSyncDays() { return firstSyncDays; }
    public void setFirstSyncDays(int v) { this.firstSyncDays = v; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean v) { this.enabled = v; }
    public boolean isTrackApplications() { return trackApplications; }
    public void setTrackApplications(boolean v) { this.trackApplications = v; }
    public boolean isReadAlerts() { return readAlerts; }
    public void setReadAlerts(boolean v) { this.readAlerts = v; }
    public Instant getLastChecked() { return lastChecked; }
    public void setLastChecked(Instant v) { this.lastChecked = v; }
    public Integer getLastMessages() { return lastMessages; }
    public void setLastMessages(Integer v) { this.lastMessages = v; }
    public Integer getLastAlertJobs() { return lastAlertJobs; }
    public void setLastAlertJobs(Integer v) { this.lastAlertJobs = v; }
    public Integer getLastStatusEvents() { return lastStatusEvents; }
    public void setLastStatusEvents(Integer v) { this.lastStatusEvents = v; }
    public String getLastError() { return lastError; }
    public void setLastError(String v) { this.lastError = v; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant v) { this.createdAt = v; }
}
