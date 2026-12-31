package com.jobhunter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.Test;

import com.jobhunter.service.MailAccountService.AccountInput;
import com.jobhunter.service.MailAccountService.Preset;

import jakarta.mail.Store;

/** Mail-provider presets and IMAP session settings. No network: sessions and stores are only created, never connected. */
class MailPresetsTest {

    private static final Map<String, Preset> P = MailAccountService.PRESETS;

    @Test
    void idsAreUniqueLowercaseAndInOrder() {
        assertThat(P.keySet()).containsExactly("gmail", "workspace", "yahoo", "zoho", "zohopro", "icloud", "rediffpro",
                "proton", "outlook", "microsoft365", "custom");
        P.forEach((key, p) -> {
            assertThat(p.id()).isEqualTo(key);
            // create() lower-cases the provider it receives, so ids must be lower case to be found.
            assertThat(p.id()).isEqualTo(p.id().toLowerCase(Locale.ROOT));
        });
    }

    @Test
    void hostsAndPortsMatchTheResearch() {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("gmail", "imap.gmail.com:993");
        expected.put("workspace", "imap.gmail.com:993");
        expected.put("yahoo", "imap.mail.yahoo.com:993");
        expected.put("zoho", "imap.zoho.in:993");
        expected.put("zohopro", "imappro.zoho.in:993");
        expected.put("icloud", "imap.mail.me.com:993");
        expected.put("rediffpro", "imap.rediffmailpro.com:993");
        expected.put("proton", "127.0.0.1:1143");
        expected.put("outlook", "outlook.office365.com:993");
        expected.put("microsoft365", "outlook.office365.com:993");
        expected.put("custom", ":993");
        expected.forEach((id, hostPort) -> assertThat(P.get(id).host() + ":" + P.get(id).port()).as(id).isEqualTo(hostPort));
    }

    @Test
    void everyPresetHasNameAndHelpText() {
        for (Preset p : P.values()) {
            assertThat(p.name()).as(p.id()).isNotBlank();
            assertThat(p.passwordHelp()).as(p.id()).isNotBlank();
            assertThat(p.note()).as(p.id()).isNotNull();
        }
    }

    @Test
    void helpTextSaysWhatEachProviderNeeds() {
        assertThat(P.get("gmail").passwordHelp()).contains("2-Step Verification", "https://myaccount.google.com/apppasswords");
        assertThat(P.get("workspace").passwordHelp()).contains("admin", "app passwords");
        assertThat(P.get("workspace").note()).contains("personal mailbox");
        assertThat(P.get("yahoo").passwordHelp()).contains("https://login.yahoo.com/account/security", "Create app password");
        for (String zoho : new String[] {"zoho", "zohopro"}) {
            assertThat(P.get(zoho).passwordHelp()).as(zoho).contains("IMAP Access", "https://accounts.zoho.in");
        }
        assertThat(P.get("zoho").note()).contains("For newly signed-up users (Free plan), the IMAP Access feature will not be available");
        assertThat(P.get("zohopro").note()).contains("paid organisation");
        assertThat(P.get("icloud").passwordHelp()).contains("two-factor", "app-specific password", "https://account.apple.com");
        assertThat(P.get("rediffpro").passwordHelp()).contains("normal mailbox password");
        assertThat(P.get("rediffpro").note()).contains("Free @rediffmail.com accounts have no IMAP");
        assertThat(P.get("proton").passwordHelp()).contains("Paid Proton Mail plan", "Bridge password");
        assertThat(P.get("proton").note()).contains("SSL", "1143");
        assertThat(P.get("custom").note()).contains("OAuth", "STARTTLS");
    }

    @Test
    void outlookAndMicrosoft365SayPlainlyTheyNeedOAuth() {
        for (String id : new String[] {"outlook", "microsoft365"}) {
            Preset p = P.get(id);
            assertThat(MailAccountService.oauthOnly(id)).as(id).isTrue();
            assertThat(p.passwordHelp()).as(id).contains("Does not work", "OAuth", "this app does not support");
            assertThat(p.note()).as(id).contains("Gmail");
        }
        assertThat(MailAccountService.OAUTH_ONLY_MESSAGE).contains("OAuth", "does not support", "Forward", "Gmail");
        assertThat(MailAccountService.oauthOnly("gmail")).isFalse();
        assertThat(MailAccountService.oauthOnly(null)).isFalse();
    }

    @Test
    void oauthOnlyProvidersAreRejectedBeforeAnythingIsStored() {
        // Null repositories: the call must fail before any repository or encryption is touched.
        MailAccountService service = new MailAccountService(null, null, null);
        for (String provider : new String[] {"outlook", "OUTLOOK", "microsoft365"}) {
            AccountInput in = new AccountInput(null, provider, null, null, "me@example.com", "secret", null, null, null, null,
                    null, null);
            assertThatThrownBy(() -> service.create(1L, in)).as(provider)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(MailAccountService.OAUTH_ONLY_MESSAGE);
        }
    }

    private static AccountInput newMailbox(String provider, String folders, Boolean readSpam) {
        return new AccountInput(null, provider, null, null, "jobs@example.com", "secret", folders, null, null, null, null,
                readSpam);
    }

    @Test
    void aNewGmailOrWorkspaceMailboxReadsAllMailAndSpamOnlyWhenAsked() {
        for (String id : new String[] {"gmail", "workspace"}) {
            Preset p = P.get(id);
            assertThat(p.folders()).as(id).isEqualTo("[Gmail]/All Mail");
            assertThat(p.spamFolder()).as(id).isEqualTo("[Gmail]/Spam");
            // the form explains why: every job e-mail, also Promotions and archived ones; a mailbox only for jobs
            assertThat(p.note()).as(id).contains("[Gmail]/All Mail", "Promotions", "archived", "dedicated to jobs", "Spam");

            assertThat(MailAccountService.foldersFor(p, newMailbox(id, null, null))).as(id).isEqualTo("[Gmail]/All Mail");
            assertThat(MailAccountService.foldersFor(p, newMailbox(id, "", false))).as(id).isEqualTo("[Gmail]/All Mail");
            assertThat(MailAccountService.foldersFor(p, newMailbox(id, null, true))).as(id)
                    .isEqualTo("[Gmail]/All Mail, [Gmail]/Spam");
        }
    }

    @Test
    void typedFoldersAreKeptAndSpamIsAddedOnce() {
        Preset gmail = P.get("gmail");
        assertThat(MailAccountService.foldersFor(gmail, newMailbox("gmail", " INBOX ,JobAlerts,INBOX", null)))
                .isEqualTo("INBOX, JobAlerts");
        assertThat(MailAccountService.foldersFor(gmail, newMailbox("gmail", "[Gmail]/All Mail, [Gmail]/Spam", true)))
                .isEqualTo("[Gmail]/All Mail, [Gmail]/Spam");
        assertThat(MailAccountService.foldersFor(gmail, newMailbox("gmail", " , ", null))).isEqualTo("[Gmail]/All Mail");
    }

    @Test
    void otherProvidersReadTheInboxAndHaveNoSpamOption() {
        for (String id : new String[] {"yahoo", "zoho", "zohopro", "icloud", "rediffpro", "proton", "custom"}) {
            Preset p = P.get(id);
            assertThat(p.folders()).as(id).isEqualTo("INBOX");
            assertThat(p.spamFolder()).as(id).isNull();
            assertThat(MailAccountService.foldersFor(p, newMailbox(id, null, true))).as(id).isEqualTo("INBOX");
        }
    }

    @Test
    void aMissingGmailFolderSaysThatGmailMayNameItDifferently() {
        assertThat(MailAccountService.missingFolderMessage("JobAlerts"))
                .isEqualTo("Signed in, but the folder \"JobAlerts\" does not exist");
        assertThat(MailAccountService.missingFolderMessage("[Gmail]/All Mail"))
                .contains("does not exist", "[Google Mail]/All Mail", "another language");
    }

    @Test
    void passwordsAreCleanedPerProvider() {
        assertThat(MailAccountService.cleanPassword("gmail", "abcd efgh ijkl mnop")).isEqualTo("abcdefghijklmnop");
        assertThat(MailAccountService.cleanPassword("custom", "ab cd")).isEqualTo("abcd");
        assertThat(MailAccountService.cleanPassword(null, "ab cd")).isEqualTo("abcd");
        // Rediffmail Pro takes the normal mailbox password: keep it exactly as typed.
        assertThat(MailAccountService.cleanPassword("rediffpro", "my pass word")).isEqualTo("my pass word");
    }

    @Test
    void signInRefusedMessagesFitTheProvider() {
        assertThat(MailAccountService.signInRefused("gmail")).contains("app password");
        assertThat(MailAccountService.signInRefused(null)).contains("app password");
        assertThat(MailAccountService.signInRefused("proton")).contains("Bridge password");
        assertThat(MailAccountService.signInRefused("rediffpro")).contains("mailbox password");
        assertThat(MailAccountService.signInRefused("outlook")).isEqualTo(MailAccountService.OAUTH_ONLY_MESSAGE);
    }

    @Test
    void internetHostsKeepFullTlsChecks() {
        for (String host : new String[] {"imap.gmail.com", "outlook.office365.com", "imap.zoho.in",
                // look-alikes and other names never get the local exception
                "localhost.example.com", "127.0.0.1.example.com", "mylocalhost", "127.0.0.2", "::1", ""}) {
            Properties p = MailAccountService.session(host, 993).getProperties();
            assertThat(p.getProperty("mail.store.protocol")).as(host).isEqualTo("imaps");
            assertThat(p.getProperty("mail.imaps.host")).as(host).isEqualTo(host);
            assertThat(p.getProperty("mail.imaps.port")).as(host).isEqualTo("993");
            assertThat(p.getProperty("mail.imaps.ssl.enable")).as(host).isEqualTo("true");
            assertThat(p.getProperty("mail.imaps.ssl.checkserveridentity")).as(host).isEqualTo("true");
            assertThat(p.getProperty("mail.imaps.ssl.trust")).as(host).isNull();
            assertThat(p.getProperty("mail.imaps.ssl.socketFactory")).as(host).isNull();
            assertThat(p.getProperty("mail.imaps.connectiontimeout")).as(host).isEqualTo("20000");
            assertThat(p.getProperty("mail.imaps.timeout")).as(host).isEqualTo("60000");
            assertThat(p.getProperty("mail.imaps.writetimeout")).as(host).isEqualTo("20000");
        }
    }

    @Test
    void protonBridgeOnThisComputerTrustsOnlyThatHost() {
        for (String host : new String[] {"127.0.0.1", "localhost", "LocalHost"}) {
            Properties p = MailAccountService.session(host, 1143).getProperties();
            assertThat(p.getProperty("mail.imaps.ssl.enable")).as(host).isEqualTo("true");
            // Angus Mail trusts a certificate only for the hosts listed here; the list is just this one loopback host.
            assertThat(p.getProperty("mail.imaps.ssl.trust")).as(host).isEqualTo(host);
            assertThat(p.getProperty("mail.imaps.ssl.checkserveridentity")).as(host).isEqualTo("false");
            assertThat(p.getProperty("mail.imaps.port")).as(host).isEqualTo("1143");
        }
    }

    @Test
    void theLocalExceptionDoesNotLeakIntoOtherSessions() {
        MailAccountService.session("127.0.0.1", 1143);
        Properties gmail = MailAccountService.session("imap.gmail.com", 993).getProperties();
        assertThat(gmail.getProperty("mail.imaps.ssl.trust")).isNull();
        assertThat(gmail.getProperty("mail.imaps.ssl.checkserveridentity")).isEqualTo("true");
        assertThat(System.getProperty("mail.imaps.ssl.trust")).isNull();
    }

    @Test
    void callersStillGetAnSslStore() throws Exception {
        // EmailAlertSource and test() ask for "imaps"; the Bridge preset must keep working with that.
        for (String host : new String[] {"127.0.0.1", "imap.gmail.com"}) {
            try (Store store = MailAccountService.session(host, 993).getStore("imaps")) {
                assertThat(store.getClass().getName()).as(host).isEqualTo("org.eclipse.angus.mail.imap.IMAPSSLStore");
                assertThat(store.isConnected()).isFalse();
            }
        }
    }
}
