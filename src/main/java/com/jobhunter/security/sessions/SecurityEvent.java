package com.jobhunter.security.sessions;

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
 * One line of the admin's security log: what happened, to which account, who did it, when and from where.
 * The account's username is copied in, so the log stays readable even if names change later.
 */
@Entity
@Table(name = "security_event", indexes = @Index(name = "ix_security_event_time", columnList = "occurredAt"))
public class SecurityEvent {

    static final int MAX_DETAIL_LENGTH = 300;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Instant occurredAt;

    // Plain varchar (no generated CHECK list), like AppUser.role: new kinds of events can be added later
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40, columnDefinition = "varchar(40)")
    private SecurityEventType type;

    /** The account it is about; null for a failed sign-in with an unknown name. */
    private Long userId;

    @Column(length = 40)
    private String username;

    /** Who did it, when that is somebody else (the admin who reset a password); null otherwise. */
    private Long actorId;

    @Column(length = 40)
    private String actorName;

    @Column(length = 64)
    private String address;

    @Column(length = MAX_DETAIL_LENGTH)
    private String detail;

    protected SecurityEvent() {}

    public SecurityEvent(SecurityEventType type, Instant occurredAt) {
        this.type = type;
        this.occurredAt = occurredAt;
    }

    public Long getId() { return id; }
    public Instant getOccurredAt() { return occurredAt; }
    public SecurityEventType getType() { return type; }
    public Long getUserId() { return userId; }
    public void setUserId(Long v) { this.userId = v; }
    public String getUsername() { return username; }
    public void setUsername(String v) { this.username = v; }
    public Long getActorId() { return actorId; }
    public void setActorId(Long v) { this.actorId = v; }
    public String getActorName() { return actorName; }
    public void setActorName(String v) { this.actorName = v; }
    public String getAddress() { return address; }
    public void setAddress(String v) { this.address = v; }
    public String getDetail() { return detail; }
    public void setDetail(String v) { this.detail = v; }
}
