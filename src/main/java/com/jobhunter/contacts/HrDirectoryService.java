package com.jobhunter.contacts;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.service.IngestService;
import com.jobhunter.util.Text;

/**
 * The HR directory: contacts that users share with everyone.
 * A user suggests one of his own contacts (SUGGESTED); the admin approves it (PUBLIC) or rejects it (back to PRIVATE).
 * Everyone can search the PUBLIC contacts' shared fields (never notes or follow-up status) and save a copy into his
 * own contacts, where he keeps his own notes and follow-ups.
 */
@Service
public class HrDirectoryService {

    public static final int DEFAULT_PAGE_SIZE = 50;
    public static final int MAX_PAGE_SIZE = 100;
    /** The source detail of a contact copied from the directory. */
    static final String DIRECTORY_DETAIL = "HR directory";

    /** What everybody may see of a PUBLIC contact. */
    public record DirectoryEntry(Long id, String name, String role, String company, String email, String phone,
                                 String linkedinUrl, String mailtoUrl, String telUrl, String whatsappUrl) {}

    /** One page of the directory, with the companies for its filter. */
    public record DirectoryPage(List<DirectoryEntry> items, long total, int page, int pages, List<String> companies) {}

    /** A contact waiting for the admin's decision, with who suggested it. */
    public record Suggestion(Long id, String name, String role, String company, String email, String phone,
                             String linkedinUrl, String source, String sourceDetail, Long ownerUserId, String ownerName,
                             Instant suggestedAt) {}

    public record SuggestionPage(List<Suggestion> items, long total, int page, int pages) {}

    /** What saving a directory contact did: the id in my contacts, and whether it is a new contact. */
    public record SaveResult(Long contactId, boolean created) {}

    private final ContactRepository contacts;
    private final ContactService contactService;
    private final AppUserRepository users;

    public HrDirectoryService(ContactRepository contacts, ContactService contactService, AppUserRepository users) {
        this.contacts = contacts;
        this.contactService = contactService;
        this.users = users;
    }

    // ------------------------------------------------------------------ suggesting and approving

    /**
     * The owner asks for one of his contacts to be shown in the HR directory. A PUBLIC contact stays PUBLIC.
     *
     * @return empty when the owner has no contact with this id
     */
    @Transactional
    public Optional<Contact> suggest(Long ownerUserId, Long contactId) {
        Optional<Contact> found = contacts.findByIdAndOwnerUserId(contactId, ownerUserId);
        if (found.isEmpty()) return found;
        Contact c = found.get();
        if (c.getVisibility() == ContactVisibility.PUBLIC) return found;
        requireReachable(c);
        c.setVisibility(ContactVisibility.SUGGESTED);
        c.setUpdatedAt(Instant.now());
        return Optional.of(contacts.save(c));
    }

    /** The suggestions of every user, the most recently suggested (or changed) first. For the admin only (SecurityConfig). */
    @Transactional(readOnly = true)
    public SuggestionPage suggestions(int page, int size) {
        Page<Contact> found = contacts.findByVisibilityOrderByUpdatedAtDescIdDesc(ContactVisibility.SUGGESTED, pageRequest(page, size));
        Map<Long, String> ownerNames = ownerNames(found.getContent());
        List<Suggestion> items = found.getContent().stream()
                .map(c -> new Suggestion(c.getId(), c.getName(), c.getRole(), c.getCompany(), c.getEmail(), c.getPhone(),
                        c.getLinkedinUrl(), c.getSource(), c.getSourceDetail(), c.getOwnerUserId(),
                        ownerNames.get(c.getOwnerUserId()), c.getUpdatedAt()))
                .toList();
        return new SuggestionPage(items, found.getTotalElements(), found.getNumber(), found.getTotalPages());
    }

    /**
     * The admin's decision: PUBLIC (approve: everyone sees it in the directory) or PRIVATE (reject, or take it out of
     * the directory again: only its owner sees it).
     *
     * @return empty when there is no contact with this id
     */
    @Transactional
    public Optional<Contact> setVisibility(Long contactId, String visibility, Long adminUserId) {
        ContactVisibility target = decision(visibility);
        Optional<Contact> found = contacts.findById(contactId);
        if (found.isEmpty()) return found;
        Contact c = found.get();
        if (target == ContactVisibility.PUBLIC) {
            requireReachable(c);
            c.setApprovedAt(Instant.now());
            c.setApprovedBy(adminUserId);
        } else {
            c.setApprovedAt(null);
            c.setApprovedBy(null);
        }
        c.setVisibility(target);
        c.setUpdatedAt(Instant.now());
        return Optional.of(contacts.save(c));
    }

    /** "public" / "PRIVATE" -> the enum; SUGGESTED is the owner's step, not a decision. */
    static ContactVisibility decision(String visibility) {
        String v = visibility == null ? "" : visibility.strip().toUpperCase(Locale.ROOT);
        if (v.equals("PUBLIC")) return ContactVisibility.PUBLIC;
        if (v.equals("PRIVATE")) return ContactVisibility.PRIVATE;
        throw new IllegalArgumentException("Visibility must be PUBLIC (approve) or PRIVATE (reject)");
    }

    /** A directory contact must give a way to reach the person, otherwise it is of no use to anybody. */
    private static void requireReachable(Contact c) {
        if (c.getEmail() == null && c.getPhone() == null && c.getLinkedinUrl() == null) {
            throw new IllegalArgumentException("Add an e-mail, a phone number or a LinkedIn link before sharing this contact");
        }
    }

    // ------------------------------------------------------------------ the directory

    /**
     * PUBLIC contacts, by company and name. q: part of the name, role, company or e-mail; company: a company name
     * (matched like the Contacts tab, "Acme Pvt Ltd" = "Acme"). Only the shared fields leave this method.
     */
    @Transactional(readOnly = true)
    public DirectoryPage directory(String q, String company, int page, int size) {
        String like = Text.blank(q) ? null : "%" + ContactService.escapeLike(q.strip().toLowerCase(Locale.ROOT)) + "%";
        String key = Text.blank(company) ? "" : IngestService.companyKey(company);
        Page<Contact> found = contacts.directory(like, key.isEmpty() ? null : key, pageRequest(page, size));
        List<DirectoryEntry> items = found.getContent().stream().map(HrDirectoryService::entry).toList();
        List<String> companies = ContactService.sortedNames(contacts.directoryCompanyNames());
        return new DirectoryPage(items, found.getTotalElements(), found.getNumber(), found.getTotalPages(), companies);
    }

    private static DirectoryEntry entry(Contact c) {
        return new DirectoryEntry(c.getId(), c.getName(), c.getRole(), c.getCompany(), c.getEmail(), c.getPhone(),
                c.getLinkedinUrl(), c.getEmail() == null ? null : "mailto:" + c.getEmail(),
                ContactFormat.telUrl(c.getPhone()), ContactFormat.whatsappUrl(c.getPhone()));
    }

    /**
     * Copies a directory contact into the user's own contacts (PRIVATE, "To contact"), so he can keep his own notes
     * and follow-ups. When he already has the same person (same e-mail, phone or LinkedIn), nothing is copied.
     *
     * @return empty when there is no PUBLIC contact with this id
     */
    @Transactional
    public Optional<SaveResult> saveToMyContacts(Long userId, Long directoryContactId) {
        Optional<Contact> found = contacts.findByIdAndVisibility(directoryContactId, ContactVisibility.PUBLIC);
        if (found.isEmpty()) return Optional.empty();
        Contact shared = found.get();
        Optional<Contact> mine = contactService.findSamePerson(userId, shared.getEmail(), shared.getPhone(),
                shared.getLinkedinUrl(), shared.getName());
        if (mine.isPresent()) return Optional.of(new SaveResult(mine.get().getId(), false));

        Contact copy = new Contact();
        copy.setOwnerUserId(userId);
        copy.setVisibility(ContactVisibility.PRIVATE);
        copy.setName(shared.getName());
        copy.setRole(shared.getRole());
        ContactService.setCompany(copy, shared.getCompany());
        copy.setEmail(shared.getEmail());
        copy.setPhone(shared.getPhone());
        copy.setLinkedinUrl(shared.getLinkedinUrl());
        copy.setStatus(Contact.TO_CONTACT);
        copy.setSource(Contact.SOURCE_DIRECTORY);
        copy.setSourceDetail(DIRECTORY_DETAIL);
        Instant now = Instant.now();
        copy.setCreatedAt(now);
        copy.setUpdatedAt(now);
        return Optional.of(new SaveResult(contacts.save(copy).getId(), true));
    }

    // ------------------------------------------------------------------ helpers

    /** Page numbers start at 0; the size is kept between 1 and MAX_PAGE_SIZE. */
    static Pageable pageRequest(int page, int size) {
        return PageRequest.of(Math.max(0, page), Math.min(MAX_PAGE_SIZE, Math.max(1, size)));
    }

    /** Display names of the contacts' owners (one query). */
    private Map<Long, String> ownerNames(List<Contact> list) {
        Set<Long> ids = new HashSet<>();
        for (Contact c : list) if (c.getOwnerUserId() != null) ids.add(c.getOwnerUserId());
        Map<Long, String> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        for (AppUser u : users.findAllById(ids)) out.put(u.getId(), Text.firstNonBlank(u.getDisplayName(), u.getUsername()));
        return out;
    }
}
