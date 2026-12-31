package com.jobhunter.companies;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One import of a companies file, for the history on Admin → Companies: when, which file (its name only: the file's
 * contents are never kept), which admin, what it did, and what the admin chose for the rows the file no longer has.
 * A file of the import folder that could not be imported is noted too, with the reason (failure).
 * CompanyImportService keeps the last CompanyImportService.HISTORY_SIZE of them.
 */
@Entity
@Table(name = "company_import")
public class CompanyImportRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Instant importedAt;

    @Column(length = 200)
    private String fileName;

    private Long adminUserId;

    @Column(length = 200)
    private String adminName;

    private int companiesInFile;
    private int companiesAdded;
    private int companiesUpdated;
    private int companiesUnchanged;
    private int companiesMissing;
    /** Missing companies the import switched off ("stop reading their jobs"). */
    private int companiesStopped;

    private int contactsInFile;
    private int contactsAdded;
    private int contactsUpdated;
    private int contactsUnchanged;
    private int contactsNotUsable;
    private int contactsChangesWaiting;
    private int contactsMissing;
    /** Missing contacts withdrawn: deleted suggestions plus approved ones made private. */
    private int contactsWithdrawn;

    /** CompanyImportService.MissingCompanies and MissingContacts: what the admin chose. */
    @Column(length = 40)
    private String missingCompaniesChoice;

    @Column(length = 40)
    private String missingContactsChoice;

    /** Why a file from the import folder (ImportFolder) could not be imported; null for every import that worked. */
    @Column(length = 500)
    private String failure;

    public Long getId() { return id; }
    public void setId(Long v) { this.id = v; }
    public Instant getImportedAt() { return importedAt; }
    public void setImportedAt(Instant v) { this.importedAt = v; }
    public String getFileName() { return fileName; }
    public void setFileName(String v) { this.fileName = v; }
    public Long getAdminUserId() { return adminUserId; }
    public void setAdminUserId(Long v) { this.adminUserId = v; }
    public String getAdminName() { return adminName; }
    public void setAdminName(String v) { this.adminName = v; }
    public int getCompaniesInFile() { return companiesInFile; }
    public void setCompaniesInFile(int v) { this.companiesInFile = v; }
    public int getCompaniesAdded() { return companiesAdded; }
    public void setCompaniesAdded(int v) { this.companiesAdded = v; }
    public int getCompaniesUpdated() { return companiesUpdated; }
    public void setCompaniesUpdated(int v) { this.companiesUpdated = v; }
    public int getCompaniesUnchanged() { return companiesUnchanged; }
    public void setCompaniesUnchanged(int v) { this.companiesUnchanged = v; }
    public int getCompaniesMissing() { return companiesMissing; }
    public void setCompaniesMissing(int v) { this.companiesMissing = v; }
    public int getCompaniesStopped() { return companiesStopped; }
    public void setCompaniesStopped(int v) { this.companiesStopped = v; }
    public int getContactsInFile() { return contactsInFile; }
    public void setContactsInFile(int v) { this.contactsInFile = v; }
    public int getContactsAdded() { return contactsAdded; }
    public void setContactsAdded(int v) { this.contactsAdded = v; }
    public int getContactsUpdated() { return contactsUpdated; }
    public void setContactsUpdated(int v) { this.contactsUpdated = v; }
    public int getContactsUnchanged() { return contactsUnchanged; }
    public void setContactsUnchanged(int v) { this.contactsUnchanged = v; }
    public int getContactsNotUsable() { return contactsNotUsable; }
    public void setContactsNotUsable(int v) { this.contactsNotUsable = v; }
    public int getContactsChangesWaiting() { return contactsChangesWaiting; }
    public void setContactsChangesWaiting(int v) { this.contactsChangesWaiting = v; }
    public int getContactsMissing() { return contactsMissing; }
    public void setContactsMissing(int v) { this.contactsMissing = v; }
    public int getContactsWithdrawn() { return contactsWithdrawn; }
    public void setContactsWithdrawn(int v) { this.contactsWithdrawn = v; }
    public String getMissingCompaniesChoice() { return missingCompaniesChoice; }
    public void setMissingCompaniesChoice(String v) { this.missingCompaniesChoice = v; }
    public String getMissingContactsChoice() { return missingContactsChoice; }
    public void setMissingContactsChoice(String v) { this.missingContactsChoice = v; }
    public String getFailure() { return failure; }
    public void setFailure(String v) { this.failure = v; }
}
