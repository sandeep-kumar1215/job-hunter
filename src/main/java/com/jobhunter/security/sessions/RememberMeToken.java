package com.jobhunter.security.sessions;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One "Keep me signed in" device: Spring Security's persistent remember-me token (the table persistent_logins).
 * The browser's cookie holds the series (fixed for this device) and the token (new at every use). When a copied
 * cookie is used, the real browser later shows up with the old token: Spring sees the theft and ends every token of
 * the account (see RevocableRememberMe).
 * Added for this app: the account id, its password version when the token was made (a password change ends older
 * tokens) and the device, for Account & security -> Devices.
 */
@Entity
@Table(name = "persistent_logins")
public class RememberMeToken {

    @Id
    @Column(length = 64)
    private String series;

    @Column(nullable = false, length = 64)
    private String username;

    @Column(nullable = false, length = 64)
    private String token;

    @Column(nullable = false)
    private Instant lastUsed;

    @Column(nullable = false)
    private Long userId;

    @Column(nullable = false)
    private int passwordVersion;

    /** "Chrome on Windows". */
    @Column(length = 120)
    private String device;

    @Column(length = 64)
    private String address;

    @Column(nullable = false)
    private Instant createdAt;

    protected RememberMeToken() {}

    public RememberMeToken(String series, String username, String token, Long userId, int passwordVersion,
                           ClientInfo client, Instant now) {
        this.series = series;
        this.username = username;
        this.token = token;
        this.lastUsed = now;
        this.userId = userId;
        this.passwordVersion = passwordVersion;
        this.device = client.device();
        this.address = client.address();
        this.createdAt = now;
    }

    public String getSeries() { return series; }
    public String getUsername() { return username; }
    public String getToken() { return token; }
    public void setToken(String v) { this.token = v; }
    public Instant getLastUsed() { return lastUsed; }
    public void setLastUsed(Instant v) { this.lastUsed = v; }
    public Long getUserId() { return userId; }
    public int getPasswordVersion() { return passwordVersion; }
    public String getDevice() { return device; }
    public String getAddress() { return address; }
    public Instant getCreatedAt() { return createdAt; }
}
