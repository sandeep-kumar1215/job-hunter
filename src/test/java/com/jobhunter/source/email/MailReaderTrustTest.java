package com.jobhunter.source.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jobhunter.model.ApplicationEvent.Kind;
import com.jobhunter.model.MailAccount;
import com.jobhunter.repo.MailAccountRepository;
import com.jobhunter.repo.ProcessedEmailRepository;
import com.jobhunter.service.ApplicationTracker;
import com.jobhunter.service.MailAccountService;
import com.jobhunter.source.RawJob;
import com.jobhunter.source.email.EmailAlertSource.Dmarc;
import com.jobhunter.source.email.MailReaderRobustnessTest.TestMessage;

import jakarta.mail.MessagingException;

/**
 * Who sent it: a forged From address (DMARC fail) is an unknown sender, career-site links and career-site platforms
 * count only after a DMARC pass, a job list from an employer is not an application, and your own address is yours.
 */
class MailReaderTrustTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private static final String GMAIL_PASS = "mx.google.com;\r\n       dkim=pass header.i=@linkedin.com header.s=proddkim1024 "
            + "header.b=Ab1;\r\n       spf=pass (google.com: domain of s-1@bounce.linkedin.com designates 108.174.3.12 as permitted "
            + "sender) smtp.mailfrom=s-1@bounce.linkedin.com;\r\n       dmarc=pass (p=REJECT sp=REJECT dis=NONE) header.from=linkedin.com";

    private final ApplicationTracker tracker = mock(ApplicationTracker.class);
    private final EmailAlertSource source = new EmailAlertSource(mock(MailAccountService.class), mock(MailAccountRepository.class),
            mock(ProcessedEmailRepository.class), tracker);

    private static MailAccount account() {
        MailAccount a = new MailAccount();
        a.setId(1L);
        a.setLabel("Gmail");
        a.setUsername("me@gmail.com");
        a.setReadAlerts(true);
        a.setTrackApplications(true);
        return a;
    }

    /** A mail with the given Authentication-Results headers (topmost first), as the receiving servers add them. */
    private static TestMessage mail(String from, String subject, String html, String... authResults) throws MessagingException {
        StringBuilder headers = new StringBuilder();
        for (String ar : authResults) headers.append("Authentication-Results: ").append(ar).append("\r\n");
        return MailReaderRobustnessTest.message(headers.toString(), "x@x", from, subject, "text/html; charset=UTF-8", html, NOW);
    }

    @Test
    void dmarcResultsAreReadTolerantly() {
        assertThat(EmailAlertSource.dmarcResult(GMAIL_PASS, "linkedin.com")).isEqualTo("pass");
        assertThat(EmailAlertSource.dmarcResult("mx.google.com; dmarc=fail (p=QUARANTINE sp=QUARANTINE dis=QUARANTINE) "
                + "header.from=naukri.com", "naukri.com")).isEqualTo("fail");
        // Outlook and Yahoo spellings, upper case, a comment stuck to the value
        assertThat(EmailAlertSource.dmarcResult("spf=pass (sender IP is 1.2.3.4) smtp.mailfrom=linkedin.com; dkim=pass "
                + "(signature was verified) header.d=linkedin.com;dmarc=pass action=none header.from=linkedin.com;compauth=pass "
                + "reason=100", "linkedin.com")).isEqualTo("pass");
        assertThat(EmailAlertSource.dmarcResult("atlas.mail.yahoo.com; DMARC=PASS(p=REJECT) header.from=LinkedIn.com;", "linkedin.com"))
                .isEqualTo("pass");
        assertThat(EmailAlertSource.dmarcResult("x; dmarc=bestguesspass action=none header.from=acme.com", "acme.com"))
                .isEqualTo("bestguesspass");
        // A verdict about another domain is not about this sender
        assertThat(EmailAlertSource.dmarcResult("mx.google.com; dmarc=fail header.from=evil.example", "linkedin.com")).isNull();
        // Broken or empty values never throw
        assertThat(EmailAlertSource.dmarcResult("garbage ((( ; dmarc", "acme.com")).isNull();
        assertThat(EmailAlertSource.dmarcResult("mx; dmarc=", "acme.com")).isNull();
        assertThat(EmailAlertSource.dmarcResult(null, "acme.com")).isNull();
        assertThat(EmailAlertSource.dmarcResult("(" + "(".repeat(5_000) + "dmarc=pass", "acme.com")).isNull();
    }

    @Test
    void onlyTheTopmostResultCanPassAndAnyFailCounts() throws Exception {
        String html = "<p>hi</p>";
        assertThat(EmailAlertSource.dmarc(mail("LinkedIn <jobs-noreply@linkedin.com>", "s", html), "linkedin.com"))
                .isEqualTo(Dmarc.ABSENT);
        assertThat(EmailAlertSource.dmarc(mail("LinkedIn <jobs-noreply@linkedin.com>", "s", html, GMAIL_PASS), "linkedin.com"))
                .isEqualTo(Dmarc.PASS);
        // A sender can add an Authentication-Results header of its own further down: it never makes a pass
        assertThat(EmailAlertSource.dmarc(mail("LinkedIn <jobs-noreply@evil.example>", "s", html,
                "mx.google.com; dmarc=none header.from=evil.example", "forged; dmarc=pass header.from=evil.example"),
                "evil.example")).isEqualTo(Dmarc.OTHER);
        assertThat(EmailAlertSource.dmarc(mail("LinkedIn <jobs-noreply@evil.example>", "s", html,
                "mx.google.com; spf=pass smtp.mailfrom=evil.example", "forged.example; dmarc=pass header.from=evil.example"),
                "evil.example")).isEqualTo(Dmarc.OTHER);
        // iCloud adds one header per check, all from its own servers
        assertThat(EmailAlertSource.dmarc(mail("LinkedIn <jobs-noreply@linkedin.com>", "s", html,
                "bimi.icloud.com; bimi=skipped reason=\"insufficient dmarc\"", "dmarc.icloud.com; dmarc=pass header.from=linkedin.com",
                "dkim-verifier.icloud.com; dkim=pass (2048-bit key) header.d=linkedin.com"), "linkedin.com")).isEqualTo(Dmarc.PASS);
        assertThat(EmailAlertSource.dmarc(mail("LinkedIn <jobs-noreply@linkedin.com>", "s", html, GMAIL_PASS,
                "relay.example; dmarc=fail header.from=linkedin.com"), "linkedin.com")).isEqualTo(Dmarc.FAIL);
        TestMessage forwarded = MailReaderRobustnessTest.message("Authentication-Results: " + GMAIL_PASS + "\r\n"
                + "ARC-Authentication-Results: i=1; mx.microsoft.com 1; dmarc=fail action=quarantine header.from=linkedin.com\r\n",
                "f@x", "LinkedIn <jobs-noreply@linkedin.com>", "s", "text/html", html, NOW);
        assertThat(EmailAlertSource.dmarc(forwarded, "linkedin.com")).isEqualTo(Dmarc.FAIL);
    }

    @Test
    void aForgedPortalSenderIsAnUnknownSender() throws Exception {
        String html = "<p>Your application was viewed by Acme.</p>"
                + "<a href=\"https://www.linkedin.com/comm/jobs/view/4012345678/\">Java Developer</a><p>Acme · Pune</p>";
        String subject = "Your application was viewed by Acme";
        // Control: the real LinkedIn (DMARC pass) gives the portal's "viewed" template
        assertThat(source.handle(account(), mail("LinkedIn <jobs-noreply@linkedin.com>", subject, html, GMAIL_PASS), new ArrayList<>()))
                .isEqualTo("status");
        verify(tracker).record(any(), argThat(s -> s.kind() == Kind.VIEWED && "Acme".equals(s.company())));
        reset(tracker);
        // The same mail with a forged From address: no portal template, no portal company
        List<RawJob> jobs = new ArrayList<>();
        source.handle(account(), mail("LinkedIn <jobs-noreply@linkedin.com>", subject, html,
                "mx.google.com; dmarc=fail (p=REJECT sp=REJECT dis=NONE) header.from=linkedin.com"), jobs);
        verify(tracker, never()).record(any(), argThat(s -> "Acme".equals(s.company())));
        assertThat(jobs).noneMatch(j -> j.source().equals("email:linkedin"));
    }

    @Test
    void careerSiteLinksCountOnlyAfterADmarcPass() throws Exception {
        String html = "<p>New jobs for you</p>"
                + "<a href=\"https://careers.acme.com/global/en/job/R12345/Java-Developer\">Java Developer</a><p>Acme · Pune</p>"
                + "<a href=\"https://careers.acme.com/global/en/job/R12346/QA-Engineer\">QA Engineer</a><p>Acme · Pune</p>";
        String pass = "mx.google.com; dmarc=pass (p=REJECT) header.from=acme.com";
        List<RawJob> jobs = new ArrayList<>();
        assertThat(source.handle(account(), mail("Acme Careers <jobs@acme.com>", "New jobs for you at Acme", html, pass), jobs))
                .isEqualTo("alert");
        assertThat(jobs).hasSize(2);
        for (String[] results : new String[][] {{}, {"mx.google.com; dmarc=none header.from=acme.com"},
                {"mx.google.com; dmarc=fail header.from=acme.com"}}) {
            List<RawJob> none = new ArrayList<>();
            source.handle(account(), mail("Acme Careers <jobs@acme.com>", "New jobs for you at Acme", html, results), none);
            assertThat(none).as(String.join(",", results)).isEmpty();
        }
        // A career-site platform as the sender: links on any host count only after a pass
        String phenom = "mx.google.com; dmarc=pass header.from=phenompeople.com";
        List<RawJob> viaPlatform = new ArrayList<>();
        source.handle(account(), mail("Acme Talent <noreply@phenompeople.com>", "Jobs at Acme", html, phenom), viaPlatform);
        assertThat(viaPlatform).hasSize(2);
        List<RawJob> unproven = new ArrayList<>();
        source.handle(account(), mail("Acme Talent <noreply@phenompeople.com>", "Jobs at Acme", html), unproven);
        assertThat(unproven).isEmpty();
    }

    @Test
    void anEmployersJobListIsNotAnApplication() throws Exception {
        String thanks = "<p>Thank you for your interest in careers at Acme! We have received your application.</p>";
        String one = "<a href=\"https://boards.greenhouse.io/acme/jobs/4012345\">Java Developer</a>";
        String list = "<p>Here are open roles that match your interests:</p>" + one
                + "<a href=\"https://boards.greenhouse.io/acme/jobs/4012346\">QA Engineer</a>"
                + "<a href=\"https://boards.greenhouse.io/acme/jobs/4012347\">Data Analyst</a>";
        String subject = "Thank you for your interest in Acme";
        // Control: a confirmation that links one job is an application
        assertThat(source.handle(account(), mail("Acme Careers <careers@acme.com>", subject, thanks + one), new ArrayList<>()))
                .isEqualTo("status");
        verify(tracker).record(any(), any());
        reset(tracker);
        // The same words above a list of jobs: the subject does not read like an alert, so before this fix the list was
        // never counted and the mail became an application at Acme
        for (boolean readAlerts : new boolean[] {true, false}) {
            MailAccount a = account();
            a.setReadAlerts(readAlerts);
            assertThat(source.handle(a, mail("Acme Careers <careers@acme.com>", subject, thanks + list), new ArrayList<>()))
                    .isNotEqualTo("status");
        }
        verify(tracker, never()).record(any(), any());
    }

    @Test
    void yourOwnAddressIsRecognisedForEveryProvider() {
        MailAccount gmail = account();
        assertThat(EmailAlertSource.ownAddress(gmail, "me@gmail.com")).isTrue();
        assertThat(EmailAlertSource.ownAddress(gmail, "hr@acme.com")).isFalse();
        MailAccount icloud = account();
        icloud.setUsername("Sandeep.K");                                   // iCloud: the part before the @
        assertThat(EmailAlertSource.ownAddress(icloud, "sandeep.k@icloud.com")).isTrue();
        assertThat(EmailAlertSource.ownAddress(icloud, "sandeep.k@me.com")).isTrue();
        assertThat(EmailAlertSource.ownAddress(icloud, "sandeep.k@acme.com")).isFalse();
        assertThat(EmailAlertSource.ownAddress(icloud, "")).isFalse();
    }

    @Test
    void aMailYouSentYourselfIsIgnoredNowThatAllMailHoldsTheSentMail() throws Exception {
        // A job alert forwarded to a friend sits in [Gmail]/All Mail (new Gmail mailboxes' folder) like any other mail
        String alert = "<a href=\"https://www.linkedin.com/comm/jobs/view/4012345678/\">Java Developer</a><p>Acme · Pune</p>";
        List<RawJob> jobs = new ArrayList<>();

        assertThat(source.handle(account(), mail("Me <me@gmail.com>", "Fwd: 25 new jobs for you", alert), jobs))
                .isEqualTo("other");
        assertThat(jobs).isEmpty();
        // the same alert from somebody else is read
        assertThat(source.handle(account(), mail("Friend <friend@gmail.com>", "Fwd: 25 new jobs for you", alert), jobs))
                .isEqualTo("alert");
        assertThat(jobs).hasSize(1);
    }

    @Test
    void bareLinksInPlainTextStopAtEscapedBrackets() throws Exception {
        TestMessage plain = MailReaderRobustnessTest.message("p@x", "Acme <hr@acme.com>", "Your application",
                "text/plain; charset=UTF-8", "Apply here: <https://boards.greenhouse.io/acme/jobs/4012345?a=1&b=2>.", NOW);
        assertThat(EmailAlertSource.htmlOf(plain))
                .contains("<a href=\"https://boards.greenhouse.io/acme/jobs/4012345?a=1&amp;b=2\">")
                .doesNotContain("&gt;\">");
    }
}
