package com.jobhunter.model;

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
 * A company whose own careers feed the app reads (seeded from data/companies-seed.json), or one from a companies
 * workbook the admin imported (companies/CompanyImportService): such a company is a careers link until the company
 * discovery finds a job system the app reads (companies/CompanyDiscovery). The columns added for the workbook are all
 * nullable, so the database adds them to an existing table without trouble.
 */
@Entity
@Table(name = "company", indexes = @Index(name = "ix_company_name", columnList = "name", unique = true))
public class Company {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 200)
    private String name;

    /** greenhouse, lever, ashby, workday, smartrecruiters, oracle, eightfold, amazon, workable, recruitee, ... or none */
    @Column(length = 40)
    private String atsType;

    /** JSON object with the feed parameters, e.g. {"token":"meesho"} or {"tenant":"visa","dc":"wd5","site":"Visa"}. */
    @Column(length = 1000)
    private String atsParams;

    @Column(length = 1000)
    private String careersUrl;

    /** Which research list it came from: salesforce, sde or both. */
    @Column(length = 60)
    private String lists;

    private Double sdeMinLpa;
    private Double sdeMaxLpa;

    @Column(length = 20)
    private String javaFit;

    @Column(length = 80)
    private String category;

    private boolean enabled = true;
    private Instant lastFetched;
    private Integer lastCount;
    /**
     * The job count of the successful read before lastCount last changed (null until it changed once). The daily
     * self-test (health.SelfTestService) compares the two: a reader that gave jobs before and now gives 0 may be
     * broken (the company changed its careers site), and that must be seen before job seekers miss its jobs.
     */
    private Integer previousCount;

    @Column(length = 500)
    private String lastError;

    /** Its LinkedIn page, {@code https://www.linkedin.com/company/<name>/} (from a companies workbook). */
    @Column(length = 300)
    private String linkedinUrl;

    /** LinkedIn's name for its industry, e.g. "IT Services and IT Consulting" (from a companies workbook). */
    @Column(length = 120)
    private String industry;

    /** The list of the companies workbook it came from, e.g. "Directory". */
    @Column(length = 120)
    private String listSource;

    /** The search for its job system (companies/CompanyDiscovery); null = not checked yet. */
    // Plain varchar (no generated CHECK list), like Contact.visibility
    @Enumerated(EnumType.STRING)
    @Column(length = 20, columnDefinition = "varchar(20)")
    private DiscoveryStatus discoveryStatus;

    /** What the last check found, e.g. "No job system the app reads was found on the careers page". */
    @Column(length = 300)
    private String discoveryNote;

    /** When the job system was last looked for. */
    private Instant discoveryCheckedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public String getAtsType() { return atsType; }
    public void setAtsType(String v) { this.atsType = v; }
    public String getAtsParams() { return atsParams; }
    public void setAtsParams(String v) { this.atsParams = v; }
    public String getCareersUrl() { return careersUrl; }
    public void setCareersUrl(String v) { this.careersUrl = v; }
    public String getLists() { return lists; }
    public void setLists(String v) { this.lists = v; }
    public Double getSdeMinLpa() { return sdeMinLpa; }
    public void setSdeMinLpa(Double v) { this.sdeMinLpa = v; }
    public Double getSdeMaxLpa() { return sdeMaxLpa; }
    public void setSdeMaxLpa(Double v) { this.sdeMaxLpa = v; }
    public String getJavaFit() { return javaFit; }
    public void setJavaFit(String v) { this.javaFit = v; }
    public String getCategory() { return category; }
    public void setCategory(String v) { this.category = v; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean v) { this.enabled = v; }
    public Instant getLastFetched() { return lastFetched; }
    public void setLastFetched(Instant v) { this.lastFetched = v; }
    public Integer getLastCount() { return lastCount; }
    public void setLastCount(Integer v) { this.lastCount = v; }
    public Integer getPreviousCount() { return previousCount; }
    public void setPreviousCount(Integer v) { this.previousCount = v; }

    /**
     * A successful read found this many jobs: it becomes lastCount, and the count before it goes to previousCount
     * when it is different. So a drop from 12 to 0 stays visible until the reader finds jobs again.
     */
    public void recordReadCount(int count) {
        if (lastCount != null && lastCount != count) previousCount = lastCount;
        lastCount = count;
    }
    public String getLastError() { return lastError; }
    public void setLastError(String v) { this.lastError = v; }
    public String getLinkedinUrl() { return linkedinUrl; }
    public void setLinkedinUrl(String v) { this.linkedinUrl = v; }
    public String getIndustry() { return industry; }
    public void setIndustry(String v) { this.industry = v; }
    public String getListSource() { return listSource; }
    public void setListSource(String v) { this.listSource = v; }
    public DiscoveryStatus getDiscoveryStatus() { return discoveryStatus; }
    public void setDiscoveryStatus(DiscoveryStatus v) { this.discoveryStatus = v; }
    public String getDiscoveryNote() { return discoveryNote; }
    public void setDiscoveryNote(String v) { this.discoveryNote = v; }
    public Instant getDiscoveryCheckedAt() { return discoveryCheckedAt; }
    public void setDiscoveryCheckedAt(Instant v) { this.discoveryCheckedAt = v; }
}
