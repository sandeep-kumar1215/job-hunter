package com.jobhunter.source.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.jobhunter.model.MailAccount;
import com.jobhunter.model.ProcessedEmail;
import com.jobhunter.repo.MailAccountRepository;
import com.jobhunter.repo.ProcessedEmailRepository;
import com.jobhunter.service.ApplicationTracker;
import com.jobhunter.service.MailAccountService;
import com.jobhunter.source.RawJob;

import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.FetchProfile;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.FolderClosedException;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.search.SearchTerm;

/**
 * Reading a mailbox without a mailbox: fake read-only folders with real MIME messages. One broken e-mail, a lost
 * connection or a folder that cannot be opened never stops the rest, nothing is ever changed in the mailbox, and a
 * failed check saves the same message "Test connection" shows.
 */
class MailReaderRobustnessTest {

    private static final Session SESSION = Session.getInstance(new Properties());
    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    private final MailAccountService mail = mock(MailAccountService.class);
    private final MailAccountRepository accounts = mock(MailAccountRepository.class);
    private final ProcessedEmailRepository processed = mock(ProcessedEmailRepository.class);
    private final ApplicationTracker tracker = mock(ApplicationTracker.class);
    private final EmailAlertSource source = new EmailAlertSource(mail, accounts, processed, tracker);
    private final Map<String, String> saved = new LinkedHashMap<>();     // message key -> kind
    private final Set<String> known = new HashSet<>();
    private Store store;

    @BeforeEach
    void setUp() throws Exception {
        store = SESSION.getStore("imaps");                                  // never connected
        when(processed.existsByAccountIdAndMessageKey(anyLong(), anyString()))
                .thenAnswer(i -> known.contains((String) i.getArgument(1)));
        when(processed.save(any())).thenAnswer(i -> {
            ProcessedEmail pe = i.getArgument(0);
            saved.put(pe.getMessageKey(), pe.getKind());
            known.add(pe.getMessageKey());
            return pe;
        });
    }

    private static MailAccount account(String folders) {
        MailAccount a = new MailAccount();
        a.setId(1L);
        a.setLabel("Gmail");
        a.setProvider("gmail");
        a.setHost("imap.gmail.com");
        a.setUsername("me@gmail.com");
        a.setFolders(folders);
        a.setReadAlerts(true);
        a.setTrackApplications(true);
        return a;
    }

    static TestMessage message(String id, String from, String subject, String contentType, String body, Instant received)
            throws MessagingException {
        return message("", id, from, subject, contentType, body, received);
    }

    /** @param topHeaders raw header lines that come first, as receiving servers add them ("Name: value\r\n" each) */
    static TestMessage message(String topHeaders, String id, String from, String subject, String contentType, String body,
                               Instant received) throws MessagingException {
        StringBuilder raw = new StringBuilder(topHeaders);
        if (id != null) raw.append("Message-ID: <").append(id).append(">\r\n");
        if (from != null) raw.append("From: ").append(from).append("\r\n");
        if (subject != null) raw.append("Subject: ").append(subject).append("\r\n");
        raw.append("MIME-Version: 1.0\r\nContent-Type: ").append(contentType).append("\r\n\r\n").append(body);
        return new TestMessage(raw.toString(), received);
    }

    private static TestMessage interview(String id, Instant received) throws MessagingException {
        return message(id, "Acme HR <hr@acme.com>", "Interview invitation - Java Developer", "text/html; charset=UTF-8",
                "<p>Dear Sandeep,</p><p>We would like to invite you to an interview for the Java Developer position at Acme.</p>",
                received);
    }

    private static TestMessage chat(String id, Instant received) throws MessagingException {
        return message(id, "Friend <friend@gmail.com>", "Lunch tomorrow?", "text/plain; charset=UTF-8", "See you at 1.", received);
    }

    @Test
    void oneBrokenMailDoesNotStopTheFolder() throws Exception {
        TestMessage gone = interview("gone@x", NOW.minusSeconds(300));
        gone.headersGone = true;                                            // deleted by your phone meanwhile
        TestMessage badMime = message("bad@x", "Acme HR <hr@acme.com>", "Interview invitation - QA Engineer",
                "multipart/alternative", "no boundary at all", NOW.minusSeconds(200));
        FakeFolder inbox = new FakeFolder(store, "INBOX", List.of(interview("old@x", NOW.minusSeconds(400)), gone, badMime,
                interview("new@x", NOW.minusSeconds(100))));
        int[] counts = new int[2];
        source.readFolder(account("INBOX"), inbox, "INBOX", NOW.minus(1, ChronoUnit.DAYS), new ArrayList<>(), counts);
        assertThat(saved).containsOnlyKeys("id|<new@x>", "id|<bad@x>", "id|<old@x>");
        assertThat(saved.get("id|<bad@x>")).isEqualTo("error");
        assertThat(saved.get("id|<new@x>")).isEqualTo("status");
        assertThat(saved.get("id|<old@x>")).isEqualTo("status");
        verify(tracker, times(2)).record(any(), any());
        assertThat(counts[0]).isEqualTo(4);
    }

    @Test
    void aLostConnectionLeavesTheRestForNextTimeAndOtherFoldersAreStillRead() throws Exception {
        TestMessage dropped = interview("dropped@x", NOW.minusSeconds(200));
        FakeFolder inbox = new FakeFolder(store, "INBOX", List.of(interview("older@x", NOW.minusSeconds(300)), dropped,
                interview("newest@x", NOW.minusSeconds(100))));
        dropped.dropConnection = inbox;
        FakeFolder label = new FakeFolder(store, "JobAlerts", List.of(chat("chat@x", NOW.minusSeconds(50))));
        MailAccount a = account("INBOX, JobAlerts");
        source.readFolders(a, name -> name.equals("INBOX") ? inbox : label, NOW);
        // Before: every later e-mail was marked "error" and never read again
        assertThat(saved).containsOnlyKeys("id|<newest@x>", "id|<chat@x>");
        assertThat(a.getLastError()).contains("INBOX").contains("FolderClosedException");
        assertThat(a.getLastChecked()).isNull();                            // the failed folder is read again from the same point
        verify(accounts).save(a);
    }

    @Test
    void aFolderThatCannotBeOpenedDoesNotStopTheOthers() throws Exception {
        FakeFolder broken = new FakeFolder(store, "[Gmail]", List.of());
        broken.failOpen = true;                                             // a \Noselect folder
        FakeFolder inbox = new FakeFolder(store, "INBOX", List.of(chat("a@x", NOW.minusSeconds(10))));
        MailAccount a = account("[Gmail],INBOX");
        source.readFolders(a, name -> name.equals("INBOX") ? inbox : broken, NOW);
        assertThat(saved).containsOnlyKeys("id|<a@x>");
        assertThat(a.getLastError()).contains("[Gmail]");
        assertThat(a.getLastMessages()).isEqualTo(1);
        // When no folder at all can be read, the mailbox fails as a whole
        MailAccount b = account("[Gmail]");
        assertThatThrownBy(() -> source.readFolders(b, name -> broken, NOW)).isInstanceOf(MessagingException.class);
    }

    @Test
    void onlyTheNewest800AreDownloadedAndRead() throws Exception {
        List<Message> many = new ArrayList<>();
        for (int i = 1; i <= 805; i++) many.add(chat("m" + i + "@x", NOW.minusSeconds(10_000 - i)));
        FakeFolder inbox = new FakeFolder(store, "INBOX", many);
        source.readFolder(account("INBOX"), inbox, "INBOX", NOW.minus(30, ChronoUnit.DAYS), new ArrayList<>(), new int[2]);
        assertThat(inbox.fetched).hasSize(EmailAlertSource.MAX_MESSAGES_PER_FOLDER);
        assertThat(inbox.fetchProfile.contains("Authentication-Results")).isTrue();
        assertThat(saved).hasSize(800).containsKey("id|<m805@x>").containsKey("id|<m6@x>").doesNotContainKey("id|<m5@x>");
    }

    @Test
    void theSameMailInTwoFoldersIsReadOnceAndOldKeysStillCount() throws Exception {
        known.add("INBOX|<seen-before@x>");                                 // remembered under the key used before
        FakeFolder inbox = new FakeFolder(store, "INBOX", List.of(interview("both@x", NOW.minusSeconds(100)),
                interview("seen-before@x", NOW.minusSeconds(50))));
        FakeFolder label = new FakeFolder(store, "JobAlerts", List.of(interview("both@x", NOW.minusSeconds(100))));
        MailAccount a = account("INBOX,JobAlerts");
        source.readFolders(a, name -> name.equals("INBOX") ? inbox : label, NOW);
        assertThat(saved).containsOnlyKeys("id|<both@x>");
        verify(tracker, times(1)).record(any(), any());
        assertThat(a.getLastChecked()).isEqualTo(NOW);
        assertThat(a.getLastError()).isNull();
    }

    @Test
    void nothingInTheMailboxIsChanged() throws Exception {
        FakeFolder inbox = new FakeFolder(store, "INBOX", List.of(interview("r@x", NOW.minusSeconds(100)), chat("c@x", NOW)));
        source.readFolder(account("INBOX"), inbox, "INBOX", NOW.minus(1, ChronoUnit.DAYS), new ArrayList<>(), new int[2]);
        assertThat(inbox.openedMode).isEqualTo(Folder.READ_ONLY);
        assertThat(inbox.isOpen()).isFalse();                               // closed without expunge (FakeFolder checks)
        // TestMessage.setFlags and FakeFolder's writing methods throw: reaching here means none was called
    }

    @Test
    void mailsWithoutSenderOrSubjectOrHtmlAreReadSafely() throws Exception {
        List<RawJob> jobs = new ArrayList<>();
        MailAccount a = account("INBOX");
        assertThat(source.handle(a, message(null, null, null, "text/plain", "hello", NOW), jobs)).isEqualTo("other");
        // Encoded display name and subject, plain text only inside nested multipart/alternative, a calendar part
        String nested = "--outer\r\nContent-Type: multipart/alternative; boundary=\"inner\"\r\n\r\n"
                + "--inner\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n"
                + "We would like to invite you to an interview for the Java Developer position at Acme.\r\n"
                + "--inner--\r\n--outer\r\nContent-Type: text/calendar; method=REQUEST\r\n\r\nBEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n"
                + "--outer--\r\n";
        TestMessage m = message("n@x", "=?UTF-8?Q?Soci=C3=A9t=C3=A9_G=C3=A9n=C3=A9rale?= <hr@acme.com>",
                "=?UTF-8?B?SW50ZXJ2aWV3IGludml0YXRpb24gLSBKYXZhIERldmVsb3Blcg==?=", "multipart/mixed; boundary=\"outer\"",
                nested, NOW);
        assertThat(EmailAlertSource.htmlOf(m)).startsWith("<pre>").contains("invite you to an interview");
        assertThat(source.handle(a, m, jobs)).isEqualTo("status");
        verify(tracker).record(any(), org.mockito.ArgumentMatchers.argThat(s -> s.sender().contains("Société Générale")
                && s.subject().equals("Interview invitation - Java Developer")));
        // A charset Java does not know is read as UTF-8 instead of losing the mail
        TestMessage odd = message("odd@x", "Acme HR <hr@acme.com>", "Interview", "text/html; charset=unknown-8bit",
                "<p>Interview at Acme</p>", NOW);
        assertThat(EmailAlertSource.htmlOf(odd)).contains("Interview at Acme");
    }

    @Test
    void aFailedCheckSavesWhatTestConnectionShows() {
        MailAccount proton = account("INBOX");
        proton.setLabel("Proton");
        proton.setProvider("proton");
        proton.setHost("127.0.0.1");
        MailAccount rediff = account("INBOX");
        rediff.setLabel("Rediff");
        rediff.setProvider("rediffpro");
        rediff.setHost("imap.rediffmailpro.com");
        MailAccount bridgeDown = account("INBOX");
        bridgeDown.setLabel("Bridge");
        bridgeDown.setProvider("proton");
        bridgeDown.setHost("127.0.0.1");
        MessagingException refused = new MessagingException("Connection refused");
        EmailAlertSource failing = new EmailAlertSource(mail, accounts, processed, tracker) {
            @Override
            List<RawJob> sync(MailAccount a) throws Exception {
                if (a == bridgeDown) throw refused;
                throw new AuthenticationFailedException("[AUTHENTICATIONFAILED] Invalid credentials");
            }
        };
        when(mail.enabled()).thenReturn(List.of(proton, rediff, bridgeDown));
        when(mail.ownerOf(any())).thenReturn(1L);                  // the admin owns the mailboxes
        assertThatThrownBy(failing::fetch).isInstanceOf(IllegalStateException.class);
        assertThat(proton.getLastError()).isEqualTo(MailAccountService.signInRefused("proton")).contains("Bridge password");
        assertThat(rediff.getLastError()).isEqualTo(MailAccountService.signInRefused("rediffpro")).contains("Rediffmail Pro");
        assertThat(bridgeDown.getLastError()).isEqualTo(MailAccountService.failureMessage(bridgeDown, refused))
                .endsWith(MailAccountService.BRIDGE_HINT);
        verify(accounts, times(3)).save(any());
        verify(tracker, never()).record(any(), any());
    }

    // ------------------------------------------------------------------ fakes

    /** A real MIME message with an IMAP-like received date; it fails on any attempt to change its flags. */
    static final class TestMessage extends MimeMessage {
        private final Date received;
        boolean headersGone;
        Folder dropConnection;

        TestMessage(String raw, Instant received) throws MessagingException {
            super(SESSION, new ByteArrayInputStream(raw.getBytes(StandardCharsets.UTF_8)));
            this.received = Date.from(received);
        }

        @Override public Date getReceivedDate() { return received; }

        @Override
        public String[] getHeader(String name) throws MessagingException {
            if (headersGone) throw new MessagingException("message gone");
            return super.getHeader(name);
        }

        @Override
        public Object getContent() throws java.io.IOException, MessagingException {
            if (dropConnection != null) throw new FolderClosedException(dropConnection, "connection lost");
            return super.getContent();
        }

        @Override
        public synchronized void setFlags(Flags flag, boolean set) {
            throw new AssertionError("a flag was changed in the mailbox");
        }
    }

    /** A folder that only allows reading. */
    static final class FakeFolder extends Folder {
        private final String name;
        private final List<Message> messages;
        boolean failOpen;
        boolean open;
        int openedMode = -1;
        Message[] fetched;
        FetchProfile fetchProfile;

        FakeFolder(Store store, String name, List<Message> messages) {
            super(store);
            this.name = name;
            this.messages = messages;
        }

        @Override public String getName() { return name; }
        @Override public String getFullName() { return name; }
        @Override public Folder getParent() { return null; }
        @Override public boolean exists() { return true; }
        @Override public Folder[] list(String pattern) { return new Folder[0]; }
        @Override public char getSeparator() { return '/'; }
        @Override public int getType() { return HOLDS_MESSAGES; }
        @Override public boolean create(int type) { throw new AssertionError("create"); }
        @Override public boolean hasNewMessages() { return false; }
        @Override public Folder getFolder(String n) { throw new AssertionError("getFolder"); }
        @Override public boolean delete(boolean recurse) { throw new AssertionError("delete"); }
        @Override public boolean renameTo(Folder f) { throw new AssertionError("rename"); }

        @Override
        public void open(int mode) throws MessagingException {
            if (failOpen) throw new MessagingException("[CANNOT] cannot select this folder");
            openedMode = mode;
            this.mode = mode;
            open = true;
        }

        @Override
        public void close(boolean expunge) {
            if (expunge) throw new AssertionError("expunge on close");
            open = false;
        }

        @Override public boolean isOpen() { return open; }
        @Override public Flags getPermanentFlags() { return new Flags(); }
        @Override public int getMessageCount() { return messages.size(); }
        @Override public Message getMessage(int n) { return messages.get(n - 1); }
        @Override public void appendMessages(Message[] msgs) { throw new AssertionError("append"); }
        @Override public Message[] expunge() { throw new AssertionError("expunge"); }
        @Override public Message[] search(SearchTerm term) { return messages.toArray(new Message[0]); }

        @Override
        public void fetch(Message[] msgs, FetchProfile fp) {
            fetched = msgs;
            fetchProfile = fp;
        }
    }
}
