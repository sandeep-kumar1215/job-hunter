package com.jobhunter.contacts;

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
 * A change that a companies file brings for an approved (PUBLIC) workbook contact, e.g. "e-mail hr@old.example ->
 * careers@new.example". An approved contact is in the HR directory, so the file never changes it by itself: the
 * change waits here until the admin accepts it (WorkbookContactImport.apply) or ignores it (SuggestionReview). An
 * ignored change stays ignored while the file keeps bringing the same new value. One row per contact and field.
 */
@Entity
@Table(name = "contact_sheet_change", indexes = @Index(name = "ix_contact_sheet_change_contact", columnList = "contactId"))
public class ContactSheetChange {

    /** The fields a companies file can change, with the words the review list uses. */
    public enum Field {
        EMAIL("e-mail"), NAME("name"), LINKEDIN("LinkedIn profile"), COMPANY("company"), SOURCE_DETAIL("where it was found");

        private final String label;

        Field(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long contactId;

    // Plain varchar (no generated CHECK list), like Contact.visibility
    @Enumerated(EnumType.STRING)
    @Column(length = 20, columnDefinition = "varchar(20)")
    private Field field;

    /** The contact's value when the file was imported, and the file's value. */
    @Column(length = 1000)
    private String oldValue;

    @Column(length = 1000)
    private String newValue;

    /** The admin chose to keep the contact as it is. */
    private boolean ignored;

    /** When a file last brought this change. */
    private Instant seenAt;

    public Long getId() { return id; }
    public void setId(Long v) { this.id = v; }
    public Long getContactId() { return contactId; }
    public void setContactId(Long v) { this.contactId = v; }
    public Field getField() { return field; }
    public void setField(Field v) { this.field = v; }
    public String getOldValue() { return oldValue; }
    public void setOldValue(String v) { this.oldValue = v; }
    public String getNewValue() { return newValue; }
    public void setNewValue(String v) { this.newValue = v; }
    public boolean isIgnored() { return ignored; }
    public void setIgnored(boolean v) { this.ignored = v; }
    public Instant getSeenAt() { return seenAt; }
    public void setSeenAt(Instant v) { this.seenAt = v; }
}
