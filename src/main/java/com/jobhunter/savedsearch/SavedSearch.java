package com.jobhunter.savedsearch;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * A search a job seeker saved on the Jobs page, so that new openings for it are never missed: the filters exactly as
 * the Jobs page's address has them (q, where, exp, type, loc, company), and when he last looked at its jobs. The Home
 * page and the menu then show how many open jobs arrived since (SavedSearchService.newCount).
 * A blank filter is stored as null and means "any", as a missing parameter does in the address.
 * New table and every new column nullable or with a default: ddl-auto "update" adds them to an existing database.
 */
@Entity
@Table(name = "saved_search", indexes = @Index(name = "ix_saved_search_user", columnList = "userId"))
public class SavedSearch {

    public static final int MAX_NAME = 60;
    /** The search box's own limit (search.SearchText.MAX_QUERY_LENGTH). */
    public static final int MAX_TEXT = 100;
    /** The company names, one per line: at most userdata.JobFilter.MAX_COMPANIES names of MAX_TEXT characters. */
    public static final int MAX_COMPANIES_TEXT = 2100;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long userId;

    @Column(nullable = false, length = MAX_NAME)
    private String name;

    /** The search box (?q=). */
    @Column(length = MAX_TEXT)
    private String q;

    /** The Where switch (?where=): remote, international, all or a region's key; null = India, the default. */
    @Column(length = 40)
    private String place;

    /** The Experience filter (?exp=): intern, 0-1, 1-3, 3-5, 5-7; null = any. */
    @Column(length = 10)
    private String exp;

    /** The Job type filter (?type=): internship, full_time, contract, part_time; null = any. */
    @Column(length = 20)
    private String jobType;

    /** The Location filter (?loc=): a city, as chosen or typed. */
    @Column(length = MAX_TEXT)
    private String location;

    /** The Company filter (?company=, may repeat): one name per line. */
    @Column(length = MAX_COMPANIES_TEXT)
    private String companies;

    @Column(nullable = false)
    private Instant createdAt;

    /** When the user last opened its jobs ("seen"); null = never, then createdAt counts. */
    private Instant lastSeenAt;

    /** Wants e-mail / Telegram messages for it, once those exist (stored only: nothing is sent yet). */
    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean notify;

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long v) { this.userId = v; }
    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public String getQ() { return q; }
    public void setQ(String v) { this.q = v; }
    public String getPlace() { return place; }
    public void setPlace(String v) { this.place = v; }
    public String getExp() { return exp; }
    public void setExp(String v) { this.exp = v; }
    public String getJobType() { return jobType; }
    public void setJobType(String v) { this.jobType = v; }
    public String getLocation() { return location; }
    public void setLocation(String v) { this.location = v; }
    public String getCompanies() { return companies; }
    public void setCompanies(String v) { this.companies = v; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant v) { this.createdAt = v; }
    public Instant getLastSeenAt() { return lastSeenAt; }
    public void setLastSeenAt(Instant v) { this.lastSeenAt = v; }
    public boolean isNotify() { return notify; }
    public void setNotify(boolean v) { this.notify = v; }

    /** Since when its jobs count as new: the last look, or the moment it was saved. */
    public Instant newSince() {
        return lastSeenAt != null ? lastSeenAt : createdAt;
    }
}
