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

/** One sign-in attempt of an account: when, from where, with which browser, and how it ended (SignInHistory). */
@Entity
@Table(name = "sign_in_event", indexes = @Index(name = "ix_sign_in_event_user", columnList = "userId"))
public class SignInEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long userId;

    @Column(nullable = false)
    private Instant occurredAt;

    // Plain varchar (no generated CHECK list), like AppUser.role: new results can be added later
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30, columnDefinition = "varchar(30)")
    private SignInResult result;

    @Column(length = 64)
    private String address;

    @Column(length = 120)
    private String device;

    protected SignInEvent() {}

    public SignInEvent(Long userId, SignInResult result, ClientInfo client, Instant occurredAt) {
        this.userId = userId;
        this.result = result;
        this.address = client.address();
        this.device = client.device();
        this.occurredAt = occurredAt;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public Instant getOccurredAt() { return occurredAt; }
    public SignInResult getResult() { return result; }
    public String getAddress() { return address; }
    public String getDevice() { return device; }
}
