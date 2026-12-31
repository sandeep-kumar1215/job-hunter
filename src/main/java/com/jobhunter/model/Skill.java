package com.jobhunter.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * One skill of one user. Drives that user's matching (points), strong job titles (core) and searches (searchable).
 * Every user has his own list; the same skill name may appear once per user.
 */
@Entity
@Table(name = "skill", indexes = @Index(name = "ux_skill_user_key", columnList = "userId, keyName", unique = true))
public class Skill {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The owner. Null only in a database from before multi-user, until the migration gives the rows to the admin. */
    private Long userId;

    /** As you typed it, e.g. "Spring Boot". */
    @Column(nullable = false, length = 80)
    private String name;

    /** Normalised form used for matching, e.g. "spring boot". */
    @Column(nullable = false, length = 80)
    private String keyName;

    /** Points added to a job's score when the skill appears (1-25). */
    private int weight = 8;

    /** A core skill also counts as a strong job-title word ("Java Developer", "Salesforce Engineer"). */
    private boolean core;

    /** Used to build search terms for sources that need one ("Java developer"). */
    private boolean searchable;

    /** Other spellings, comma separated, e.g. "springboot, spring-boot". */
    @Column(length = 300)
    private String aliases;

    private Instant createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long v) { this.userId = v; }
    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public String getKeyName() { return keyName; }
    public void setKeyName(String v) { this.keyName = v; }
    public int getWeight() { return weight; }
    public void setWeight(int v) { this.weight = v; }
    public boolean isCore() { return core; }
    public void setCore(boolean v) { this.core = v; }
    public boolean isSearchable() { return searchable; }
    public void setSearchable(boolean v) { this.searchable = v; }
    public String getAliases() { return aliases; }
    public void setAliases(String v) { this.aliases = v; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant v) { this.createdAt = v; }
}
