package com.jobhunter.research;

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
 * One company list of the Companies page ("Salesforce", "SDE", "Blockchain developer", ...), made and managed by the
 * admin on Admin → Company lists. Its companies are ResearchRow rows with this list's id; each user keeps his own
 * "My status" per company (ResearchStatus). Job seekers see only the visible lists, in sortOrder.
 * The keywords decide the "Matching" count: open jobs of the company whose title has one of them.
 */
@Entity
@Table(name = "company_list")
public class CompanyList {

    public static final int MAX_NAME = 80;
    public static final int MAX_DESCRIPTION = 1000;
    public static final int MAX_KEYWORDS = 1000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "list_name", nullable = false, length = MAX_NAME)
    private String name;

    @Column(length = MAX_DESCRIPTION)
    private String description;

    /** Comma-separated words, e.g. "blockchain, solidity, web3" (CompanyListService.keywords splits them). */
    @Column(length = MAX_KEYWORDS)
    private String keywords;

    private boolean visibleToVisitors;

    private int sortOrder;

    /** SALESFORCE or SDE: the sheet of the research workbook that fills this list on import; null for the admin's own lists. */
    @Enumerated(EnumType.STRING)
    @Column(name = "workbook_sheet", length = 20, columnDefinition = "varchar(20)")
    private ResearchList workbookSheet;

    /** The list's columns from its last import or upload: JSON array of {key, header} (ResearchService.parse). */
    @Column(name = "list_columns", length = 20_000)
    private String columns;

    private Instant createdAt;

    @Column(length = 100)
    private String createdBy;

    private Instant updatedAt;

    public Long getId() { return id; }
    public void setId(Long v) { this.id = v; }
    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public String getDescription() { return description; }
    public void setDescription(String v) { this.description = v; }
    public String getKeywords() { return keywords; }
    public void setKeywords(String v) { this.keywords = v; }
    public boolean isVisibleToVisitors() { return visibleToVisitors; }
    public void setVisibleToVisitors(boolean v) { this.visibleToVisitors = v; }
    public int getSortOrder() { return sortOrder; }
    public void setSortOrder(int v) { this.sortOrder = v; }
    public ResearchList getWorkbookSheet() { return workbookSheet; }
    public void setWorkbookSheet(ResearchList v) { this.workbookSheet = v; }
    public String getColumns() { return columns; }
    public void setColumns(String v) { this.columns = v; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant v) { this.createdAt = v; }
    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String v) { this.createdBy = v; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant v) { this.updatedAt = v; }

    /** The list one workbook sheet fills, as it was before lists were managed in the app (visible, its old words). */
    static CompanyList forWorkbookSheet(ResearchList sheet, int sortOrder, String createdBy) {
        CompanyList list = new CompanyList();
        list.setName(sheet.label());
        list.setDescription(sheet.defaultDescription());
        list.setKeywords(sheet.defaultKeywords());
        list.setVisibleToVisitors(true);
        list.setSortOrder(sortOrder);
        list.setWorkbookSheet(sheet);
        list.setCreatedAt(Instant.now());
        list.setCreatedBy(createdBy);
        list.setUpdatedAt(list.getCreatedAt());
        return list;
    }
}
