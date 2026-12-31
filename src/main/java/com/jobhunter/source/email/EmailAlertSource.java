package com.jobhunter.source.email;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.jobhunter.contacts.ContactCapture;
import com.jobhunter.model.ApplicationEvent;
import com.jobhunter.model.ApplicationEvent.Kind;
import com.jobhunter.model.MailAccount;
import com.jobhunter.model.ProcessedEmail;
import com.jobhunter.repo.MailAccountRepository;
import com.jobhunter.repo.ProcessedEmailRepository;
import com.jobhunter.service.ApplicationTracker;
import com.jobhunter.service.IngestService;
import com.jobhunter.service.MailAccountService;
import com.jobhunter.source.JobSource;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.SecretMask;
import com.jobhunter.util.Text;

import jakarta.mail.Address;
import jakarta.mail.FetchProfile;
import jakarta.mail.Folder;
import jakarta.mail.FolderClosedException;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.Store;
import jakarta.mail.StoreClosedException;
import jakarta.mail.UIDFolder;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.ReceivedDateTerm;

/**
 * Reads the mailboxes (read-only IMAP): job-alert e-mails become jobs of the shared catalogue; application e-mails
 * (applied / viewed / assessment / interview / rejected / offer) update the mailbox owner's applications.
 */
@Component
public class EmailAlertSource implements JobSource {

    private static final Logger log = LoggerFactory.getLogger(EmailAlertSource.class);
    static final int MAX_MESSAGES_PER_FOLDER = 800;
    /** A mail body is read up to this many characters: what matters in job and status mails is near the top. */
    static final int MAX_BODY_CHARS = 2_000_000;
    /** Naukri's batch confirmation: "You applied for 3 jobs on 16 Dec". */
    private static final Pattern NAUKRI_BATCH = Pattern.compile("(?i)^(?:(?:re|fwd?):\\s*)*you applied for (\\d{1,3}) jobs? on\\b");
    /** Where a portal's confirmation stops listing your application and starts recommending others. */
    private static final Pattern MORE_JOBS = Pattern.compile("(?i)similar jobs|jobs similar to|recommended jobs|you may also like|"
            + "more jobs for you|people also applied|jobs you may be interested in|other jobs");
    /** Applicant-system job links: their company slug helps when the sender's name is generic. */
    private static final Pattern ATS_LINK = Pattern.compile("(?i)^https?://(?:[a-z0-9-]+\\.)*(?:greenhouse\\.io|lever\\.co|ashbyhq\\.com|"
            + "workable\\.com|smartrecruiters\\.com|myworkdayjobs\\.com|taleo\\.net|keka\\.com|icims\\.com|zohorecruit\\.(?:com|in)|"
            + "darwinbox\\.(?:in|com)|freshteam\\.com|recruitee\\.com|breezy\\.hr|bamboohr\\.com|teamtailor\\.com)/");
    /** Bare links in a plain-text mail (after escaping): an escaped "<", ">" or quote next to a link is not part of it. */
    private static final Pattern BARE_URL = Pattern.compile("(https?://(?:(?!&gt;|&lt;|&quot;)[^\\s<>\"])+)");
    /** Career-site platforms: their alerts make links on any host count as jobs, so their sender must be proven. */
    private static final Set<String> CAREER_PLATFORMS = Set.of("successfactors", "phenom", "eightfold");
    /** iCloud Mail signs in with the part of the address before the @. */
    private static final Set<String> ICLOUD_DOMAINS = Set.of("icloud.com", "me.com", "mac.com");
    private static final Pattern DMARC_RESULT = Pattern.compile("(?i)(?:^|\\s)dmarc\\s*=\\s*([a-z]+)");
    private static final Pattern HEADER_FROM = Pattern.compile("(?i)(?:^|\\s)header\\.from\\s*=\\s*\"?<?([^\\s;\"<>]+)");
    private static final Pattern COMMENT = Pattern.compile("\\([^()]*\\)");

    /** What the receiving mail servers found when they checked the From domain (DMARC, RFC 7489 / RFC 8601). */
    enum Dmarc { PASS, FAIL, OTHER, ABSENT }

    /** Opens a folder by name (the mailbox, or a test's folders). */
    @FunctionalInterface
    interface Folders {
        Folder get(String name) throws MessagingException;
    }

    private final MailAccountService mail;
    private final MailAccountRepository accounts;
    private final ProcessedEmailRepository processed;
    private final ApplicationTracker tracker;
    /** Saves the sender of a trusted status mail as an HR contact (null when a test builds the source by hand). */
    private final ContactCapture contacts;

    public EmailAlertSource(MailAccountService mail, MailAccountRepository accounts, ProcessedEmailRepository processed,
                            ApplicationTracker tracker) {
        this(mail, accounts, processed, tracker, null);
    }

    @Autowired
    public EmailAlertSource(MailAccountService mail, MailAccountRepository accounts, ProcessedEmailRepository processed,
                            ApplicationTracker tracker, ContactCapture contacts) {
        this.mail = mail;
        this.accounts = accounts;
        this.processed = processed;
        this.tracker = tracker;
        this.contacts = contacts;
    }

    @Override public String name() { return "email-alerts"; }
    @Override public String description() {
        return "Your mailboxes: job alerts from 40+ platforms become jobs; application e-mails update the Applications tab";
    }
    @Override public boolean configured() { return !mail.enabled().isEmpty(); }
    @Override public String setupHint() { return "Add a mailbox in the Mailboxes tab (Gmail: use an app password)"; }

    @Override
    public List<RawJob> fetch() {
        List<RawJob> out = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        int tried = 0;
        for (MailAccount a : mail.enabled()) {
            // Before the first setup nobody can own the applications: the mail is read once the admin exists
            if (mail.ownerOf(a) == null) continue;
            tried++;
            try {
                out.addAll(sync(a));
            } catch (Exception e) {
                // The words "Test connection" uses: a refused sign-in names the password this provider needs
                String msg = MailAccountService.failureMessage(a, e);
                a.setLastError(Text.cut(msg, 500));
                accounts.save(a);
                errors.add(a.getLabel() + ": " + msg);
                log.warn("Mailbox {} failed: {}", a.getLabel(), msg);
            }
        }
        if (out.isEmpty() && !errors.isEmpty() && errors.size() == tried) {
            throw new IllegalStateException(Text.cut(String.join("; ", errors), 900));
        }
        return out;
    }

    /** One mailbox: new e-mails since the last check (or the first-sync period). */
    List<RawJob> sync(MailAccount a) throws Exception {
        Instant started = Instant.now();
        try (Store store = MailAccountService.session(a.getHost(), a.getPort()).getStore("imaps")) {
            store.connect(a.getHost(), a.getPort(), a.getUsername(), mail.password(a));
            return readFolders(a, store::getFolder, started);
        }
    }

    /** Every folder of the mailbox. One that cannot be read does not stop the others; the mailbox card names it. */
    List<RawJob> readFolders(MailAccount a, Folders folders, Instant started) throws Exception {
        Instant since = a.getLastChecked() == null
                ? started.minus(Math.max(1, a.getFirstSyncDays()), ChronoUnit.DAYS)
                : a.getLastChecked().minus(2, ChronoUnit.DAYS);
        List<RawJob> jobs = new ArrayList<>();
        int[] counts = new int[2];      // e-mails seen, status e-mails
        List<String> failed = new ArrayList<>();
        Exception firstError = null;
        int read = 0;
        for (String folderName : a.getFolders().split(",")) {
            String fn = folderName.trim();
            if (fn.isEmpty()) continue;
            try {
                Folder folder = folders.get(fn);
                if (folder == null || !folder.exists()) continue;
                readFolder(a, folder, fn, since, jobs, counts);
                read++;
            } catch (Exception e) {
                if (firstError == null) firstError = e;
                failed.add(fn + " (" + SecretMask.mask(e.getClass().getSimpleName() + ": " + e.getMessage()) + ")");
                log.warn("Mailbox {}: folder {} could not be read: {}", a.getLabel(), fn, SecretMask.mask(e));
            }
        }
        if (firstError != null && read == 0) throw firstError;
        if (failed.isEmpty()) {
            a.setLastChecked(started);
            a.setLastError(null);
        } else {
            // Not marked as checked, so the folders that failed are read from the same point next time
            a.setLastError(Text.cut("Could not read " + String.join("; ", failed), 500));
        }
        a.setLastMessages(counts[0]);
        a.setLastAlertJobs(jobs.size());
        a.setLastStatusEvents(counts[1]);
        accounts.save(a);
        return jobs;
    }

    /** One folder, opened read-only: its newest e-mails since {@code since}, at most MAX_MESSAGES_PER_FOLDER. */
    void readFolder(MailAccount a, Folder folder, String fn, Instant since, List<RawJob> jobs, int[] counts) throws MessagingException {
        folder.open(Folder.READ_ONLY);
        try {
            Message[] found = folder.search(new ReceivedDateTerm(ComparisonTerm.GE, Date.from(since)));
            // Only the newest ones are read, so only their headers are downloaded
            Message[] newest = found.length <= MAX_MESSAGES_PER_FOLDER ? found
                    : Arrays.copyOfRange(found, found.length - MAX_MESSAGES_PER_FOLDER, found.length);
            FetchProfile fp = new FetchProfile();
            fp.add(FetchProfile.Item.ENVELOPE);
            fp.add("Message-ID");
            fp.add("Authentication-Results");
            fp.add("ARC-Authentication-Results");
            folder.fetch(newest, fp);
            for (int i = newest.length - 1; i >= 0; i--) {
                Message m = newest[i];
                counts[0]++;
                List<String> keys;
                try {
                    keys = processedKeys(folder, fn, m);
                } catch (FolderClosedException | StoreClosedException e) {
                    throw e;
                } catch (Exception e) {
                    // Deleted meanwhile, or its headers cannot be read: tried again next time
                    log.debug("Skipped an e-mail without readable headers in {}: {}", a.getLabel(), SecretMask.mask(e));
                    continue;
                }
                if (alreadyProcessed(a, keys)) continue;
                String kind;
                try {
                    kind = handle(a, m, jobs);
                } catch (FolderClosedException | StoreClosedException e) {
                    throw e;               // the connection is gone: this mail and the rest are read next time
                } catch (Exception e) {
                    kind = "error";        // one unreadable e-mail must not stop the whole mailbox
                    log.debug("Skipped an unreadable e-mail in {}: {}", a.getLabel(), SecretMask.mask(e));
                }
                if ("status".equals(kind)) counts[1]++;
                ProcessedEmail pe = new ProcessedEmail();
                pe.setAccountId(a.getId());
                pe.setMessageKey(keys.get(0));
                pe.setKind(kind);
                pe.setProcessedAt(Instant.now());
                processed.save(pe);
            }
        } finally {
            if (folder.isOpen()) folder.close(false);
        }
    }

    private boolean alreadyProcessed(MailAccount a, List<String> keys) {
        for (String k : keys) if (processed.existsByAccountIdAndMessageKey(a.getId(), k)) return true;
        return false;
    }

    /**
     * The keys an e-mail is remembered by, the one to save first: its Message-ID for the whole mailbox (the same mail in
     * INBOX and under a Gmail label is read once), then the per-folder key used before; without a Message-ID, the
     * folder's UID.
     */
    static List<String> processedKeys(Folder folder, String fn, Message m) throws Exception {
        String[] ids = m.getHeader("Message-ID");
        if (ids != null && ids.length > 0 && !Text.blank(ids[0])) {
            String id = ids[0].trim();
            return List.of(Text.cut("id|" + id, 300), Text.cut(fn + "|" + id, 300));
        }
        if (folder instanceof UIDFolder uf) return List.of(Text.cut(fn + "|uid:" + uf.getUIDValidity() + ":" + uf.getUID(m), 300));
        Date d = m.getReceivedDate();
        return List.of(Text.cut(fn + "|h:" + Integer.toHexString((addresses(m.getFrom()) + "|" + m.getSubject() + "|"
                + (d == null ? "" : d.getTime())).hashCode()), 300));
    }

    /** Looks at one e-mail. Headers first; the body is only downloaded for likely job e-mails. */
    public String handle(MailAccount a, Message m, List<RawJob> jobs) throws Exception {
        String from = firstAddress(m.getFrom());
        // Trust only the real sender address (display names can say anything)
        String address = senderAddress(m);
        String domain = AlertEmailParser.domainOf(address.isEmpty() ? from : address);
        String subject = m.getSubject() == null ? "" : m.getSubject();
        // Your own mails (sent items, notes to yourself) are never read: Gmail's All Mail, the folder of new Gmail
        // mailboxes, holds the sent mail too (e.g. a job alert you forwarded to a friend)
        if (ownAddress(a, address)) return "other";
        // The From address itself can be forged: the receiving servers' DMARC check decides how far it is trusted.
        // A failed check makes it an unknown sender (no portal, no applicant-system templates); career-site links on the
        // sender's own domain, and the career-site platforms, count only after a pass.
        Dmarc dmarc = dmarc(m, domain);
        String sender = dmarc == Dmarc.FAIL ? "" : domain;
        String platform = AlertEmailParser.platformOfDomain(sender);
        if (platform != null && CAREER_PLATFORMS.contains(platform) && dmarc != Dmarc.PASS) platform = null;
        String siteDomain = dmarc == Dmarc.PASS ? domain : null;
        boolean alertCandidate = a.isReadAlerts() && (platform != null || AlertEmailParser.looksLikeAlertSubject(subject));
        boolean statusCandidate = a.isTrackApplications() && StatusClassifier.maybeStatus(sender, subject);
        if (!alertCandidate && !statusCandidate) return "other";

        String html = htmlOf(m);
        if (html.isBlank()) return "other";
        Instant received = m.getReceivedDate() == null ? Instant.now() : m.getReceivedDate().toInstant();
        String alertPlatform = platform == null ? "alert" : platform;
        List<RawJob> alertJobs = alertCandidate ? AlertEmailParser.parse(alertPlatform, siteDomain, html, received) : List.of();
        if (statusCandidate) {
            String text = textOf(html);
            StatusClassifier.Result st = StatusClassifier.classify(from, sender, subject, atsLinks(html) + text);
            // Several job cards make a digest (counted also when the mail is not read as an alert): a portal's mail stays
            // an alert unless its subject is one of the portal's status templates, and a "thank you for your interest" or
            // "viewed" line inside an employer's job list is not a status
            boolean board = StatusClassifier.jobBoard(sender);
            List<RawJob> cards = st == null || alertCandidate ? alertJobs : AlertEmailParser.parse(alertPlatform, siteDomain, html, received);
            if (st != null && cards.size() > 1 && !st.templated()
                    && (board || st.kind() == Kind.APPLIED || st.kind() == Kind.VIEWED)) st = null;
            if (st != null) {
                recordStatus(a, st, board, cards, html, subject, from, siteDomain, received, text, dmarc != Dmarc.FAIL);
                return "status";       // a status mail's job cards (the job you applied to, "similar jobs") are not new postings
            }
        }
        if (!alertJobs.isEmpty()) {
            jobs.addAll(alertJobs);
            return "alert";
        }
        return "other";
    }

    /** A status e-mail updates the applications of the mailbox's owner (the admin unless another owner is set). */
    private void recordStatus(MailAccount a, StatusClassifier.Result st, boolean board, List<RawJob> cards, String html,
                              String subject, String from, String siteDomain, Instant received, String text, boolean trusted) {
        Long owner = mail.ownerOf(a);
        String snippet = Text.cut(text.replaceAll("\\s+", " "), 600);
        Matcher batch = NAUKRI_BATCH.matcher(subject);
        if (board && st.kind() == Kind.APPLIED && batch.find()) {
            // Naukri "You applied for N jobs on 16 Dec": one application per job card above the "Similar jobs" block
            int n = Math.min(20, Integer.parseInt(batch.group(1)));
            int recorded = 0;
            for (RawJob j : AlertEmailParser.parse("naukri", siteDomain, beforeMoreJobs(html), received)) {
                if (recorded >= n) break;
                if (Text.blank(j.company())) continue;
                tracker.record(owner, new ApplicationTracker.StatusMail(Kind.APPLIED, j.company(), j.title(), subject, from,
                        received, a.getLabel(), j.url(), snippet));
                recorded++;
            }
            if (recorded > 0) return;
        }
        String title = st.title();
        String link = null;
        if (board) {
            // The portal's card for this employer only: the other cards are recommendations at other companies
            String want = IngestService.companyKey(st.company());
            for (RawJob j : cards) {
                if (!want.isEmpty() && want.equals(IngestService.companyKey(j.company()))) {
                    link = j.url();
                    if (Text.blank(title)) title = j.title();
                    break;
                }
            }
        } else {
            link = singleJobLink(html);   // only when the mail links exactly one job posting
        }
        ApplicationEvent recorded = tracker.record(owner, new ApplicationTracker.StatusMail(st.kind(), st.company(), title,
                subject, from, received, a.getLabel(), link, snippet));
        // The sender as an HR contact, for the job the tracker linked (or the company): only an employer's or recruiter's
        // own mail that passed the DMARC check, never a portal's mail or a digest (ContactExtractor refuses no-reply,
        // applicant-system, test, scheduler and e-sign senders and your own addresses)
        if (contacts != null && trusted && !board && !AlertEmailParser.looksLikeAlertSubject(subject)) {
            contacts.captureStatusMail(recorded == null ? null : recorded.getJobId(), st.company(), from, text, subject);
        }
    }

    /**
     * The DMARC result for the From domain, from the Authentication-Results headers that the receiving servers add.
     * FAIL when any of them, or a forwarding server's ARC-Authentication-Results, reports dmarc=fail; PASS only when your
     * own mail provider reports dmarc=pass: its headers come first (a sender can add forged ones only further down), and
     * the first of them that has a DMARC result counts (iCloud adds one header per check, all named *.icloud.com);
     * ABSENT when there is no Authentication-Results header at all. Never throws.
     */
    static Dmarc dmarc(Part m, String fromDomain) {
        String[] results;
        String[] arc;
        try {
            results = m.getHeader("Authentication-Results");
            arc = m.getHeader("ARC-Authentication-Results");
        } catch (Exception e) {
            return Dmarc.OTHER;
        }
        if (anyFail(results, fromDomain) || anyFail(arc, fromDomain)) return Dmarc.FAIL;
        if (results == null || results.length == 0) return Dmarc.ABSENT;
        String provider = authservSite(results[0]);
        for (int i = 0; i < results.length; i++) {
            if (i > 0 && (provider == null || !provider.equals(authservSite(results[i])))) break;
            String r = dmarcResult(results[i], fromDomain);
            if (r != null) return "pass".equals(r) ? Dmarc.PASS : Dmarc.OTHER;
        }
        return Dmarc.OTHER;
    }

    /** The last two labels of an Authentication-Results header's server name ("dmarc.icloud.com; ..." -> "icloud.com"). */
    private static String authservSite(String header) {
        if (header == null) return null;
        int semi = header.indexOf(';');
        if (semi <= 0) return null;
        String[] words = header.substring(0, semi).trim().split("\\s+");
        String id = words[0].toLowerCase(Locale.ROOT);
        if (id.contains("=") || !id.contains(".")) return null;      // Outlook writes no server name
        String[] labels = id.split("\\.");
        return labels.length < 2 ? null : labels[labels.length - 2] + "." + labels[labels.length - 1];
    }

    private static boolean anyFail(String[] headers, String fromDomain) {
        if (headers == null) return false;
        for (String h : headers) if ("fail".equals(dmarcResult(h, fromDomain))) return true;
        return false;
    }

    /**
     * The dmarc= result ("pass", "fail", "none", ...) in one Authentication-Results value, for the From domain (an entry
     * naming another header.from is skipped); "fail" wins within one header; null when there is none.
     */
    static String dmarcResult(String header, String fromDomain) {
        if (header == null || header.isBlank()) return null;
        try {
            String h = header.length() > 8_000 ? header.substring(0, 8_000) : header;
            for (int i = 0; i < 3 && h.indexOf('(') >= 0; i++) h = COMMENT.matcher(h).replaceAll(" ");   // comments, nested too
            String result = null;
            for (String part : h.split(";")) {
                Matcher r = DMARC_RESULT.matcher(part);
                if (!r.find()) continue;
                Matcher f = HEADER_FROM.matcher(part);
                if (f.find() && fromDomain != null && !fromDomain.isBlank()) {
                    String d = f.group(1);
                    d = d.substring(d.lastIndexOf('@') + 1);
                    if (d.endsWith(".")) d = d.substring(0, d.length() - 1);
                    if (!d.equalsIgnoreCase(fromDomain.trim())) continue;
                }
                String v = r.group(1).toLowerCase(Locale.ROOT);
                if (v.equals("fail")) return v;
                if (result == null) result = v;
            }
            return result;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Your own address: sent items and notes to yourself are never read (neither alerts nor application news). */
    static boolean ownAddress(MailAccount a, String address) {
        if (address == null || address.isEmpty() || a.getUsername() == null) return false;
        String user = a.getUsername().trim().toLowerCase(Locale.ROOT);
        if (user.isEmpty()) return false;
        if (user.contains("@")) return address.equals(user);
        int at = address.lastIndexOf('@');
        return at > 0 && address.substring(0, at).equals(user) && ICLOUD_DOMAINS.contains(address.substring(at + 1));
    }

    /** The HTML up to a "Similar jobs" / "Recommended jobs" block. */
    static String beforeMoreJobs(String html) {
        Matcher m = MORE_JOBS.matcher(html);
        return m.find() ? html.substring(0, m.start()) : html;
    }

    /** The one job posting a mail links to, or null when it links none or several (rejections often list other roles). */
    static String singleJobLink(String html) {
        Set<String> links = new LinkedHashSet<>();
        for (Element el : Jsoup.parse(html).select("a[href]")) {
            String c = AlertEmailParser.canonical(el.attr("href").trim());
            if (c != null) links.add(c);
            if (links.size() > 1) return null;
        }
        return links.isEmpty() ? null : links.iterator().next();
    }

    /** Applicant-system links of the mail, one line, so the classifier can read a company slug from them. */
    static String atsLinks(String html) {
        Set<String> out = new LinkedHashSet<>();
        for (Element el : Jsoup.parse(html).select("a[href]")) {
            String h = el.attr("href").trim();
            if (h.length() < 300 && ATS_LINK.matcher(h).find()) out.add(h);
            if (out.size() >= 5) break;
        }
        return out.isEmpty() ? "" : String.join(" ", out) + "\n";
    }

    /** Plain text of the HTML with line breaks kept between blocks (sentences and "Role: ..." lines stay apart). */
    static String textOf(String html) {
        Document doc = Jsoup.parse(html);
        doc.select("head, style, script, title").remove();
        doc.select("br, p, div, tr, li, h1, h2, h3, h4, h5, h6, table, blockquote, pre").forEach(e -> e.before("\\n"));
        return doc.text().replace("\\n", "\n").replaceAll("[ \\t]*\\n\\s*", "\n").trim();
    }

    /** The sender's e-mail address, lower-case ("" when there is none). */
    private static String senderAddress(Message m) throws Exception {
        Address[] f = m.getFrom();
        if (f == null || f.length == 0 || !(f[0] instanceof InternetAddress ia) || ia.getAddress() == null) return "";
        return ia.getAddress().trim().toLowerCase(Locale.ROOT);
    }

    /** "Display Name &lt;address&gt;" with the display name decoded (non-ASCII company names stay readable). */
    /** The first From address only: a header can list several, and the classifier must read one sender. */
    private static String firstAddress(Address[] from) {
        if (from == null || from.length == 0 || from[0] == null) return "";
        return from[0] instanceof InternetAddress ia ? ia.toUnicodeString() : from[0].toString();
    }

    private static String addresses(Address[] from) {
        if (from == null || from.length == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (Address x : from) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(x instanceof InternetAddress ia ? ia.toUnicodeString() : x.toString());
        }
        return sb.toString();
    }

    /**
     * The HTML version of the message. Real HTML is always preferred (multipart/alternative puts the plain-text
     * version first); the plain text, with its links made clickable, is used only when there is no HTML at all.
     */
    static String htmlOf(Part part) throws Exception {
        String html = findHtml(part);
        if (html != null) return html;
        String plain = findPlain(part);
        if (plain == null) return "";
        String esc = plain.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        return "<pre>" + BARE_URL.matcher(esc).replaceAll("<a href=\"$1\">$1</a>") + "</pre>";
    }

    private static String findHtml(Part part) throws Exception {
        if (attachment(part)) return null;
        if (part.isMimeType("text/html")) return content(part);
        if (part.isMimeType("multipart/*") && part.getContent() instanceof Multipart mp) {
            for (int i = 0; i < mp.getCount(); i++) {
                String h = findHtml(mp.getBodyPart(i));
                if (h != null) return h;
            }
        }
        return null;
    }

    private static String findPlain(Part part) throws Exception {
        if (attachment(part)) return null;
        if (part.isMimeType("text/plain")) return content(part);
        if (part.isMimeType("multipart/*") && part.getContent() instanceof Multipart mp) {
            for (int i = 0; i < mp.getCount(); i++) {
                String t = findPlain(mp.getBodyPart(i));
                if (t != null) return t;
            }
        }
        return null;
    }

    /** A malformed Content-Disposition is read as inline rather than losing the mail. */
    private static boolean attachment(Part part) {
        try {
            return Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition());
        } catch (MessagingException e) {
            return false;
        }
    }

    /**
     * A text part as a string, at most MAX_BODY_CHARS. A very large part, or one in a charset Java does not know
     * ("unknown-8bit"), is read as UTF-8 from its first bytes rather than downloaded whole or lost.
     */
    static String content(Part part) throws Exception {
        if (part.getSize() > 2L * MAX_BODY_CHARS) return firstBytes(part);
        Object c;
        try {
            c = part.getContent();
        } catch (java.io.UnsupportedEncodingException e) {
            return firstBytes(part);
        }
        if (c instanceof InputStream raw) {
            try (raw) {
                return new String(raw.readNBytes(MAX_BODY_CHARS), StandardCharsets.UTF_8);
            }
        }
        String s = String.valueOf(c);
        return s.length() > MAX_BODY_CHARS ? s.substring(0, MAX_BODY_CHARS) : s;
    }

    private static String firstBytes(Part part) throws Exception {
        try (InputStream in = part.getInputStream()) {
            return new String(in.readNBytes(MAX_BODY_CHARS), StandardCharsets.UTF_8);
        }
    }
}
