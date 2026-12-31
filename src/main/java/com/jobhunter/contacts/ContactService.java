package com.jobhunter.contacts;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.service.IngestService;
import com.jobhunter.util.Text;

/**
 * One user's HR / recruiter contacts: create, change, delete, search, follow-up dates, and the merge of contacts
 * captured from posts and e-mails. Every method works on the contacts of one owner (a user id), so nobody can reach
 * another user's contacts. E-mail addresses and phone numbers are never logged.
 */
@Service
public class ContactService {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    /** "Contacted now" sets the next follow-up this many days ahead. */
    static final int FOLLOW_UP_DAYS = 7;

    private final ContactRepository contacts;
    private final JobRepository jobs;
    private final TransactionTemplate tx;
    private Clock clock = Clock.system(IST);

    public ContactService(ContactRepository contacts, JobRepository jobs, PlatformTransactionManager txManager) {
        this.contacts = contacts;
        this.jobs = jobs;
        this.tx = new TransactionTemplate(txManager);
    }

    /** Tests set a fixed date. */
    void setClock(Clock c) {
        this.clock = c;
    }

    /** Today in India (follow-up dates are calendar days). */
    public LocalDate today() {
        return LocalDate.now(clock);
    }

    // ------------------------------------------------------------------ reading

    /** True when the follow-up date has come (today or earlier) and the contact is not Referred / Not useful. */
    public boolean isDue(Contact c) {
        return c.getNextFollowUp() != null && !c.getNextFollowUp().isAfter(today())
                && !Contact.CLOSED_STATUSES.contains(c.getStatus());
    }

    /** The owner's follow-ups that are due (the status bar). */
    public long countDue(Long ownerUserId) {
        return contacts.countDue(ownerUserId, today());
    }

    /**
     * The owner's contacts matching every given filter (null / blank = any), due ones first, then the newest.
     * q: part of the name, role, company, e-mail, phone or notes (any case; "98765 43210" also finds "+919876543210").
     */
    @Transactional(readOnly = true)
    public List<Contact> search(Long ownerUserId, String q, String company, Long jobId, String status, boolean dueOnly) {
        String like = Text.blank(q) ? null : "%" + escapeLike(q.strip().toLowerCase(Locale.ROOT)) + "%";
        // "098765 43210" / "0091 98765 43210": the trunk 0 / 00 is not stored ("+919876543210")
        String digits = Text.blank(q) ? "" : q.replaceAll("\\D", "").replaceFirst("^0+", "");
        String digitsLike = !Text.blank(q) && q.strip().matches("[+0-9()\\-.\\s]+") && digits.length() >= 3 ? "%" + digits + "%" : null;
        String key = Text.blank(company) ? "" : IngestService.companyKey(company);
        String st = Text.blank(status) ? null : status(status);
        List<Contact> found = contacts.search(ownerUserId, like, digitsLike, key.isEmpty() ? null : key, jobId, st, dueOnly, today());
        return found.stream().sorted(order()).toList();
    }

    /** One name per company among the owner's contacts, A to Z (the company filter: always what is there now). */
    @Transactional(readOnly = true)
    public List<String> companyNames(Long ownerUserId) {
        return sortedNames(contacts.companyNames(ownerUserId));
    }

    @Transactional(readOnly = true)
    public List<Contact> all(Long ownerUserId) {
        return contacts.findByOwnerUserId(ownerUserId).stream().sorted(order()).toList();
    }

    /** Due first, then the newest. */
    private Comparator<Contact> order() {
        return Comparator.comparing((Contact c) -> !isDue(c))
                .thenComparing(Contact::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(Contact::getId, Comparator.nullsLast(Comparator.reverseOrder()));
    }

    /** Number of the owner's contacts per job id (one query for a whole page of jobs); jobs without contacts are left out. */
    public Map<Long, Integer> countByJobIds(Long ownerUserId, Collection<Long> jobIds) {
        Map<Long, Integer> out = new HashMap<>();
        if (jobIds == null || jobIds.isEmpty()) return out;
        for (Object[] row : contacts.countByJobIds(ownerUserId, jobIds)) out.put((Long) row[0], ((Number) row[1]).intValue());
        return out;
    }

    /** The user's own status of each job (one query); a job the user never changed is NEW. */
    public Map<Long, JobStatus> jobStatuses(Long userId, Collection<Long> jobIds) {
        Map<Long, JobStatus> out = new HashMap<>();
        if (jobIds == null || jobIds.isEmpty()) return out;
        for (Object[] row : contacts.jobStatuses(userId, jobIds)) out.put((Long) row[0], (JobStatus) row[1]);
        for (Long id : jobIds) out.putIfAbsent(id, JobStatus.NEW);
        return out;
    }

    static List<String> sortedNames(List<String> names) {
        return names.stream().filter(Objects::nonNull).sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    // ------------------------------------------------------------------ changing (the dashboard)

    /** A contact the user types in (PRIVATE). Fields as in the API; IllegalArgumentException with a plain message when something is wrong. */
    @Transactional
    public Contact create(Long ownerUserId, Map<String, Object> body) {
        Contact c = new Contact();
        c.setOwnerUserId(ownerUserId);
        c.setVisibility(ContactVisibility.PRIVATE);
        c.setSource(Contact.SOURCE_MANUAL);
        apply(c, body == null ? Map.of() : body, true);
        Instant now = clock.instant();
        c.setCreatedAt(now);
        c.setUpdatedAt(now);
        return contacts.save(c);
    }

    /**
     * Changes the fields present in the body of one of the owner's contacts (null or "" clears a field; "jobId": null
     * unlinks the job). {"contactedNow": true}: last contacted = now, "To contact" becomes "Contacted", and the next
     * follow-up moves to today + 7 days when it was empty or has come.
     * Changing what the HR directory shows (name, role, company, e-mail, phone, LinkedIn) of a PUBLIC contact sends it
     * back to the admin for approval, so the directory only ever shows approved details.
     *
     * @return empty when the owner has no contact with this id
     */
    @Transactional
    public Optional<Contact> update(Long ownerUserId, Long id, Map<String, Object> body) {
        Optional<Contact> found = contacts.findByIdAndOwnerUserId(id, ownerUserId);
        if (found.isEmpty()) return found;
        Contact c = found.get();
        List<String> sharedBefore = sharedFields(c);
        apply(c, body == null ? Map.of() : body, false);
        askForApprovalAgainIfSharedFieldsChanged(c, sharedBefore);
        c.setUpdatedAt(clock.instant());
        return Optional.of(contacts.save(c));
    }

    /** @return false when the owner has no contact with this id */
    @Transactional
    public boolean delete(Long ownerUserId, Long id) {
        Optional<Contact> found = contacts.findByIdAndOwnerUserId(id, ownerUserId);
        if (found.isEmpty()) return false;
        contacts.delete(found.get());
        return true;
    }

    /** The fields the HR directory shows (see HrDirectoryService). */
    private static List<String> sharedFields(Contact c) {
        return Arrays.asList(c.getName(), c.getRole(), c.getCompany(), c.getEmail(), c.getPhone(), c.getLinkedinUrl());
    }

    /**
     * The HR directory only ever shows details the admin approved: when what it shows of a PUBLIC contact changed
     * (typed by its owner, or found in a new post), the contact goes back to the admin's list of suggestions.
     */
    private static void askForApprovalAgainIfSharedFieldsChanged(Contact c, List<String> sharedBefore) {
        if (c.getVisibility() != ContactVisibility.PUBLIC || sharedFields(c).equals(sharedBefore)) return;
        c.setVisibility(ContactVisibility.SUGGESTED);
        c.setApprovedAt(null);
        c.setApprovedBy(null);
    }

    /** Only the admin's decision (HrDirectoryService.setVisibility) makes a contact PUBLIC: a captured one is at most SUGGESTED. */
    private static ContactVisibility capturedVisibility(ContactVisibility wanted) {
        if (wanted == ContactVisibility.SUGGESTED || wanted == ContactVisibility.PUBLIC) return ContactVisibility.SUGGESTED;
        return ContactVisibility.PRIVATE;
    }

    private void apply(Contact c, Map<String, Object> b, boolean create) {
        if (b.containsKey("name")) c.setName(limited(b, "name", "Name", 200));
        if (b.containsKey("role")) c.setRole(limited(b, "role", "Role", 200));
        if (b.containsKey("company")) setCompany(c, limited(b, "company", "Company", 200));
        if (b.containsKey("email")) {
            String v = text(b, "email", "E-mail");
            String n = Text.blank(v) ? null : ContactFormat.normalizeEmail(v);
            if (!Text.blank(v) && n == null) throw new IllegalArgumentException("That e-mail address does not look right");
            c.setEmail(n);
        }
        if (b.containsKey("phone")) {
            String v = text(b, "phone", "Phone");
            String n = Text.blank(v) ? null : ContactFormat.normalizePhone(v);
            if (!Text.blank(v) && n == null) {
                throw new IllegalArgumentException("That phone number does not look right: use 7 to 15 digits, "
                        + "e.g. 98765 43210 for an Indian mobile or +1 415 555 0100 with the country code");
            }
            c.setPhone(n);
        }
        if (b.containsKey("linkedinUrl")) {
            String v = text(b, "linkedinUrl", "LinkedIn link");
            String n = Text.blank(v) ? null : ContactFormat.canonicalLinkedin(v);
            if (!Text.blank(v) && n == null) {
                throw new IllegalArgumentException("The LinkedIn link must be a profile link, like https://www.linkedin.com/in/name");
            }
            c.setLinkedinUrl(n);
        }
        if (b.containsKey("notes")) c.setNotes(limited(b, "notes", "Notes", 2000));
        if (b.containsKey("status")) {
            String v = text(b, "status", "Status");
            c.setStatus(Text.blank(v) && create ? Contact.TO_CONTACT : status(v));
        }
        if (create && Text.blank(c.getStatus())) c.setStatus(Contact.TO_CONTACT);
        if (b.containsKey("jobId")) c.setJobId(jobId(b.get("jobId")));
        if (b.containsKey("nextFollowUp")) c.setNextFollowUp(date(b.get("nextFollowUp")));
        if (Boolean.TRUE.equals(b.get("contactedNow")) || "true".equals(b.get("contactedNow"))) contactedNow(c);

        // A contact for a job is at that job's company unless you typed another one
        if (c.getJobId() != null && Text.blank(c.getCompany())) {
            jobs.findById(c.getJobId()).map(Job::getCompany).filter(s -> !Text.blank(s))
                    .ifPresent(s -> setCompany(c, Text.cut(s, 200)));
        }
        if (Text.blank(c.getName()) && c.getEmail() == null && c.getPhone() == null && c.getLinkedinUrl() == null) {
            throw new IllegalArgumentException("Give at least a name, an e-mail, a phone number or a LinkedIn link");
        }
    }

    private void contactedNow(Contact c) {
        c.setLastContactedAt(clock.instant());
        if (Text.blank(c.getStatus()) || Contact.TO_CONTACT.equals(c.getStatus())) c.setStatus(Contact.CONTACTED);
        LocalDate today = today();
        // A follow-up that is empty or has come (it is done now) moves a week ahead; a later one you set stays
        if (c.getNextFollowUp() == null || !c.getNextFollowUp().isAfter(today)) c.setNextFollowUp(today.plusDays(FOLLOW_UP_DAYS));
    }

    static void setCompany(Contact c, String company) {
        c.setCompany(company);
        String key = company == null ? "" : IngestService.companyKey(company);
        c.setCompanyKey(key.isEmpty() ? null : Text.cut(key, 200));
    }

    /** The status as stored ("contacted" -> "Contacted"); IllegalArgumentException for anything else. */
    static String status(String v) {
        if (v != null) {
            for (String s : Contact.STATUSES) if (s.equalsIgnoreCase(v.strip())) return s;
        }
        throw new IllegalArgumentException("Status must be one of: " + String.join(", ", Contact.STATUSES));
    }

    private Long jobId(Object v) {
        if (v == null || (v instanceof String s && s.isBlank())) return null;
        long id;
        if (v instanceof Integer || v instanceof Long || v instanceof Short) id = ((Number) v).longValue();
        else if (v instanceof String s && s.strip().matches("\\d{1,18}")) id = Long.parseLong(s.strip());
        else throw new IllegalArgumentException("jobId must be a job number");
        if (!jobs.existsById(id)) throw new IllegalArgumentException("Job " + id + " was not found");
        return id;
    }

    private static LocalDate date(Object v) {
        if (v == null || (v instanceof String s && s.isBlank())) return null;
        try {
            if (v instanceof String s && s.strip().matches("\\d{4}-\\d{2}-\\d{2}")) return LocalDate.parse(s.strip());
        } catch (DateTimeParseException e) {
            // reported below
        }
        throw new IllegalArgumentException("The follow-up date must be a date like 2026-12-31");
    }

    /** Text of a field (numbers are accepted as text, e.g. a phone number). */
    private static String text(Map<String, Object> b, String key, String label) {
        Object v = b.get(key);
        if (v == null) return null;
        if (v instanceof String s) return s.strip();
        if (v instanceof Number || v instanceof Boolean) return String.valueOf(v);
        throw new IllegalArgumentException(label + " must be text");
    }

    /** Text of at most max characters, or null when blank. */
    private static String limited(Map<String, Object> b, String key, String label, int max) {
        String v = text(b, key, label);
        if (Text.blank(v)) return null;
        if (v.length() > max) throw new IllegalArgumentException(label + " is too long (at most " + max + " characters)");
        return v;
    }

    static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    // ------------------------------------------------------------------ captured contacts (posts, e-mails)

    /**
     * Saves a contact found in a job post or a recruiter e-mail for its owner (candidate.getOwnerUserId()). When the
     * owner already has the same person (same e-mail, phone or LinkedIn link), only its blank fields are filled in (what
     * the owner typed is never overwritten; status, notes and visibility stay) and its job is set if it had none; a
     * PUBLIC contact that gets a new detail this way waits for the admin's approval again.
     * Otherwise the candidate is saved as "To contact", SUGGESTED when the candidate asks for it (or for PUBLIC: only
     * the admin publishes), else PRIVATE.
     * Values are normalised here (an unusable e-mail / phone / link is dropped, long text is cut).
     *
     * @return the saved contact, or null when the candidate has no owner, or no name, e-mail, phone or LinkedIn link
     */
    public synchronized Contact upsertCaptured(Contact candidate) {
        if (candidate == null || candidate.getOwnerUserId() == null) return null;
        return tx.execute(s -> upsert(candidate));
    }

    private Contact upsert(Contact cand) {
        String email = ContactFormat.normalizeEmail(cand.getEmail());
        String phone = ContactFormat.normalizePhone(cand.getPhone());
        String linkedin = ContactFormat.canonicalLinkedin(cand.getLinkedinUrl());
        String name = cut(cand.getName(), 200);
        String role = cut(cand.getRole(), 200);
        String company = cut(cand.getCompany(), 200);
        String detail = cut(cand.getSourceDetail(), 300);
        Long jobId = cand.getJobId() != null && jobs.existsById(cand.getJobId()) ? cand.getJobId() : null;
        if (name == null && email == null && phone == null && linkedin == null) return null;

        Optional<Contact> found = findSamePerson(cand.getOwnerUserId(), email, phone, linkedin, name);
        Instant now = clock.instant();
        Contact c = found.orElseGet(Contact::new);
        List<String> sharedBefore = sharedFields(c);
        if (found.isPresent()) {
            if (Text.blank(c.getName()) && name != null) c.setName(name);
            if (Text.blank(c.getRole()) && role != null) c.setRole(role);
            if (Text.blank(c.getCompany()) && company != null) setCompany(c, company);
            if (Text.blank(c.getEmail()) && email != null) c.setEmail(email);
            if (Text.blank(c.getPhone()) && phone != null) c.setPhone(phone);
            if (Text.blank(c.getLinkedinUrl()) && linkedin != null) c.setLinkedinUrl(linkedin);
            if (Text.blank(c.getSourceDetail()) && detail != null) c.setSourceDetail(detail);
            if (c.getNextFollowUp() == null && cand.getNextFollowUp() != null) c.setNextFollowUp(cand.getNextFollowUp());
            if (c.getJobId() == null && jobId != null) c.setJobId(jobId);
        } else {
            c.setOwnerUserId(cand.getOwnerUserId());
            c.setVisibility(capturedVisibility(cand.getVisibility()));
            c.setName(name);
            c.setRole(role);
            setCompany(c, company);
            c.setEmail(email);
            c.setPhone(phone);
            c.setLinkedinUrl(linkedin);
            c.setNotes(cut(cand.getNotes(), 2000));
            c.setStatus(Contact.TO_CONTACT);
            String src = cand.getSource();
            c.setSource(Contact.SOURCE_EMAIL.equals(src) || Contact.SOURCE_MANUAL.equals(src) ? src : Contact.SOURCE_POST);
            c.setSourceDetail(detail);
            c.setJobId(jobId);
            c.setNextFollowUp(cand.getNextFollowUp());
            c.setCreatedAt(now);
        }
        if (c.getJobId() != null && Text.blank(c.getCompany())) {
            jobs.findById(c.getJobId()).map(Job::getCompany).filter(x -> !Text.blank(x)).ifPresent(x -> setCompany(c, cut(x, 200)));
        }
        askForApprovalAgainIfSharedFieldsChanged(c, sharedBefore);   // a new contact is never PUBLIC: nothing to do
        c.setUpdatedAt(now);
        return contacts.save(c);
    }

    /**
     * The owner's contact that is the same person, if any. A shared mailbox or phone (hr@..., a switchboard) can belong
     * to several people: an e-mail / phone match counts only when the names fit, otherwise it is someone else.
     * A LinkedIn profile is always one person. The values must already be normalised (ContactFormat).
     */
    Optional<Contact> findSamePerson(Long ownerUserId, String email, String phone, String linkedin, String name) {
        if (email != null) {
            Optional<Contact> byEmail = samePerson(contacts.findByOwnerUserIdAndEmailIgnoreCaseOrderByIdAsc(ownerUserId, email), name);
            if (byEmail.isPresent()) return byEmail;
        }
        if (phone != null) {
            Optional<Contact> byPhone = samePerson(contacts.findByOwnerUserIdAndPhoneOrderByIdAsc(ownerUserId, phone), name);
            if (byPhone.isPresent()) return byPhone;
        }
        if (linkedin != null) return contacts.findFirstByOwnerUserIdAndLinkedinUrl(ownerUserId, linkedin);
        return Optional.empty();
    }

    private static String cut(String s, int max) {
        return Text.blank(s) ? null : Text.cut(s.strip(), max);
    }

    private static Optional<Contact> samePerson(List<Contact> candidates, String name) {
        return candidates.stream().filter(c -> sameName(c.getName(), name)).findFirst();
    }

    /** Words that do not tell people apart. */
    private static final Set<String> NOT_NAMES = Set.of("mr", "mrs", "ms", "miss", "dr", "sir", "madam", "shri", "smt",
            "hr", "team", "recruiter", "recruitment", "talent", "acquisition", "hiring", "manager", "desk");

    /**
     * True when two names can be the same person: one is empty, or they share a word ("Ravi" / "Ravi Kumar",
     * "R. Sharma" / "Rahul Sharma"). "Priya" and "Rahul" sharing hr@acme.com are two people.
     */
    static boolean sameName(String a, String b) {
        if (Text.blank(a) || Text.blank(b)) return true;
        Set<String> x = nameWords(a);
        Set<String> y = nameWords(b);
        if (x.isEmpty() || y.isEmpty()) {
            return a.strip().replaceAll("\\s+", " ").equalsIgnoreCase(b.strip().replaceAll("\\s+", " "));
        }
        for (String w : x) if (y.contains(w)) return true;
        return false;
    }

    private static Set<String> nameWords(String s) {
        Set<String> out = new HashSet<>();
        for (String w : s.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (w.length() >= 2 && !NOT_NAMES.contains(w)) out.add(w);
        }
        return out;
    }
}
