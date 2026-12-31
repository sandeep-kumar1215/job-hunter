package com.jobhunter.security;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One account of the app (the admin or a visitor).
 * Accounts are never deleted, only disabled, so data that points to a user id always stays valid.
 */
@Entity
@Table(name = "app_user")
public class AppUser {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Always lower-case, 3-40 of a-z 0-9 . _ - (checked by AppUserService). */
    @Column(length = 40, nullable = false, unique = true)
    private String username;

    /** BCrypt hash of the password; null for accounts that only sign in with Google. */
    @Column(length = 100)
    private String passwordHash;

    @Column(length = 80, nullable = false)
    private String displayName;

    /** Lower-case; optional, but unique when present. */
    @Column(length = 200, unique = true)
    private String email;

    /**
     * True when the user typed this e-mail in My account. Nobody checked that it is his, so "Continue with Google"
     * never links an account through it (see AppUserService.signInWithGoogle).
     */
    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean emailChangedByHand;

    // Plain varchar (no generated CHECK list), like Job.status
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, columnDefinition = "varchar(20)")
    private UserRole role = UserRole.VISITOR;

    /** Google's permanent id for this person ("sub"); set once he signs in with Google. */
    @Column(length = 64, unique = true)
    private String googleSubject;

    /**
     * PENDING (asked for an account, waits for the admin), ACTIVE or DISABLED: see AccountStatus.
     * The older enabled flag below stays for the existing queries: it is true exactly when the status is ACTIVE,
     * and the two setters keep them together. (AccountStatusMigration moved the old disabled accounts over.)
     */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, columnDefinition = "varchar(20) default 'ACTIVE'")
    private AccountStatus status = AccountStatus.ACTIVE;

    @Column(nullable = false, columnDefinition = "boolean default true")
    private boolean enabled = true;

    /** Set when the admin resets the password: the user must choose his own one first (PasswordChangeFilter). */
    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean mustChangePassword;

    /**
     * Goes up by one at every password change. A login remembers the number it started with, so AccountCheckFilter
     * can end the logins of other devices that began before the change.
     */
    @Column(nullable = false, columnDefinition = "integer default 0")
    private int passwordVersion;

    /** 2-step verification (security/twostep): the authenticator app's secret key, encrypted with util/SecretBox. */
    @Column(length = 200)
    private String totpSecretEnc;

    /** True once a code from the app confirmed the setup: from then on every sign-in asks for a code. */
    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean totpEnabled;

    /** The last 30-second step whose code was accepted, so the same code (or an older one) never works twice. */
    @Column(nullable = false, columnDefinition = "bigint default 0")
    private long totpLastStep;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant lastLoginAt;

    public boolean isAdmin() {
        return role == UserRole.ADMIN;
    }

    /** False for accounts that only sign in with Google (they may set a first password in My account). */
    public boolean hasPassword() {
        return passwordHash != null;
    }

    public Long getId() { return id; }
    public void setId(Long v) { this.id = v; }
    public String getUsername() { return username; }
    public void setUsername(String v) { this.username = v; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String v) { this.passwordHash = v; }
    public String getDisplayName() { return displayName; }
    public void setDisplayName(String v) { this.displayName = v; }
    public String getEmail() { return email; }
    public void setEmail(String v) { this.email = v; }
    public boolean isEmailChangedByHand() { return emailChangedByHand; }
    public void setEmailChangedByHand(boolean v) { this.emailChangedByHand = v; }
    public UserRole getRole() { return role; }
    public void setRole(UserRole v) { this.role = v; }
    public String getGoogleSubject() { return googleSubject; }
    public void setGoogleSubject(String v) { this.googleSubject = v; }
    public AccountStatus getStatus() { return status; }
    /** Also sets enabled: only an ACTIVE account may sign in. */
    public void setStatus(AccountStatus v) { this.status = v; this.enabled = v == AccountStatus.ACTIVE; }
    public boolean isEnabled() { return enabled; }
    /** The admin's enable / disable: the status becomes ACTIVE or DISABLED (enabling a PENDING one approves it). */
    public void setEnabled(boolean v) { setStatus(v ? AccountStatus.ACTIVE : AccountStatus.DISABLED); }
    public boolean mustChangePassword() { return mustChangePassword; }
    public void setMustChangePassword(boolean v) { this.mustChangePassword = v; }
    public int getPasswordVersion() { return passwordVersion; }
    public void setPasswordVersion(int v) { this.passwordVersion = v; }
    public String getTotpSecretEnc() { return totpSecretEnc; }
    public void setTotpSecretEnc(String v) { this.totpSecretEnc = v; }
    public boolean isTotpEnabled() { return totpEnabled; }
    public void setTotpEnabled(boolean v) { this.totpEnabled = v; }
    public long getTotpLastStep() { return totpLastStep; }
    public void setTotpLastStep(long v) { this.totpLastStep = v; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant v) { this.createdAt = v; }
    public Instant getLastLoginAt() { return lastLoginAt; }
    public void setLastLoginAt(Instant v) { this.lastLoginAt = v; }
}
