package com.jobhunter.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.config.AppProperties;
import com.jobhunter.model.MailAccount;
import com.jobhunter.repo.MailAccountRepository;
import com.jobhunter.repo.ProcessedEmailRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserService;
import com.jobhunter.util.SecretBox;
import com.jobhunter.util.SecretMask;
import com.jobhunter.util.Text;

import jakarta.mail.Folder;
import jakarta.mail.Session;
import jakarta.mail.Store;

/** Your mailboxes: add, edit, test. Passwords are encrypted on disk and never returned to the browser. */
@Service
public class MailAccountService {

    private static final Logger log = LoggerFactory.getLogger(MailAccountService.class);

    /**
     * @param folders    the folders a new mailbox of this provider reads (comma separated)
     * @param spamFolder the provider's spam folder for "Also read Spam", or null when the form does not offer it
     */
    public record Preset(String id, String name, String host, int port, String passwordHelp, String note, String folders,
                         String spamFolder) {}

    /** @param readSpam true = also read the provider's spam folder (Gmail / Workspace: [Gmail]/Spam) */
    public record AccountInput(String label, String provider, String host, Integer port, String username, String password,
                               String folders, Integer firstSyncDays, Boolean enabled, Boolean trackApplications,
                               Boolean readAlerts, Boolean readSpam) {}

    /** Most providers: the inbox. */
    static final String INBOX = "INBOX";
    /** The size of MailAccount's folders column. */
    private static final int MAX_FOLDERS_TEXT = 200;
    /**
     * Gmail keeps every message in "All Mail": the Promotions, Social and Updates tabs are only labels on the inbox,
     * and archived or filtered mail is in All Mail alone. Spam is the one thing All Mail leaves out.
     */
    static final String GMAIL_ALL_MAIL = "[Gmail]/All Mail";
    static final String GMAIL_SPAM = "[Gmail]/Spam";
    private static final String GMAIL_FOLDERS_HELP = " Folder: [Gmail]/All Mail reads every job e-mail, also the ones in "
            + "Promotions, Social and Updates and archived ones, so use a mailbox dedicated to jobs. Tick 'Also read Spam' "
            + "to read [Gmail]/Spam too. (Gmail in another language may name the folder differently: use the name your "
            + "mail app shows.)";

    public record TestResult(boolean ok, String message, Integer messages) {}

    /** Providers whose IMAP accepts only OAuth sign-in. This app signs in with a password, so they cannot work. */
    static final Set<String> OAUTH_ONLY = Set.of("outlook", "microsoft365");

    static final String OAUTH_ONLY_MESSAGE = "Outlook.com, Hotmail and Microsoft 365 accept only OAuth sign-in for IMAP "
            + "(passwords and app passwords no longer work), and this app does not support OAuth. "
            + "Forward your job alerts to a Gmail account and connect Gmail instead.";

    public static final String BRIDGE_HINT = "Is Proton Mail Bridge running, with its IMAP connection mode set to SSL and the same port?";

    private static final String ZOHO_HELP = "First turn on IMAP: Zoho Mail → Settings → Mail Accounts → your primary address → IMAP → "
            + "tick 'IMAP Access' → Save. With two-factor (MFA) or SAML / federated sign-in, use an application-specific password: "
            + "https://accounts.zoho.in → Security → App Passwords → Generate New Password (it is shown only once).";

    /** Provider presets. All use IMAP over SSL/TLS; Proton Mail Bridge runs on this computer (see session()). */
    public static final Map<String, Preset> PRESETS = new LinkedHashMap<>();
    static {
        add(new Preset("gmail", "Gmail", "imap.gmail.com", 993,
                "Turn on 2-Step Verification, then create an app password at https://myaccount.google.com/apppasswords",
                "Use the 16-character app password, not your normal Gmail password. IMAP is always on in Gmail. "
                        + "If the app-password option is missing, the account uses only security keys or Advanced Protection: use another mailbox."
                        + GMAIL_FOLDERS_HELP,
                GMAIL_ALL_MAIL, GMAIL_SPAM));
        add(new Preset("workspace", "Google Workspace (work / college Gmail)", "imap.gmail.com", 993,
                "Works only if your organisation's admin allows 2-Step Verification and app passwords; then create one at "
                        + "https://myaccount.google.com/apppasswords. Workspace no longer accepts the normal account password for IMAP.",
                "Better: keep job alerts in a personal mailbox (for example a personal Gmail), not an employer or college one."
                        + GMAIL_FOLDERS_HELP,
                GMAIL_ALL_MAIL, GMAIL_SPAM));
        add(new Preset("yahoo", "Yahoo Mail", "imap.mail.yahoo.com", 993,
                "Yahoo Account Security (https://login.yahoo.com/account/security) → under 'External connections' click "
                        + "'Create app password', enter a name, then 'Generate password'.",
                "Create it in a browser that has been signed in to Yahoo for several days in a row (not Incognito); if the option "
                        + "is not shown, it is not available for that account. App passwords keep working after you change your "
                        + "Yahoo password: delete them there to revoke.",
                INBOX, null));
        add(new Preset("zoho", "Zoho Mail India (personal / free organisation)", "imap.zoho.in", 993, ZOHO_HELP,
                "Plan limit: Zoho says 'For newly signed-up users (Free plan), the IMAP Access feature will not be available', and "
                        + "its pricing notes that IMAP/POP/ActiveSync are not in the Free plan. With a free Zoho mailbox, keep job "
                        + "alerts in Gmail, Yahoo or iCloud instead. Account on zoho.com (US data centre)? Use imap.zoho.com.",
                INBOX, null));
        add(new Preset("zohopro", "Zoho Mail India (paid organisation)", "imappro.zoho.in", 993, ZOHO_HELP,
                "For paid organisation (custom-domain) accounts. Account on zoho.com (US data centre)? Use imappro.zoho.com. "
                        + "Zoho Mail's 'Server Configuration Details' shows the exact host for your account.",
                INBOX, null));
        add(new Preset("icloud", "iCloud Mail", "imap.mail.me.com", 993,
                "Needs two-factor authentication on your Apple Account. Create an app-specific password at "
                        + "https://account.apple.com → Sign-In and Security → App-Specific Passwords.",
                "User name: the part of your iCloud Mail address before the @ (try the full address if that fails). "
                        + "Changing or resetting your Apple Account password revokes app-specific passwords.",
                INBOX, null));
        add(new Preset("rediffpro", "Rediffmail Pro", "imap.rediffmailpro.com", 993,
                "Rediffmail Pro / Enterprise: use your full address and your normal mailbox password (Rediff has no app passwords).",
                "Free @rediffmail.com accounts have no IMAP (only POP3, which this app does not read): use Gmail or Yahoo for "
                        + "job alerts. These settings come from server checks and third-party guides; no official Rediff help page was found.",
                INBOX, null));
        add(new Preset("proton", "Proton Mail (through Proton Mail Bridge)", "127.0.0.1", 1143,
                "Paid Proton Mail plan only. Install Proton Mail Bridge and sign in to it yourself, then copy the Bridge password "
                        + "from Bridge's mailbox details (it is not your Proton account password). User name: your Proton address.",
                "In Bridge's settings change the IMAP connection mode from STARTTLS to SSL (this app connects over SSL only) and use "
                        + "the IMAP port Bridge shows (1143 unless that port was busy). Bridge must be running whenever this app "
                        + "reads mail. Bridge's own certificate is accepted only for 127.0.0.1 / localhost.",
                INBOX, null));
        add(new Preset("outlook", "Outlook.com / Hotmail / Live", "outlook.office365.com", 993,
                "Does not work: Microsoft has switched off password and app-password sign-in for IMAP. Outlook.com now needs "
                        + "OAuth sign-in, which this app does not support.",
                "Instead: in Outlook.com open Settings → Mail → Forwarding, forward to a Gmail account (tick 'Keep a copy of "
                        + "forwarded messages'; Outlook asks you to turn on two-step verification), and connect that Gmail here.",
                INBOX, null));
        add(new Preset("microsoft365", "Microsoft 365 (work / school)", "outlook.office365.com", 993,
                "Does not work: password (basic) sign-in is switched off in every Microsoft 365 organisation and app passwords "
                        + "cannot be used either. It needs OAuth sign-in, which this app does not support.",
                "Keep job alerts in a personal mailbox instead, for example Gmail. Many organisations also block forwarding to "
                        + "outside addresses (bounce 5.7.520).",
                INBOX, null));
        add(new Preset("custom", "Other (IMAP)", "", 993,
                "Use your provider's IMAP host (SSL/TLS, usually port 993) and an app password if it offers one.",
                "This app signs in with a password over SSL/TLS only: providers that need OAuth (Outlook.com, Microsoft 365) "
                        + "and STARTTLS-only servers do not work.",
                INBOX, null));
    }

    private static void add(Preset p) {
        PRESETS.put(p.id(), p);
    }

    static boolean oauthOnly(String provider) {
        return provider != null && OAUTH_ONLY.contains(provider);
    }

    /** App passwords are shown in groups ("abcd efgh ..."), so spaces are removed; a normal mailbox password is kept as typed. */
    static String cleanPassword(String provider, String raw) {
        return "rediffpro".equals(provider) ? raw : raw.replace(" ", "");
    }

    private final MailAccountRepository accounts;
    private final ProcessedEmailRepository processed;
    private final AppProperties props;
    /** Finds the admin, the owner of mailboxes from before multi-user (null when a test builds the service by hand). */
    private final AppUserService users;

    /** For tests: no accounts, so a mailbox without an owner has none. */
    public MailAccountService(MailAccountRepository accounts, ProcessedEmailRepository processed, AppProperties props) {
        this(accounts, processed, props, null);
    }

    @Autowired
    public MailAccountService(MailAccountRepository accounts, ProcessedEmailRepository processed, AppProperties props,
                              AppUserService users) {
        this.accounts = accounts;
        this.processed = processed;
        this.props = props;
        this.users = users;
    }

    /**
     * Whose applications this mailbox's status e-mails update: its owner, else the admin. Null only before the first
     * setup created the admin (then the mail waits: see EmailAlertSource.fetch).
     */
    public Long ownerOf(MailAccount a) {
        if (a.getOwnerUserId() != null) return a.getOwnerUserId();
        AppUser admin = users == null ? null : users.admin();
        return admin == null ? null : admin.getId();
    }

    /** An account configured in local.yml (jobhunter.email, the older setup) is moved into the database once. */
    @EventListener(ApplicationReadyEvent.class)
    @Order(2)
    @Transactional
    public void migrateFromConfig() {
        AppProperties.Email e = props.getEmail();
        if (!e.isEnabled() || Text.blank(e.getUsername()) || Text.blank(e.getPassword())) return;
        if (accounts.existsByUsernameIgnoreCaseAndHostIgnoreCase(e.getUsername(), e.getHost())) return;
        MailAccount a = new MailAccount();
        a.setLabel(e.getUsername());
        a.setProvider(e.getHost().contains("gmail") ? "gmail" : "custom");
        a.setHost(e.getHost());
        a.setPort(e.getPort());
        a.setUsername(e.getUsername());
        a.setPasswordEnc(SecretBox.encrypt(e.getPassword()));
        a.setFolders(Text.blank(e.getFolder()) ? "INBOX" : e.getFolder());
        a.setFirstSyncDays(Math.max(3, e.getDaysBack()));
        a.setCreatedAt(Instant.now());
        accounts.save(a);
        log.info("Moved the mailbox from local.yml (jobhunter.email) into the app ({}). You can now manage it in the Mailboxes tab, "
                + "and remove its password from local.yml.", e.getUsername());
    }

    public List<MailAccount> list() {
        return accounts.findAll();
    }

    public List<MailAccount> enabled() {
        return accounts.findByEnabledTrue();
    }

    /** A new mailbox; its status e-mails will update the given user's applications (the admin who adds it). */
    @Transactional
    public MailAccount create(Long ownerUserId, AccountInput in) {
        Preset p = PRESETS.getOrDefault(in.provider() == null ? "custom" : in.provider().toLowerCase(Locale.ROOT), PRESETS.get("custom"));
        // Nothing is stored for a provider that can never sign in with a password.
        if (oauthOnly(p.id())) throw new IllegalArgumentException(OAUTH_ONLY_MESSAGE);
        if (Text.blank(in.username())) throw new IllegalArgumentException("Enter the e-mail address");
        if (Text.blank(in.password())) throw new IllegalArgumentException("Enter the "
                + ("rediffpro".equals(p.id()) ? "mailbox password" : "proton".equals(p.id()) ? "Bridge password" : "app password"));
        MailAccount a = new MailAccount();
        a.setProvider(p.id());
        a.setHost(Text.blank(in.host()) ? p.host() : in.host().trim());
        if (Text.blank(a.getHost())) throw new IllegalArgumentException("Enter the IMAP server (host)");
        a.setPort(in.port() == null ? p.port() : in.port());
        a.setUsername(in.username().trim());
        a.setLabel(Text.blank(in.label()) ? in.username().trim() : Text.cut(in.label().trim(), 80));
        a.setPasswordEnc(SecretBox.encrypt(cleanPassword(p.id(), in.password())));
        a.setFolders(foldersFor(p, in));
        a.setFirstSyncDays(in.firstSyncDays() == null ? 30 : Math.max(1, Math.min(365, in.firstSyncDays())));
        if (in.enabled() != null) a.setEnabled(in.enabled());
        if (in.trackApplications() != null) a.setTrackApplications(in.trackApplications());
        if (in.readAlerts() != null) a.setReadAlerts(in.readAlerts());
        a.setOwnerUserId(ownerUserId);
        a.setCreatedAt(Instant.now());
        return accounts.save(a);
    }

    /**
     * The folders a new mailbox reads, comma separated: the ones typed, else the provider's (Gmail and Workspace:
     * [Gmail]/All Mail, which holds every message but spam), plus the spam folder when "Also read Spam" is ticked.
     * A mailbox that exists keeps its folders: update() changes them only when new ones are typed.
     */
    static String foldersFor(Preset p, AccountInput in) {
        List<String> folders = new ArrayList<>();
        String typed = Text.blank(in.folders()) ? p.folders() : in.folders();
        for (String name : typed.split(",")) {
            String folder = name.trim();
            if (!folder.isEmpty() && !folders.contains(folder)) folders.add(folder);
        }
        if (folders.isEmpty()) folders.add(p.folders());
        if (Boolean.TRUE.equals(in.readSpam()) && p.spamFolder() != null && !folders.contains(p.spamFolder())) {
            folders.add(p.spamFolder());
        }
        return Text.cut(String.join(", ", folders), MAX_FOLDERS_TEXT);
    }

    @Transactional
    public Optional<MailAccount> update(Long id, AccountInput in) {
        Optional<MailAccount> o = accounts.findById(id);
        o.ifPresent(a -> {
            if (!Text.blank(in.label())) a.setLabel(Text.cut(in.label().trim(), 80));
            if (!Text.blank(in.host())) a.setHost(in.host().trim());
            if (in.port() != null) a.setPort(in.port());
            if (!Text.blank(in.username())) a.setUsername(in.username().trim());
            if (!Text.blank(in.password())) a.setPasswordEnc(SecretBox.encrypt(cleanPassword(a.getProvider(), in.password())));
            if (!Text.blank(in.folders())) a.setFolders(Text.cut(in.folders().trim(), MAX_FOLDERS_TEXT));
            if (in.firstSyncDays() != null) a.setFirstSyncDays(Math.max(1, Math.min(365, in.firstSyncDays())));
            if (in.enabled() != null) a.setEnabled(in.enabled());
            if (in.trackApplications() != null) a.setTrackApplications(in.trackApplications());
            if (in.readAlerts() != null) a.setReadAlerts(in.readAlerts());
            accounts.save(a);
        });
        return o;
    }

    @Transactional
    public boolean delete(Long id) {
        if (!accounts.existsById(id)) return false;
        processed.deleteByAccountId(id);
        accounts.deleteById(id);
        return true;
    }

    /** Forget which e-mails were handled, so the next check reads the whole look-back period again. */
    @Transactional
    public boolean rescan(Long id) {
        Optional<MailAccount> o = accounts.findById(id);
        if (o.isEmpty()) return false;
        processed.deleteByAccountId(id);
        o.get().setLastChecked(null);
        accounts.save(o.get());
        return true;
    }

    public String password(MailAccount a) {
        return SecretBox.decrypt(a.getPasswordEnc());
    }

    /**
     * IMAP over SSL/TLS with full certificate and host-name checks. Only exception: a mail server on this computer
     * (127.0.0.1 / localhost, i.e. Proton Mail Bridge) has its own self-signed certificate, which is accepted for that
     * one host, in this session only (Angus Mail's ssl.trust host list). Every other host is checked in full.
     */
    public static Session session(String host, int port) {
        Properties p = new Properties();
        p.put("mail.store.protocol", "imaps");
        p.put("mail.imaps.host", host);
        p.put("mail.imaps.port", String.valueOf(port));
        p.put("mail.imaps.ssl.enable", "true");
        if (isThisComputer(host)) {
            p.put("mail.imaps.ssl.trust", host);
            p.put("mail.imaps.ssl.checkserveridentity", "false");
        } else {
            p.put("mail.imaps.ssl.checkserveridentity", "true");
        }
        p.put("mail.imaps.connectiontimeout", "20000");
        p.put("mail.imaps.timeout", "60000");
        p.put("mail.imaps.writetimeout", "20000");
        return Session.getInstance(p);
    }

    /** Exact loopback names only, never a DNS lookup: look-alike names (localhost.example.com) get the full checks. */
    static boolean isThisComputer(String host) {
        // Not equalsIgnoreCase: it folds Unicode look-alikes, so "localhoſt" (long s, U+017F) would count as "localhost".
        return "127.0.0.1".equals(host) || (host != null && "localhost".equals(host.toLowerCase(Locale.ROOT)));
    }

    public static String signInRefused(String provider) {
        if (oauthOnly(provider)) return OAUTH_ONLY_MESSAGE;
        if ("proton".equals(provider)) return "Sign-in refused. Use the Bridge password that Proton Mail Bridge shows, not your Proton account password.";
        if ("rediffpro".equals(provider)) return "Sign-in refused. Check your full Rediffmail Pro address and mailbox password.";
        return "Sign-in refused. Use an app password (not your normal password).";
    }

    /**
     * Why a mailbox could not be read, in the words of "Test connection"; a mail check that fails saves the same text
     * on the mailbox card.
     */
    public static String failureMessage(MailAccount a, Exception e) {
        if (e instanceof jakarta.mail.AuthenticationFailedException) return signInRefused(a.getProvider());
        // Outlook / Microsoft 365 advertise LOGINDISABLED, so Angus fails with "No login methods supported!" (no password is sent).
        String error = Text.cut(SecretMask.mask(e.getClass().getSimpleName() + ": " + e.getMessage()), 300);
        if (oauthOnly(a.getProvider())) return OAUTH_ONLY_MESSAGE + " (" + error + ")";
        if (isThisComputer(a.getHost())) return error + " — " + BRIDGE_HINT;
        return error;
    }

    /** Gmail's own folders ([Gmail]/All Mail, [Gmail]/Spam) carry other names when Gmail is set to another language. */
    static String missingFolderMessage(String folderName) {
        String message = "Signed in, but the folder \"" + folderName + "\" does not exist";
        if (!folderName.startsWith("[Gmail]/")) return message;
        return message + ". Gmail in another language names it differently (for example \"[Google Mail]/All Mail\"): "
                + "type the folder name your mail app shows";
    }

    /** Logs in and opens the first folder, read-only. Nothing is changed in the mailbox. */
    public TestResult test(Long id) {
        Optional<MailAccount> o = accounts.findById(id);
        if (o.isEmpty()) return new TestResult(false, "Account not found", null);
        MailAccount a = o.get();
        String folderName = a.getFolders().split(",")[0].trim();
        try (Store store = session(a.getHost(), a.getPort()).getStore("imaps")) {
            store.connect(a.getHost(), a.getPort(), a.getUsername(), password(a));
            Folder f = store.getFolder(folderName);
            if (!f.exists()) return new TestResult(false, missingFolderMessage(folderName), null);
            f.open(Folder.READ_ONLY);
            int n = f.getMessageCount();
            f.close(false);
            return new TestResult(true, "Connected: " + n + " e-mails in " + folderName, n);
        } catch (Exception e) {
            return new TestResult(false, failureMessage(a, e), null);
        }
    }
}
