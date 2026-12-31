package com.jobhunter.contacts;

import java.time.Instant;
import java.time.LocalDate;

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
 * One HR / recruiter contact: typed by a user, or captured from a job post or a recruiter e-mail.
 * Every contact has an owner (ownerUserId): only the owner sees its notes and follow-up status. Its visibility says
 * whether its shared fields also appear in the HR directory (see ContactVisibility). Never sent anywhere.
 */
@Entity
@Table(name = "contact", indexes = {
        @Index(name = "ix_contact_company_key", columnList = "companyKey"),
        @Index(name = "ix_contact_email", columnList = "email"),
        @Index(name = "ix_contact_phone", columnList = "phone"),
        @Index(name = "ix_contact_job", columnList = "jobId"),
        @Index(name = "ix_contact_owner", columnList = "ownerUserId"),
        @Index(name = "ix_contact_visibility", columnList = "visibility")
})
public class Contact {

    /** The statuses, in pipeline order. */
    public static final String TO_CONTACT = "To contact";
    public static final String CONTACTED = "Contacted";
    public static final String REPLIED = "Replied";
    public static final String REFERRAL_ASKED = "Referral asked";
    public static final String REFERRED = "Referred";
    public static final String NOT_USEFUL = "Not useful";
    public static final java.util.List<String> STATUSES =
            java.util.List.of(TO_CONTACT, CONTACTED, REPLIED, REFERRAL_ASKED, REFERRED, NOT_USEFUL);
    /** Statuses whose follow-up never falls due (done or dropped). */
    public static final java.util.List<String> CLOSED_STATUSES = java.util.List.of(REFERRED, NOT_USEFUL);

    public static final String SOURCE_MANUAL = "manual";
    public static final String SOURCE_POST = "post";
    public static final String SOURCE_EMAIL = "email";
    /** Copied from the HR directory into the user's own contacts. */
    public static final String SOURCE_DIRECTORY = "directory";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(length = 200)
    private String name;

    /** "HR", "Talent acquisition", "Hiring manager", ... */
    @Column(length = 200)
    private String role;

    @Column(length = 200)
    private String company;

    /** IngestService.companyKey(company): joins the contact with jobs, companies and research rows. */
    @Column(length = 200)
    private String companyKey;

    /** Lower-case (ContactFormat.normalizeEmail). */
    @Column(length = 320)
    private String email;

    /** ContactFormat.normalizePhone: "+919876543210", "+14155550100", or the digits as typed. */
    @Column(length = 40)
    private String phone;

    /** ContactFormat.canonicalLinkedin: {@code https://www.linkedin.com/in/<id>/} */
    @Column(length = 300)
    private String linkedinUrl;

    @Column(length = 2000)
    private String notes;

    /** One of STATUSES. */
    @Column(length = 30)
    private String status = TO_CONTACT;

    /** "manual" | "post" | "email" | "directory". */
    @Column(length = 20)
    private String source;

    /** Where it came from: the post's channel / link, or the e-mail's sender and subject. */
    @Column(length = 300)
    private String sourceDetail;

    /** The job this contact is for (nullable). */
    private Long jobId;

    private Instant createdAt;
    private Instant updatedAt;
    private Instant lastContactedAt;

    /** When to follow up (nullable). */
    private LocalDate nextFollowUp;

    /** The AppUser who owns this contact. Null only for contacts saved before users existed (ContactsMigration). */
    private Long ownerUserId;

    // Plain varchar (no generated CHECK list), like Job.status
    @Enumerated(EnumType.STRING)
    @Column(length = 20, columnDefinition = "varchar(20)")
    private ContactVisibility visibility = ContactVisibility.PRIVATE;

    /** When and by which admin (user id) the contact was approved for the HR directory; null unless PUBLIC. */
    private Instant approvedAt;
    private Long approvedBy;

    public Long getId() { return id; }
    public void setId(Long v) { this.id = v; }
    public String getName() { return name; }
    public void setName(String v) { this.name = v; }
    public String getRole() { return role; }
    public void setRole(String v) { this.role = v; }
    public String getCompany() { return company; }
    public void setCompany(String v) { this.company = v; }
    public String getCompanyKey() { return companyKey; }
    public void setCompanyKey(String v) { this.companyKey = v; }
    public String getEmail() { return email; }
    public void setEmail(String v) { this.email = v; }
    public String getPhone() { return phone; }
    public void setPhone(String v) { this.phone = v; }
    public String getLinkedinUrl() { return linkedinUrl; }
    public void setLinkedinUrl(String v) { this.linkedinUrl = v; }
    public String getNotes() { return notes; }
    public void setNotes(String v) { this.notes = v; }
    public String getStatus() { return status; }
    public void setStatus(String v) { this.status = v; }
    public String getSource() { return source; }
    public void setSource(String v) { this.source = v; }
    public String getSourceDetail() { return sourceDetail; }
    public void setSourceDetail(String v) { this.sourceDetail = v; }
    public Long getJobId() { return jobId; }
    public void setJobId(Long v) { this.jobId = v; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant v) { this.createdAt = v; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant v) { this.updatedAt = v; }
    public Instant getLastContactedAt() { return lastContactedAt; }
    public void setLastContactedAt(Instant v) { this.lastContactedAt = v; }
    public LocalDate getNextFollowUp() { return nextFollowUp; }
    public void setNextFollowUp(LocalDate v) { this.nextFollowUp = v; }
    public Long getOwnerUserId() { return ownerUserId; }
    public void setOwnerUserId(Long v) { this.ownerUserId = v; }
    public ContactVisibility getVisibility() { return visibility; }
    public void setVisibility(ContactVisibility v) { this.visibility = v; }
    public Instant getApprovedAt() { return approvedAt; }
    public void setApprovedAt(Instant v) { this.approvedAt = v; }
    public Long getApprovedBy() { return approvedBy; }
    public void setApprovedBy(Long v) { this.approvedBy = v; }
}
