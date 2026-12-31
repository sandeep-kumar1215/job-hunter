package com.jobhunter.companies;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.contacts.Contact;
import com.jobhunter.contacts.ContactVisibility;
import com.jobhunter.contacts.WorkbookContactImport;
import com.jobhunter.model.Company;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.service.CompanyService;
import com.jobhunter.util.Text;

/**
 * The admin's import of a companies file (Admin → Companies): adds the companies that are new, completes the ones the
 * app already knows (their name, job system and feed stay as they are: CompanyMatcher says which is which) and hands
 * the file's HR contacts to WorkbookContactImport, where they wait for the admin's approval. The file is read here, on
 * this computer; nothing of it is sent anywhere. Importing the same file again changes nothing.
 * <p>
 * The sheet keeps changing, so an import also finds what an earlier file brought and this one no longer has: the
 * companies an import added, and the admin's workbook contacts. What happens to them is the admin's choice (default:
 * keep them). Companies are never deleted, only no longer read (Company.enabled, the Read switch, which turns them back
 * on); hand-added companies and contacts are never touched. Every import is noted in a short history (CompanyImportRecord).
 * <p>
 * A preview runs the very same import inside a transaction that is rolled back at the end, so it counts exactly what
 * the import would do and saves nothing.
 */
@Service
public class CompanyImportService {

    /** Company.lists of the companies an import adds (next to "salesforce", "sde", "feeds" and "added"). */
    static final String WORKBOOK_LIST = "workbook";
    /** At most this many "matched under another name" lines go back to the page. */
    static final int MAX_LISTED_MATCHES = 100;
    /** At most this many names of each group (new, updated, unchanged, missing) go back to the page. */
    static final int MAX_LISTED_NAMES = 50;
    /** How many imports the history keeps. */
    static final int HISTORY_SIZE = 50;
    private static final int MAX_FILE_NAME = 200;
    /** CompanyImportRecord.failure holds at most this much. */
    static final int MAX_FAILURE = 500;

    /** What to do with the companies that an earlier file added and this one no longer has. */
    public enum MissingCompanies { KEEP, STOP_READING }

    /** What to do with the admin's workbook contacts that this file no longer has. */
    public enum MissingContacts { KEEP, WITHDRAW_SUGGESTED, WITHDRAW_ALL }

    /** The admin's choices for the rows the file no longer has. */
    public record Choices(MissingCompanies companies, MissingContacts contacts) {
        public static final Choices KEEP_ALL = new Choices(MissingCompanies.KEEP, MissingContacts.KEEP);

        /** "stop_reading", "withdraw_all", ... (null or blank = KEEP). */
        public static Choices of(String companies, String contacts) {
            return new Choices(choice(MissingCompanies.class, companies), choice(MissingContacts.class, contacts));
        }
    }

    /** Who imports which file: for the history (the file's name only, never its contents). */
    public record Upload(String fileName, Long adminUserId, String adminName) {}

    /**
     * The companies of the file: added, updated (something filled in), unchanged; careersPages and linkedinPages: rows
     * with a real careers page / LinkedIn page; readersFound: companies whose job system shows in the careers address.
     * missing: companies an earlier file added that this one no longer has (missingRead: of them, still read);
     * stoppedReading: missing companies the import switched off.
     */
    public record CompanyCounts(int inFile, int added, int updated, int unchanged, int careersPages, int linkedinPages,
                                int readersFound, int missing, int missingRead, int stoppedReading) {}

    /**
     * The HR contacts of the file (team inboxes and people); notUsable: e-mail or LinkedIn profile did not pass the
     * checks; changesWaiting: approved contacts the file changes, waiting for the admin. missing: the admin's workbook
     * contacts this file no longer has (missingWaiting not approved yet, missingApproved in the HR directory); withdrawn,
     * madePrivate, keptInUse: what the admin's choice did with them.
     */
    public record ContactCounts(int inFile, int added, int updated, int unchanged, int notUsable, int changesWaiting,
                                int missing, int missingWaiting, int missingApproved, int withdrawn, int madePrivate,
                                int keptInUse) {}

    /** Some rows of the preview: how many, and the first MAX_LISTED_NAMES of them ("Acme: industry, LinkedIn page"). */
    public record Group(int count, List<String> names) {}

    /** The rows of one table by what the import does with them. changesWaiting: for approved contacts only. */
    public record Groups(Group added, Group updated, Group unchanged, Group missing, Group changesWaiting) {}

    /**
     * What an import did, or for a preview would do. matchedUnderOtherName: "TCS → Tata Consultancy Services (...)";
     * tables: what was read from the file; leftOut: sheets that were not read, with the reason.
     */
    public record ImportResult(boolean preview, CompanyCounts companies, ContactCounts contacts, int rowsWithoutName,
                               List<String> matchedUnderOtherName, Groups companyGroups, Groups contactGroups,
                               List<String> tables, List<String> leftOut, MissingCompanies missingCompanies,
                               MissingContacts missingContacts) {}

    /** One import of the history, as Admin → Companies shows it; failure: why a folder file was not imported (else null). */
    public record HistoryEntry(Instant importedAt, String fileName, String adminName, int companiesInFile,
                               int companiesAdded, int companiesUpdated, int companiesMissing, int companiesStopped,
                               int contactsInFile, int contactsAdded, int contactsUpdated, int contactsChangesWaiting,
                               int contactsMissing, int contactsWithdrawn, String missingCompanies, String missingContacts,
                               String failure) {}

    private final CompanyRepository companies;
    private final CompanyService companyService;
    private final CompanyDiscovery discovery;
    private final WorkbookContactImport contactImport;
    private final CompanyImportRecordRepository history;
    private final TransactionTemplate tx;

    public CompanyImportService(CompanyRepository companies, CompanyService companyService, CompanyDiscovery discovery,
                                WorkbookContactImport contactImport, CompanyImportRecordRepository history,
                                PlatformTransactionManager txManager) {
        this.companies = companies;
        this.companyService = companyService;
        this.discovery = discovery;
        this.contactImport = contactImport;
        this.history = history;
        this.tx = new TransactionTemplate(txManager);
    }

    /** Imports a file for the admin (the owner of its HR contacts), keeping every missing row; preview = count only. */
    public ImportResult importWorkbook(byte[] bytes, Long adminUserId, boolean preview) {
        return importFile(bytes, new Upload(null, adminUserId, null), preview, Choices.KEEP_ALL);
    }

    /**
     * Imports an .xlsx or CSV file for the admin (the owner of its HR contacts); preview = count only, save nothing.
     *
     * @throws IllegalArgumentException when the file is not a companies file (the message says why)
     */
    public ImportResult importFile(byte[] bytes, Upload upload, boolean preview, Choices choices) {
        CompanyWorkbook.Rows rows = CompanyWorkbook.read(bytes);        // a wrong file fails here, before any change
        ImportResult result = tx.execute(status -> {
            ImportResult done = importRows(rows, upload.adminUserId(), preview, choices);
            if (preview) status.setRollbackOnly();
            else remember(upload, done);
            return done;
        });
        if (!preview) companyService.reindex();     // the job list finds a job's company in this index
        return result;
    }

    /** The last imports, the newest first. */
    public List<HistoryEntry> history() {
        List<HistoryEntry> entries = new ArrayList<>();
        for (CompanyImportRecord r : history.findAllByOrderByIdDesc()) {
            entries.add(new HistoryEntry(r.getImportedAt(), r.getFileName(), r.getAdminName(), r.getCompaniesInFile(),
                    r.getCompaniesAdded(), r.getCompaniesUpdated(), r.getCompaniesMissing(), r.getCompaniesStopped(),
                    r.getContactsInFile(), r.getContactsAdded(), r.getContactsUpdated(), r.getContactsChangesWaiting(),
                    r.getContactsMissing(), r.getContactsWithdrawn(), r.getMissingCompaniesChoice(), r.getMissingContactsChoice(),
                    r.getFailure()));
        }
        return entries;
    }

    /** Notes a file that could not be imported (from the import folder), with the reason, in the history. */
    public void rememberFailure(Upload upload, String reason) {
        CompanyImportRecord r = newRecord(upload);
        r.setFailure(Text.cut(Text.firstNonBlank(reason, "Unknown error"), MAX_FAILURE));
        tx.executeWithoutResult(status -> keep(r));
    }

    private ImportResult importRows(CompanyWorkbook.Rows rows, Long adminUserId, boolean preview, Choices choices) {
        List<Company> known = companies.findAll();
        CompanyMatcher matcher = new CompanyMatcher(known, rows.companies());
        CompanyTally tally = new CompanyTally();
        Map<String, String> storedNames = new HashMap<>();   // a name in the file (lower case) -> the stored company's name
        Set<Long> inFile = new HashSet<>();
        for (CompanyWorkbook.CompanyRow row : rows.companies()) {
            Company company = importCompany(row, matcher, tally);
            storedNames.put(lower(row.name()), company.getName());
            inFile.add(company.getId());
        }
        // A file without companies says nothing about them: none of them is missing
        List<Company> missing = rows.companies().isEmpty() ? List.of() : missingCompanies(known, inFile);
        tally.noteMissing(missing);
        int stopped = choices.companies() == MissingCompanies.STOP_READING ? stopReading(missing) : 0;
        if (rows.companies().isEmpty()) storedNames = knownNames(known, rows.contacts());
        ContactOutcome contacts = importContacts(rows.contacts(), storedNames, adminUserId, choices.contacts());
        return new ImportResult(preview, tally.counts(rows.companies().size(), stopped), contacts.counts(),
                rows.rowsWithoutName(), tally.otherNames, tally.groups(), contacts.groups(), rows.tables(), rows.leftOut(),
                choices.companies(), choices.contacts());
    }

    // ------------------------------------------------------------------ companies

    private Company importCompany(CompanyWorkbook.CompanyRow row, CompanyMatcher matcher, CompanyTally tally) {
        if (row.careersUrl() != null) tally.careersPages++;
        if (row.linkedinUrl() != null) tally.linkedinPages++;
        Optional<CompanyMatcher.Match> match = matcher.find(row);
        if (match.isEmpty()) return addCompany(row, matcher, tally);
        Company known = match.get().company();
        matcher.take(known);
        if (match.get().how() != CompanyMatcher.How.NAME) tally.noteOtherName(row.name(), known.getName(), match.get().how());
        List<String> changed = completeCompany(known, row);
        if (discovery.recogniseFromAddress(known)) {
            tally.readersFound++;
            changed.add("job system");
        }
        if (changed.isEmpty()) {
            tally.unchanged.add(known.getName());
            return known;
        }
        tally.updated.add(known.getName() + ": " + String.join(", ", changed));
        return companies.save(known);
    }

    private Company addCompany(CompanyWorkbook.CompanyRow row, CompanyMatcher matcher, CompanyTally tally) {
        Company c = new Company();
        c.setName(row.name());
        c.setCareersUrl(row.careersUrl());
        c.setLinkedinUrl(row.linkedinUrl());
        c.setIndustry(row.industry());
        c.setListSource(row.listSource());
        c.setLists(WORKBOOK_LIST);
        c.setEnabled(true);
        if (discovery.recogniseFromAddress(c)) tally.readersFound++;
        Company saved = companies.save(c);
        matcher.add(saved);
        matcher.take(saved);
        tally.added.add(saved.getName());
        return saved;
    }

    /**
     * Fills in what a known company lacks: the careers page only when it has none (the one there may be a verified
     * feed's search page); the LinkedIn page, industry and list source as the file has them.
     *
     * @return what changed ("LinkedIn page", "industry", ...); empty when nothing did
     */
    static List<String> completeCompany(Company known, CompanyWorkbook.CompanyRow row) {
        List<String> changed = new ArrayList<>();
        if (Text.blank(known.getCareersUrl()) && row.careersUrl() != null) {
            known.setCareersUrl(row.careersUrl());
            changed.add("careers page");
        }
        if (row.linkedinUrl() != null && !row.linkedinUrl().equals(known.getLinkedinUrl())) {
            known.setLinkedinUrl(row.linkedinUrl());
            changed.add("LinkedIn page");
        }
        if (row.industry() != null && !row.industry().equals(known.getIndustry())) {
            known.setIndustry(row.industry());
            changed.add("industry");
        }
        if (row.listSource() != null && !row.listSource().equals(known.getListSource())) {
            known.setListSource(row.listSource());
            changed.add("list source");
        }
        return changed;
    }

    /** The companies an earlier import added (Company.lists has "workbook") that no row of this file is about. */
    private static List<Company> missingCompanies(List<Company> known, Set<Long> inFile) {
        List<Company> missing = new ArrayList<>();
        for (Company c : known) if (isFromWorkbook(c) && !inFile.contains(c.getId())) missing.add(c);
        return missing;
    }

    static boolean isFromWorkbook(Company c) {
        if (Text.blank(c.getLists())) return false;
        for (String list : c.getLists().split("[,;\\s]+")) if (list.equalsIgnoreCase(WORKBOOK_LIST)) return true;
        return false;
    }

    /**
     * "Stop reading their jobs": the refresh no longer reads them (the Read switch turns them back on). Nothing is
     * deleted: the company stays in the directory, and its jobs stay, also the ones people saved or applied to.
     */
    private int stopReading(List<Company> missing) {
        int stopped = 0;
        for (Company c : missing) {
            if (!c.isEnabled()) continue;
            c.setEnabled(false);
            companies.save(c);
            stopped++;
        }
        return stopped;
    }

    /** For a file with HR contacts only: each company name in it -> the name of the known company it is about. */
    private static Map<String, String> knownNames(List<Company> known, List<CompanyWorkbook.ContactRow> rows) {
        CompanyMatcher matcher = new CompanyMatcher(known, List.of());
        Map<String, String> names = new HashMap<>();
        for (CompanyWorkbook.ContactRow row : rows) {
            Optional<CompanyMatcher.Match> match = matcher.find(new CompanyWorkbook.CompanyRow(row.rowNumber(), row.company(),
                    null, null, null, null));
            match.ifPresent(found -> names.putIfAbsent(lower(row.company()), found.company().getName()));
        }
        return names;
    }

    // ------------------------------------------------------------------ HR contacts

    /** Each row's team inbox and HR person, under the stored company's name (the same name the Companies tab shows). */
    private ContactOutcome importContacts(List<CompanyWorkbook.ContactRow> rows, Map<String, String> storedNames,
                                          Long adminUserId, MissingContacts choice) {
        List<WorkbookContactImport.Inbox> inboxes = new ArrayList<>();
        List<WorkbookContactImport.Person> people = new ArrayList<>();
        for (CompanyWorkbook.ContactRow row : rows) {
            String company = storedNames.getOrDefault(lower(row.company()), row.company());
            if (row.inbox() != null) {
                inboxes.add(new WorkbookContactImport.Inbox(company, row.inbox(), row.emailSource(), row.emailSourceUrl(),
                        row.rowNumber()));
            }
            if (row.personName() != null || row.personLinkedinUrl() != null) {
                people.add(new WorkbookContactImport.Person(company, row.personName(), row.personLinkedinUrl(), row.rowNumber()));
            }
        }
        ContactTally tally = new ContactTally();
        WorkbookContactImport.Session session = contactImport.begin(adminUserId, inboxes, people);
        // Row by row, as the sheet has them: a row's inbox, then its person
        int nextPerson = 0;
        int nextInbox = 0;
        for (CompanyWorkbook.ContactRow row : rows) {
            if (row.inbox() != null) tally.count(contactImport.importInbox(session, inboxes.get(nextInbox++)));
            if (row.personName() != null || row.personLinkedinUrl() != null) {
                tally.count(contactImport.importPerson(session, people.get(nextPerson++)));
            }
        }
        if (rows.isEmpty()) return new ContactOutcome(tally, null);    // a file without contacts: none is missing
        List<Contact> missing = contactImport.missing(session);
        tally.noteMissing(missing);
        WorkbookContactImport.Withdrawal done = switch (choice) {
            case KEEP -> new WorkbookContactImport.Withdrawal(0, 0, 0);
            case WITHDRAW_SUGGESTED -> contactImport.withdraw(missing, false, adminUserId);
            case WITHDRAW_ALL -> contactImport.withdraw(missing, true, adminUserId);
        };
        return new ContactOutcome(tally, done);
    }

    private static String lower(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ the history

    /** Notes a finished import and keeps only the last HISTORY_SIZE. */
    private void remember(Upload upload, ImportResult done) {
        CompanyImportRecord r = newRecord(upload);
        CompanyCounts co = done.companies();
        r.setCompaniesInFile(co.inFile());
        r.setCompaniesAdded(co.added());
        r.setCompaniesUpdated(co.updated());
        r.setCompaniesUnchanged(co.unchanged());
        r.setCompaniesMissing(co.missing());
        r.setCompaniesStopped(co.stoppedReading());
        ContactCounts ct = done.contacts();
        r.setContactsInFile(ct.inFile());
        r.setContactsAdded(ct.added());
        r.setContactsUpdated(ct.updated());
        r.setContactsUnchanged(ct.unchanged());
        r.setContactsNotUsable(ct.notUsable());
        r.setContactsChangesWaiting(ct.changesWaiting());
        r.setContactsMissing(ct.missing());
        r.setContactsWithdrawn(ct.withdrawn() + ct.madePrivate());
        r.setMissingCompaniesChoice(done.missingCompanies().name());
        r.setMissingContactsChoice(done.missingContacts().name());
        keep(r);
    }

    /** A history row with the date, the file's name and the admin. */
    private static CompanyImportRecord newRecord(Upload upload) {
        CompanyImportRecord r = new CompanyImportRecord();
        r.setImportedAt(Instant.now());
        r.setFileName(fileName(upload.fileName()));
        r.setAdminUserId(upload.adminUserId());
        r.setAdminName(upload.adminName() == null ? null : Text.cut(upload.adminName(), MAX_FILE_NAME));
        return r;
    }

    /** Saves a history row and keeps only the last HISTORY_SIZE. */
    private void keep(CompanyImportRecord r) {
        history.save(r);
        List<CompanyImportRecord> all = history.findAllByOrderByIdDesc();
        if (all.size() > HISTORY_SIZE) history.deleteAll(all.subList(HISTORY_SIZE, all.size()));
    }

    /** "C:\\Users\\me\\India-Tech-Hiring.xlsx" -> "India-Tech-Hiring.xlsx", cut to fit; null when there is none. */
    static String fileName(String raw) {
        if (Text.blank(raw)) return null;
        String name = raw.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).strip();
        return name.isEmpty() ? null : Text.cut(name, MAX_FILE_NAME);
    }

    private static <E extends Enum<E>> E choice(Class<E> type, String value) {
        if (Text.blank(value)) return type.getEnumConstants()[0];
        String wanted = value.strip().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (E each : type.getEnumConstants()) if (each.name().equals(wanted)) return each;
        List<String> names = new ArrayList<>();
        for (E each : type.getEnumConstants()) names.add(each.name());
        throw new IllegalArgumentException("Choose one of " + String.join(", ", names) + " (not \"" + value.strip() + "\")");
    }

    // ------------------------------------------------------------------ counting

    /** A group's count and its first names. */
    private static final class Names {
        private int count;
        private final List<String> first = new ArrayList<>();

        void add(String name) {
            count++;
            if (first.size() < MAX_LISTED_NAMES) first.add(name);
        }

        Group group() {
            return new Group(count, List.copyOf(first));
        }
    }

    /** Counts the companies while they are imported. */
    private static final class CompanyTally {
        private final Names added = new Names();
        private final Names updated = new Names();
        private final Names unchanged = new Names();
        private final Names missing = new Names();
        private int missingRead;
        private int careersPages;
        private int linkedinPages;
        private int readersFound;
        private final List<String> otherNames = new ArrayList<>();

        void noteOtherName(String nameInFile, String storedName, CompanyMatcher.How how) {
            if (otherNames.size() < MAX_LISTED_MATCHES) otherNames.add(nameInFile + " → " + storedName + " (" + describe(how) + ")");
        }

        void noteMissing(List<Company> companies) {
            for (Company c : companies) {
                missing.add(c.getName());
                if (c.isEnabled()) missingRead++;
            }
        }

        CompanyCounts counts(int inFile, int stopped) {
            return new CompanyCounts(inFile, added.count, updated.count, unchanged.count, careersPages, linkedinPages,
                    readersFound, missing.count, missingRead, stopped);
        }

        Groups groups() {
            return new Groups(added.group(), updated.group(), unchanged.group(), missing.group(), new Names().group());
        }

        private static String describe(CompanyMatcher.How how) {
            return switch (how) {
                case NAME -> "same name";
                case LINKEDIN_PAGE -> "same LinkedIn page";
                case SIMILAR_NAME -> "same name without Pvt Ltd, Technologies, ...";
                case CAREERS_WEBSITE -> "same careers website";
            };
        }
    }

    /** Counts the HR contacts while they are imported. */
    private static final class ContactTally {
        private int inFile;
        private int notUsable;
        private final Names added = new Names();
        private final Names updated = new Names();
        private final Names unchanged = new Names();
        private final Names waiting = new Names();
        private final Names missing = new Names();
        private int missingWaiting;
        private int missingApproved;

        void count(WorkbookContactImport.Result result) {
            inFile++;
            String withFields = result.fields().isEmpty() ? result.label()
                    : result.label() + " (" + String.join(", ", result.fields()) + ")";
            switch (result.outcome()) {
                case ADDED -> added.add(result.label());
                case UPDATED -> updated.add(withFields);
                case UNCHANGED -> unchanged.add(result.label());
                case CHANGE_WAITING -> waiting.add(withFields);
                case NOT_USABLE -> notUsable++;
            }
        }

        void noteMissing(List<Contact> contacts) {
            for (Contact c : contacts) {
                missing.add(Text.firstNonBlank(c.getCompany(), "?") + ": " + Text.firstNonBlank(c.getName(), c.getEmail(),
                        c.getLinkedinUrl(), "?"));
                if (c.getVisibility() == ContactVisibility.PUBLIC) {
                    missingApproved++;
                } else {
                    missingWaiting++;
                }
            }
        }
    }

    /** The contacts' tally and what the choice for the missing ones did (null: nothing was missing). */
    private record ContactOutcome(ContactTally tally, WorkbookContactImport.Withdrawal done) {
        ContactCounts counts() {
            WorkbookContactImport.Withdrawal w = done == null ? new WorkbookContactImport.Withdrawal(0, 0, 0) : done;
            return new ContactCounts(tally.inFile, tally.added.count, tally.updated.count, tally.unchanged.count,
                    tally.notUsable, tally.waiting.count, tally.missing.count, tally.missingWaiting, tally.missingApproved,
                    w.deleted(), w.madePrivate(), w.keptInUse());
        }

        Groups groups() {
            return new Groups(tally.added.group(), tally.updated.group(), tally.unchanged.group(), tally.missing.group(),
                    tally.waiting.group());
        }
    }
}
