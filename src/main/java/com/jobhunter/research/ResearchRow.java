package com.jobhunter.research;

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
 * One company of a company list (CompanyList, by listId): a row of the research workbook's "Salesforce companies" or
 * "SDE companies" sheet, of a sheet the admin uploaded into a list, or a company he added by hand.
 */
@Entity
@Table(name = "research_row", indexes = {
        @Index(name = "ix_research_list_rank", columnList = "list_type, list_rank"),
        @Index(name = "ix_research_listid_rank", columnList = "list_id, list_rank"),
        @Index(name = "ix_research_company_key", columnList = "companyKey")
})
public class ResearchRow {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The CompanyList this company belongs to (null only before CompanyListMigration ran once). */
    @Column(name = "list_id")
    private Long listId;

    /**
     * The workbook sheet of its list (SALESFORCE, SDE) or OTHER for the admin's own lists: before lists were managed in
     * the app this was the list itself. Kept in step with the list (the job cards' pay estimates read it).
     * Plain varchar (no generated CHECK list), like Job.status.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "list_type", nullable = false, length = 20, columnDefinition = "varchar(20)")
    private ResearchList list;

    @Column(name = "list_rank")
    private Integer rank;

    @Column(nullable = false, length = 200)
    private String company;

    /** IngestService.companyKey(company): joins the row with jobs and companies. */
    @Column(length = 200)
    private String companyKey;

    @Column(length = 1000)
    private String careersUrl;

    /** Estimated yearly pay in ₹ lakh. */
    private Double payMin;
    private Double payMax;
    private Double payMid;

    @Column(length = 120)
    private String category;

    /** The other columns: JSON object of column key -> text (keys such as basis, skills, hubs, notes; see ResearchService). */
    @Column(length = 100_000)
    private String details;

    /** Hyperlinks of the other columns: JSON object of column key -> http(s) address. */
    @Column(length = 50_000)
    private String links;

    /**
     * Before users existed: the one status of the app ("Applied", ...). Read only by ResearchMigration, which moves the
     * statuses set in the app to the admin; every user's status now lives in ResearchStatus.
     */
    @Column(length = 60)
    private String myStatus;

    /** The workbook's "My status" column at the last import: the admin's status until he sets one in the app. */
    @Column(length = 60)
    private String sheetStatus;

    /** Before users existed: when the status was set in the app (null = the workbook's value). Read only by ResearchMigration. */
    private Instant statusChangedAt;

    public Long getId() { return id; }
    public void setId(Long v) { this.id = v; }
    public Long getListId() { return listId; }
    public void setListId(Long v) { this.listId = v; }
    public ResearchList getList() { return list; }
    public void setList(ResearchList v) { this.list = v; }
    public Integer getRank() { return rank; }
    public void setRank(Integer v) { this.rank = v; }
    public String getCompany() { return company; }
    public void setCompany(String v) { this.company = v; }
    public String getCompanyKey() { return companyKey; }
    public void setCompanyKey(String v) { this.companyKey = v; }
    public String getCareersUrl() { return careersUrl; }
    public void setCareersUrl(String v) { this.careersUrl = v; }
    public Double getPayMin() { return payMin; }
    public void setPayMin(Double v) { this.payMin = v; }
    public Double getPayMax() { return payMax; }
    public void setPayMax(Double v) { this.payMax = v; }
    public Double getPayMid() { return payMid; }
    public void setPayMid(Double v) { this.payMid = v; }
    public String getCategory() { return category; }
    public void setCategory(String v) { this.category = v; }
    public String getDetails() { return details; }
    public void setDetails(String v) { this.details = v; }
    public String getLinks() { return links; }
    public void setLinks(String v) { this.links = v; }
    public String getMyStatus() { return myStatus; }
    public void setMyStatus(String v) { this.myStatus = v; }
    public String getSheetStatus() { return sheetStatus; }
    public void setSheetStatus(String v) { this.sheetStatus = v; }
    public Instant getStatusChangedAt() { return statusChangedAt; }
    public void setStatusChangedAt(Instant v) { this.statusChangedAt = v; }
}
