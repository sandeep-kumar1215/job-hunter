package com.jobhunter.contacts;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.contacts.ContactSheetChange.Field;
import com.jobhunter.util.Text;

/**
 * Adds the HR contacts of a companies file (Admin → Companies → Import) for the admin's review: team inboxes
 * (hr@acme.com, with the page where the address was found) and HR people (a name and a LinkedIn profile). A research
 * tool found them and they may be wrong or out of date, so each one belongs to the admin who imports the file and is
 * SUGGESTED: nobody else sees it until the admin approves it for the HR directory (SuggestionReview, or one by one in
 * Admin → HR directory).
 * <p>
 * The values go through the same checks as a contact typed in by hand (ContactFormat): a row whose e-mail address or
 * LinkedIn profile does not pass is skipped and counted. Importing the same file again adds nothing: the same e-mail
 * address or LinkedIn profile is the same contact (ContactService.findSamePerson), and so is a company's only inbox
 * (or its HR person of the same name) whose address the file no longer has: the address changed in the sheet.
 * What the file changes depends on the contact: a waiting (SUGGESTED) workbook contact takes the file's values; an
 * approved (PUBLIC) one keeps its values and gets the change to accept or ignore (ContactSheetChange); any other contact
 * (typed by hand, or rejected) only has its empty fields filled in, and an approved one of those is never changed.
 */
@Service
public class WorkbookContactImport {

    /** Contact.source of the contacts from a companies workbook. */
    public static final String SOURCE_WORKBOOK = "workbook";
    static final String INBOX_ROLE = "Recruiting inbox";
    static final String PERSON_ROLE = "HR";
    /** Shown where a contact came from when the workbook names no page. */
    static final String WORKBOOK_DETAIL = "Companies workbook";
    private static final int MAX_TEXT = 200;
    private static final int MAX_DETAIL = 300;

    /**
     * What importing one contact did. NOT_USABLE: its e-mail address or LinkedIn profile did not pass the checks.
     * CHANGE_WAITING: an approved contact that the file changes: the change waits for the admin.
     */
    public enum Outcome { ADDED, UPDATED, UNCHANGED, NOT_USABLE, CHANGE_WAITING }

    /** What importing one contact did: the contact (null when not usable), "Acme: hr@acme.com", and the fields. */
    public record Result(Outcome outcome, Long contactId, String label, List<String> fields) {}

    /** A team inbox of the workbook: where the address was found (a label such as "Employer site", and its page). */
    public record Inbox(String company, String email, String foundOn, String foundAt, int rowNumber) {}

    /** An HR person of the workbook. */
    public record Person(String company, String name, String linkedinUrl, int rowNumber) {}

    /** What withdrawing the contacts that a file no longer has did. keptInUse: worked with, so made private instead. */
    public record Withdrawal(int deleted, int madePrivate, int keptInUse) {}

    /** One value that differs between a contact and the file. */
    private record FieldChange(Field field, String oldValue, String newValue) {}

    /**
     * One file's import for one admin: his earlier workbook contacts (waiting or approved), every address and profile
     * in the file, and the contacts this file has matched so far (a contact is matched by one row only).
     */
    public static final class Session {
        private final Long adminUserId;
        private final List<Contact> earlier;
        private final Set<String> emailsInFile;
        private final Set<String> profilesInFile;
        private final Set<Long> matched = new HashSet<>();

        private Session(Long adminUserId, List<Contact> earlier, Set<String> emailsInFile, Set<String> profilesInFile) {
            this.adminUserId = adminUserId;
            this.earlier = earlier;
            this.emailsInFile = emailsInFile;
            this.profilesInFile = profilesInFile;
        }

        /** The company's only earlier inbox whose address the file no longer has: its address changed. */
        private Optional<Contact> inboxWithOtherAddress(String companyKey) {
            Contact only = null;
            for (Contact c : earlier) {
                if (!INBOX_ROLE.equals(c.getRole()) || companyKey == null || !companyKey.equals(c.getCompanyKey())) continue;
                if (matched.contains(c.getId()) || emailsInFile.contains(c.getEmail())) continue;
                if (only != null) return Optional.empty();           // two of them: not sure which one it is
                only = c;
            }
            return Optional.ofNullable(only);
        }

        /** The company's only earlier HR person of this name whose profile the file no longer has. */
        private Optional<Contact> personWithOtherProfile(String companyKey, String name) {
            if (Text.blank(name)) return Optional.empty();
            Contact only = null;
            for (Contact c : earlier) {
                if (!PERSON_ROLE.equals(c.getRole()) || companyKey == null || !companyKey.equals(c.getCompanyKey())) continue;
                if (!name.strip().equalsIgnoreCase(Text.firstNonBlank(c.getName(), "").strip())) continue;
                if (matched.contains(c.getId()) || profilesInFile.contains(c.getLinkedinUrl())) continue;
                if (only != null) return Optional.empty();
                only = c;
            }
            return Optional.ofNullable(only);
        }
    }

    private final ContactRepository contacts;
    private final ContactService contactService;
    private final HrDirectoryService directory;
    private final ContactSheetChangeRepository sheetChanges;

    public WorkbookContactImport(ContactRepository contacts, ContactService contactService, HrDirectoryService directory,
                                 ContactSheetChangeRepository sheetChanges) {
        this.contacts = contacts;
        this.contactService = contactService;
        this.directory = directory;
        this.sheetChanges = sheetChanges;
    }

    /** Starts the import of one file's contacts for this admin (call it inside the import's transaction). */
    public Session begin(Long adminUserId, List<Inbox> inboxes, List<Person> people) {
        List<Contact> earlier = new ArrayList<>();
        for (Contact c : contacts.findByOwnerUserId(adminUserId)) {
            if (SOURCE_WORKBOOK.equals(c.getSource()) && c.getVisibility() != ContactVisibility.PRIVATE) earlier.add(c);
        }
        Set<String> emails = new HashSet<>();
        for (Inbox inbox : inboxes) emails.add(ContactFormat.normalizeEmail(inbox.email()));
        Set<String> profiles = new HashSet<>();
        for (Person person : people) profiles.add(ContactFormat.canonicalLinkedin(person.linkedinUrl()));
        emails.remove(null);
        profiles.remove(null);
        return new Session(adminUserId, earlier, emails, profiles);
    }

    @Transactional
    public Result importInbox(Session session, Inbox inbox) {
        String label = label(inbox.company(), inbox.email());
        String email = ContactFormat.normalizeEmail(inbox.email());
        if (email == null) return new Result(Outcome.NOT_USABLE, null, label, List.of());
        Contact found = candidate(session.adminUserId, inbox.company(), INBOX_ROLE);
        found.setEmail(email);
        found.setSourceDetail(foundAt(inbox.foundAt()));
        found.setNotes("From the companies workbook, row " + inbox.rowNumber() + ". E-mail found on: "
                + Text.firstNonBlank(inbox.foundOn(), "(not named)") + ". Not checked yet: verify it before writing.");
        Optional<Contact> same = contactService.findSamePerson(session.adminUserId, email, null, null, null);
        if (same.isEmpty()) same = session.inboxWithOtherAddress(found.getCompanyKey());
        return same.isPresent() ? update(session, same.get(), found, label) : add(session, found, label);
    }

    /** An HR person needs a LinkedIn profile: a name alone gives nobody a way to reach them. */
    @Transactional
    public Result importPerson(Session session, Person person) {
        String label = label(person.company(), Text.firstNonBlank(person.name(), person.linkedinUrl()));
        String profile = ContactFormat.canonicalLinkedin(person.linkedinUrl());
        if (profile == null) return new Result(Outcome.NOT_USABLE, null, label, List.of());
        Contact found = candidate(session.adminUserId, person.company(), PERSON_ROLE);
        found.setName(cut(person.name(), MAX_TEXT));
        found.setLinkedinUrl(profile);
        found.setSourceDetail(WORKBOOK_DETAIL);
        found.setNotes("From the companies workbook, row " + person.rowNumber() + ". Not checked yet: make sure "
                + "this person still works at " + Text.firstNonBlank(person.company(), "the company") + ".");
        Optional<Contact> same = contactService.findSamePerson(session.adminUserId, null, null, profile, found.getName());
        if (same.isEmpty()) same = session.personWithOtherProfile(found.getCompanyKey(), found.getName());
        return same.isPresent() ? update(session, same.get(), found, label) : add(session, found, label);
    }

    // ------------------------------------------------------------------ the contacts a file no longer has

    /** The admin's earlier workbook contacts (waiting or approved) that no row of this file matched. */
    public List<Contact> missing(Session session) {
        List<Contact> missing = new ArrayList<>();
        for (Contact c : session.earlier) if (!session.matched.contains(c.getId())) missing.add(c);
        return missing;
    }

    /**
     * Withdraws missing workbook contacts: a waiting one is deleted, unless the admin has worked with it (a status,
     * a follow-up date, a job), then it only becomes his private contact; with alsoApproved an approved one leaves the
     * HR directory and becomes his private contact. Contacts from other sources are never in the list.
     */
    @Transactional
    public Withdrawal withdraw(List<Contact> missing, boolean alsoApproved, Long adminUserId) {
        int deleted = 0;
        int madePrivate = 0;
        int keptInUse = 0;
        for (Contact c : missing) {
            if (!SOURCE_WORKBOOK.equals(c.getSource())) continue;
            if (c.getVisibility() == ContactVisibility.SUGGESTED && isInUse(c)) {
                directory.setVisibility(c.getId(), ContactVisibility.PRIVATE.name(), adminUserId);
                keptInUse++;
            } else if (c.getVisibility() == ContactVisibility.SUGGESTED) {
                sheetChanges.deleteByContact(c.getId());
                contacts.delete(c);
                deleted++;
            } else if (c.getVisibility() == ContactVisibility.PUBLIC && alsoApproved) {
                directory.setVisibility(c.getId(), ContactVisibility.PRIVATE.name(), adminUserId);
                sheetChanges.deleteByContact(c.getId());
                madePrivate++;
            }
        }
        return new Withdrawal(deleted, madePrivate, keptInUse);
    }

    /** The admin has done something with this contact: it is more than a suggestion now. */
    static boolean isInUse(Contact c) {
        return !Contact.TO_CONTACT.equals(Text.firstNonBlank(c.getStatus(), Contact.TO_CONTACT)) || c.getLastContactedAt() != null
                || c.getNextFollowUp() != null || c.getJobId() != null;
    }

    // ------------------------------------------------------------------ one contact

    /** A new contact of the admin, waiting for the admin's approval. */
    private static Contact candidate(Long adminUserId, String company, String role) {
        Contact c = new Contact();
        c.setOwnerUserId(adminUserId);
        c.setVisibility(ContactVisibility.SUGGESTED);
        c.setStatus(Contact.TO_CONTACT);
        c.setSource(SOURCE_WORKBOOK);
        c.setRole(role);
        ContactService.setCompany(c, cut(company, MAX_TEXT));
        return c;
    }

    private Result add(Session session, Contact candidate, String label) {
        Instant now = Instant.now();
        candidate.setCreatedAt(now);
        candidate.setUpdatedAt(now);
        Contact saved = contacts.save(candidate);
        session.matched.add(saved.getId());
        return new Result(Outcome.ADDED, saved.getId(), label, List.of());
    }

    private Result update(Session session, Contact existing, Contact found, String label) {
        if (!session.matched.add(existing.getId())) {
            return new Result(Outcome.UNCHANGED, existing.getId(), label, List.of());    // an earlier row had it already
        }
        boolean fromWorkbook = SOURCE_WORKBOOK.equals(existing.getSource());
        if (!fromWorkbook || existing.getVisibility() == ContactVisibility.PRIVATE) return fillEmptyFields(existing, found, label);
        List<FieldChange> changes = differences(existing, found);
        if (existing.getVisibility() == ContactVisibility.PUBLIC) return holdForApproval(existing, changes, label);
        if (changes.isEmpty()) return new Result(Outcome.UNCHANGED, existing.getId(), label, List.of());
        for (FieldChange change : changes) apply(existing, change.field(), change.newValue());
        existing.setUpdatedAt(Instant.now());
        contacts.save(existing);
        return new Result(Outcome.UPDATED, existing.getId(), label, labels(changes));
    }

    /** The values the file has (a value it lacks is no change) that differ from the contact's. */
    private static List<FieldChange> differences(Contact existing, Contact found) {
        List<FieldChange> changes = new ArrayList<>();
        if (found.getEmail() != null && !found.getEmail().equalsIgnoreCase(Text.firstNonBlank(existing.getEmail(), ""))) {
            changes.add(new FieldChange(Field.EMAIL, existing.getEmail(), found.getEmail()));
        }
        if (found.getName() != null && !found.getName().equals(existing.getName())) {
            changes.add(new FieldChange(Field.NAME, existing.getName(), found.getName()));
        }
        if (found.getLinkedinUrl() != null && !found.getLinkedinUrl().equals(existing.getLinkedinUrl())) {
            changes.add(new FieldChange(Field.LINKEDIN, existing.getLinkedinUrl(), found.getLinkedinUrl()));
        }
        if (found.getCompanyKey() != null && !found.getCompanyKey().equals(existing.getCompanyKey())) {
            changes.add(new FieldChange(Field.COMPANY, existing.getCompany(), found.getCompany()));   // another company
        }
        if (found.getSourceDetail() != null && !found.getSourceDetail().equals(existing.getSourceDetail())) {
            changes.add(new FieldChange(Field.SOURCE_DETAIL, existing.getSourceDetail(), found.getSourceDetail()));
        }
        return changes;
    }

    /**
     * An approved contact keeps its values: each change waits for the admin (one per field; the same change again is
     * not new, and an ignored one stays ignored). A change the file no longer brings is dropped.
     */
    private Result holdForApproval(Contact existing, List<FieldChange> changes, String label) {
        Map<Field, ContactSheetChange> before = new EnumMap<>(Field.class);
        for (ContactSheetChange waiting : sheetChanges.findByContactIdOrderByIdAsc(existing.getId())) before.put(waiting.getField(), waiting);
        List<String> fields = new ArrayList<>();
        for (FieldChange change : changes) {
            ContactSheetChange row = before.remove(change.field());
            if (row == null) {
                row = new ContactSheetChange();
                row.setContactId(existing.getId());
                row.setField(change.field());
            } else if (Objects.equals(row.getNewValue(), change.newValue())) {
                if (!row.isIgnored()) fields.add(change.field().label());
                continue;
            }
            row.setOldValue(change.oldValue());
            row.setNewValue(change.newValue());
            row.setIgnored(false);
            row.setSeenAt(Instant.now());
            sheetChanges.save(row);
            fields.add(change.field().label());
        }
        sheetChanges.deleteAll(before.values());                // the file agrees with the contact again
        Outcome outcome = fields.isEmpty() ? Outcome.UNCHANGED : Outcome.CHANGE_WAITING;
        return new Result(outcome, existing.getId(), label, fields);
    }

    /** Writes one value into a contact: the file's change, or a waiting change the admin accepted. */
    static void apply(Contact c, Field field, String value) {
        switch (field) {
            case EMAIL -> c.setEmail(value);
            case NAME -> c.setName(value);
            case LINKEDIN -> c.setLinkedinUrl(value);
            case COMPANY -> ContactService.setCompany(c, value);
            case SOURCE_DETAIL -> c.setSourceDetail(value);
        }
    }

    /** A contact typed by hand or rejected gets what it lacks; what is there already (and its visibility) stays. */
    private Result fillEmptyFields(Contact existing, Contact found, String label) {
        if (existing.getVisibility() == ContactVisibility.PUBLIC) {
            return new Result(Outcome.UNCHANGED, existing.getId(), label, List.of());   // approved as it is
        }
        List<String> fields = new ArrayList<>();
        if (Text.blank(existing.getName()) && found.getName() != null) {
            existing.setName(found.getName());
            fields.add(Field.NAME.label());
        }
        if (Text.blank(existing.getCompany()) && found.getCompany() != null) {
            ContactService.setCompany(existing, found.getCompany());
            fields.add(Field.COMPANY.label());
        }
        if (Text.blank(existing.getLinkedinUrl()) && found.getLinkedinUrl() != null) {
            existing.setLinkedinUrl(found.getLinkedinUrl());
            fields.add(Field.LINKEDIN.label());
        }
        if (Text.blank(existing.getSourceDetail()) && found.getSourceDetail() != null) {
            existing.setSourceDetail(found.getSourceDetail());
            fields.add(Field.SOURCE_DETAIL.label());
        }
        if (fields.isEmpty()) return new Result(Outcome.UNCHANGED, existing.getId(), label, List.of());
        existing.setUpdatedAt(Instant.now());
        contacts.save(existing);
        return new Result(Outcome.UPDATED, existing.getId(), label, fields);
    }

    private static List<String> labels(List<FieldChange> changes) {
        List<String> labels = new ArrayList<>();
        for (FieldChange change : changes) labels.add(change.field().label());
        return labels;
    }

    /** "Acme: hr@acme.com" (how the preview names a contact). */
    static String label(String company, String what) {
        return Text.firstNonBlank(company, "?") + ": " + Text.firstNonBlank(what, "?");
    }

    /** The page where an e-mail address was found, when it fits; otherwise just "Companies workbook". */
    private static String foundAt(String url) {
        if (Text.blank(url) || url.length() > MAX_DETAIL) return WORKBOOK_DETAIL;
        return url.trim();
    }

    private static String cut(String s, int max) {
        return Text.blank(s) ? null : Text.cut(s.strip(), max);
    }
}
