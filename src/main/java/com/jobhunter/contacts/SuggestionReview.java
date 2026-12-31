package com.jobhunter.contacts;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.search.PageResult;
import com.jobhunter.util.Text;

/**
 * The admin's review of many suggested contacts at once, company by company (Admin → Companies), for example the
 * hundreds that a companies workbook brings: which companies have contacts from one source waiting, and one decision
 * for a company's team inboxes, its people, or all of them. Each decision goes through HrDirectoryService.setVisibility,
 * the same rule as a single Approve / Reject in Admin → HR directory.
 * A team inbox is a contact with an e-mail address and no person's name (hr@acme.com); every other contact is a person.
 */
@Service
public class SuggestionReview {

    public static final int DEFAULT_PAGE_SIZE = 20;

    /** Which of a company's waiting contacts one decision is for. */
    public enum Kind { INBOXES, PEOPLE, ALL }

    /** What the review shows of a waiting contact (all of it is the admin's own data). */
    public record ReviewContact(Long id, String name, String role, String email, String linkedinUrl, String sourceDetail,
                                String notes) {}

    /** One company with its waiting contacts. */
    public record ReviewCompany(String companyKey, String company, List<ReviewContact> inboxes, List<ReviewContact> people) {}

    /** What one decision did: changed contacts, and the ones left as they were (e.g. not reachable). */
    public record Decision(int changed, int skipped) {}

    /** A change a companies file brings for an approved contact: "e-mail: hr@old.example -> careers@new.example". */
    public record SheetChange(Long id, Long contactId, String company, String contact, String field, String oldValue,
                              String newValue) {}

    private final ContactRepository contacts;
    private final HrDirectoryService directory;
    private final ContactSheetChangeRepository sheetChanges;

    public SuggestionReview(ContactRepository contacts, HrDirectoryService directory,
                            ContactSheetChangeRepository sheetChanges) {
        this.contacts = contacts;
        this.directory = directory;
        this.sheetChanges = sheetChanges;
    }

    // ------------------------------------------------------------------ approved contacts that the sheet changes

    /** The changes that wait for the admin's decision, the oldest first, one page at a time. */
    @Transactional(readOnly = true)
    public PageResult<SheetChange> sheetChanges(int page, int size) {
        Page<ContactSheetChange> found = sheetChanges.findByIgnoredFalseOrderByIdAsc(PageResult.request(page, size, Sort.unsorted()));
        List<Long> ids = new ArrayList<>();
        for (ContactSheetChange change : found.getContent()) ids.add(change.getContactId());
        Map<Long, Contact> byId = new LinkedHashMap<>();
        for (Contact c : contacts.findAllById(ids)) byId.put(c.getId(), c);
        List<SheetChange> items = new ArrayList<>();
        for (ContactSheetChange change : found.getContent()) {
            Contact c = byId.get(change.getContactId());
            if (c == null) continue;                              // the contact was deleted since
            items.add(new SheetChange(change.getId(), c.getId(), c.getCompany(),
                    Text.firstNonBlank(c.getName(), c.getEmail(), c.getLinkedinUrl(), "?"), change.getField().label(),
                    change.getOldValue(), change.getNewValue()));
        }
        return PageResult.of(found).withItems(items);
    }

    /** Takes the file's value into the contact (it stays approved: the admin has seen the change). False: no such change. */
    @Transactional
    public boolean acceptSheetChange(Long changeId) {
        Optional<ContactSheetChange> found = sheetChanges.findById(changeId);
        if (found.isEmpty()) return false;
        ContactSheetChange change = found.get();
        contacts.findById(change.getContactId()).ifPresent(c -> {
            WorkbookContactImport.apply(c, change.getField(), change.getNewValue());
            c.setUpdatedAt(Instant.now());
            contacts.save(c);
        });
        sheetChanges.delete(change);
        return true;
    }

    /** Keeps the contact as it is; the same change from a later file stays ignored. False: no such change. */
    @Transactional
    public boolean ignoreSheetChange(Long changeId) {
        Optional<ContactSheetChange> found = sheetChanges.findById(changeId);
        if (found.isEmpty()) return false;
        found.get().setIgnored(true);
        sheetChanges.save(found.get());
        return true;
    }

    // ------------------------------------------------------------------ waiting suggestions

    /** Waiting contacts of this source, A to Z by company, one page of companies at a time. q: part of the company's name. */
    @Transactional(readOnly = true)
    public PageResult<ReviewCompany> companies(String source, String q, int page, int size) {
        String like = Text.blank(q) ? null : "%" + ContactService.escapeLike(q.strip().toLowerCase(Locale.ROOT)) + "%";
        Page<Object[]> found = contacts.waitingCompanies(ContactVisibility.SUGGESTED, source, like,
                PageResult.request(page, size, Sort.unsorted()));
        List<String> keys = new ArrayList<>();
        for (Object[] row : found.getContent()) keys.add((String) row[0]);
        List<ReviewCompany> items = new ArrayList<>();
        if (!keys.isEmpty()) {
            List<Contact> waiting = contacts.findByVisibilityAndSourceAndCompanyKeyInOrderByIdAsc(
                    ContactVisibility.SUGGESTED, source, keys);
            items = groupByCompany(keys, waiting);
        }
        return PageResult.of(found).withItems(items);
    }

    /** How many contacts of this source wait for a decision. */
    @Transactional(readOnly = true)
    public long countWaiting(String source) {
        return contacts.countByVisibilityAndSource(ContactVisibility.SUGGESTED, source);
    }

    /**
     * One decision for the waiting contacts of one company from this source: PUBLIC approves them for the HR
     * directory, PRIVATE rejects them (they stay the admin's own contacts).
     */
    public Decision decide(String source, String companyKey, String kind, String visibility, Long adminUserId) {
        HrDirectoryService.decision(visibility);                 // a wrong visibility fails before anything changes
        Kind which = kind(kind);
        if (Text.blank(companyKey)) throw new IllegalArgumentException("Say which company (companyKey)");
        int changed = 0;
        int skipped = 0;
        for (Contact c : contacts.findByVisibilityAndSourceAndCompanyKeyOrderByIdAsc(ContactVisibility.SUGGESTED, source, companyKey)) {
            if (!isOfKind(c, which)) continue;
            try {
                directory.setVisibility(c.getId(), visibility, adminUserId);
                changed++;
            } catch (IllegalArgumentException e) {
                skipped++;                                       // e.g. no e-mail, phone or LinkedIn: cannot be shared
            }
        }
        return new Decision(changed, skipped);
    }

    static Kind kind(String kind) {
        String k = kind == null ? "" : kind.strip().toUpperCase(Locale.ROOT);
        for (Kind each : Kind.values()) if (each.name().equals(k)) return each;
        throw new IllegalArgumentException("Kind must be INBOXES, PEOPLE or ALL");
    }

    static boolean isInbox(Contact c) {
        return c.getEmail() != null && Text.blank(c.getName());
    }

    private static boolean isOfKind(Contact c, Kind kind) {
        return switch (kind) {
            case INBOXES -> isInbox(c);
            case PEOPLE -> !isInbox(c);
            case ALL -> true;
        };
    }

    /** The contacts under their companies, in the order of the companies. */
    private static List<ReviewCompany> groupByCompany(List<String> keys, List<Contact> waiting) {
        Map<String, List<Contact>> byKey = new LinkedHashMap<>();
        for (String key : keys) byKey.put(key, new ArrayList<>());
        for (Contact c : waiting) byKey.get(c.getCompanyKey()).add(c);
        List<ReviewCompany> out = new ArrayList<>();
        for (Map.Entry<String, List<Contact>> e : byKey.entrySet()) {
            List<ReviewContact> inboxes = new ArrayList<>();
            List<ReviewContact> people = new ArrayList<>();
            String company = e.getKey();
            for (Contact c : e.getValue()) {
                if (c.getCompany() != null) company = c.getCompany();
                if (isInbox(c)) {
                    inboxes.add(view(c));
                } else {
                    people.add(view(c));
                }
            }
            out.add(new ReviewCompany(e.getKey(), company, inboxes, people));
        }
        return out;
    }

    private static ReviewContact view(Contact c) {
        return new ReviewContact(c.getId(), c.getName(), c.getRole(), c.getEmail(), c.getLinkedinUrl(), c.getSourceDetail(),
                c.getNotes());
    }
}
