package com.jobhunter.security.protection;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * A one-time invite link made by the admin (Admin → Users → Invites), valid for 7 days.
 * Only a SHA-256 hash of the link's secret is stored, like a password: somebody who reads the database cannot use an
 * open invite. Invites are kept after use, so the admin sees who joined through which one.
 */
@Entity
@Table(name = "invite")
public class Invite {

    /** What the admin's list shows for an invite. */
    public enum State { OPEN, USED, REVOKED, EXPIRED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** SHA-256 of the secret in the link, as 64 hex characters (see InviteService). */
    @Column(length = 64, nullable = false, unique = true)
    private String tokenHash;

    /** The admin's own note, e.g. "for Priya (college friend)". */
    @Column(length = 200)
    private String note;

    @Column(nullable = false)
    private Long createdByUserId;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant expiresAt;

    private Instant usedAt;
    private Long usedByUserId;
    private Instant revokedAt;

    public State state(Instant now) {
        if (usedAt != null) return State.USED;
        if (revokedAt != null) return State.REVOKED;
        if (!now.isBefore(expiresAt)) return State.EXPIRED;
        return State.OPEN;
    }

    public Long getId() { return id; }
    public void setId(Long v) { this.id = v; }
    public String getTokenHash() { return tokenHash; }
    public void setTokenHash(String v) { this.tokenHash = v; }
    public String getNote() { return note; }
    public void setNote(String v) { this.note = v; }
    public Long getCreatedByUserId() { return createdByUserId; }
    public void setCreatedByUserId(Long v) { this.createdByUserId = v; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant v) { this.createdAt = v; }
    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant v) { this.expiresAt = v; }
    public Instant getUsedAt() { return usedAt; }
    public void setUsedAt(Instant v) { this.usedAt = v; }
    public Long getUsedByUserId() { return usedByUserId; }
    public void setUsedByUserId(Long v) { this.usedByUserId = v; }
    public Instant getRevokedAt() { return revokedAt; }
    public void setRevokedAt(Instant v) { this.revokedAt = v; }
}
