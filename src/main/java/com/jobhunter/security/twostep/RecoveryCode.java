package com.jobhunter.security.twostep;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * One of the 10 one-time recovery codes of an account with 2-step verification, for the day the phone is lost.
 * Only a BCrypt hash is stored, like a password: the code itself is shown once, at setup. A used code keeps its row
 * (usedAt set), so the page can say how many are left.
 */
@Entity
@Table(name = "recovery_code", indexes = @Index(name = "ix_recovery_code_user", columnList = "userId"))
public class RecoveryCode {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long userId;

    @Column(nullable = false, length = 100)
    private String codeHash;

    @Column(nullable = false)
    private Instant createdAt;

    /** Null while the code can still be used. */
    private Instant usedAt;

    protected RecoveryCode() {}

    public RecoveryCode(Long userId, String codeHash, Instant createdAt) {
        this.userId = userId;
        this.codeHash = codeHash;
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public String getCodeHash() { return codeHash; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUsedAt() { return usedAt; }
    public void setUsedAt(Instant v) { this.usedAt = v; }
}
