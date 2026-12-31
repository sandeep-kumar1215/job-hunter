package com.jobhunter.security.twostep;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * "Trust this browser for 30 days": a browser that does not have to type the 2-step code after the password.
 * The browser keeps a random token in a cookie; only its SHA-256 hash is stored here, and deleting the row
 * (Account & security -> Devices, "Sign out everywhere", turning 2-step off) ends the trust at once.
 */
@Entity
@Table(name = "trusted_browser")
public class TrustedBrowser {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long userId;

    @Column(nullable = false, length = 64, unique = true)
    private String tokenHash;

    /** "Chrome on Windows", for the Devices list. */
    @Column(length = 120)
    private String device;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant expiresAt;

    protected TrustedBrowser() {}

    public TrustedBrowser(Long userId, String tokenHash, String device, Instant createdAt, Instant expiresAt) {
        this.userId = userId;
        this.tokenHash = tokenHash;
        this.device = device;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public String getTokenHash() { return tokenHash; }
    public String getDevice() { return device; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
}
