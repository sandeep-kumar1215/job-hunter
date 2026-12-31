package com.jobhunter.contacts;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.jobhunter.model.Job;
import com.jobhunter.model.MailAccount;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserService;
import com.jobhunter.source.email.EmailAlertSource;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;

/**
 * A trusted status mail from a recruiter creates one contact linked to the application's job; reading it again adds no
 * duplicate. DMARC-failed mails, portals, applicant systems and your own mails create none.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:contact-capture-email-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",
        "jobhunter.research.file=target/test-research/company-lists.xlsx",
        "logging.file.name="
})
class ContactCaptureEmailTest {

    private static final Session SESSION = Session.getInstance(new Properties());
    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    @Autowired
    EmailAlertSource source;

    @Autowired
    ContactRepository contacts;

    @Autowired
    JobRepository jobs;

    @Autowired
    AppUserService users;

    AppUser admin;

    /** Contacts from mails belong to the admin (the owner of the mailboxes), so he must exist. */
    @BeforeEach
    void setUp() {
        admin = TestUsers.admin(users);
    }

    private static MailAccount account() {
        MailAccount a = new MailAccount();
        a.setId(1L);
        a.setLabel("Gmail");
        a.setUsername("sandeep.kumar@gmail.com");
        a.setReadAlerts(true);
        a.setTrackApplications(true);
        return a;
    }

    private static MimeMessage mail(String headers, String id, String from, String subject, String body) throws Exception {
        String raw = headers + "Message-ID: <" + id + ">\r\nFrom: " + from + "\r\nSubject: " + subject
                + "\r\nMIME-Version: 1.0\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n" + body;
        return new MimeMessage(SESSION, new ByteArrayInputStream(raw.getBytes(StandardCharsets.UTF_8))) {
            @Override
            public Date getReceivedDate() {
                return Date.from(NOW);
            }
        };
    }

    private static final String INTERVIEW = "Hi Sandeep,\r\nWe would like to invite you to an interview for the Java Developer "
            + "position at Zentrix.\r\nBest regards,\r\nPriya Sharma\r\nTalent Acquisition Specialist | Zentrix\r\n"
            + "M: +91 98765 43210\r\nlinkedin.com/in/priya-sharma-zx\r\n";

    @Test
    void statusMailCreatesOneLinkedContactAndASecondReadNoDuplicate() throws Exception {
        String from = "Priya Sharma <priya.sharma@zentrix-tech.in>";
        String kind = source.handle(account(), mail("", "iv1@zentrix", from, "Interview invitation - Java Developer", INTERVIEW),
                new ArrayList<>());
        assertThat(kind).isEqualTo("status");
        List<Contact> found = contacts.findByOwnerUserIdAndEmailIgnoreCaseOrderByIdAsc(admin.getId(), "priya.sharma@zentrix-tech.in");
        assertThat(found).hasSize(1);
        Contact c = found.get(0);
        assertThat(c.getName()).isEqualTo("Priya Sharma");
        assertThat(c.getRole()).isEqualTo("Talent Acquisition Specialist");
        assertThat(c.getPhone()).isEqualTo("+919876543210");
        assertThat(c.getLinkedinUrl()).isEqualTo("https://www.linkedin.com/in/priya-sharma-zx/");
        assertThat(c.getSource()).isEqualTo(Contact.SOURCE_EMAIL);
        assertThat(c.getVisibility()).isEqualTo(ContactVisibility.SUGGESTED);
        assertThat(c.getSourceDetail()).isEqualTo("E-mail: Interview invitation - Java Developer");
        assertThat(c.getJobId()).isNotNull();
        Job job = jobs.findById(c.getJobId()).orElseThrow();
        assertThat(c.getCompany()).isEqualTo(job.getCompany());

        // The same mail again (another folder or mailbox, a re-scan): no second contact
        source.handle(account(), mail("", "iv1@zentrix", from, "Interview invitation - Java Developer", INTERVIEW),
                new ArrayList<>());
        assertThat(contacts.findByOwnerUserIdAndEmailIgnoreCaseOrderByIdAsc(admin.getId(), "priya.sharma@zentrix-tech.in")).hasSize(1);
    }

    @Test
    void dmarcFailedPortalAtsAndOwnMailsCreateNoContact() throws Exception {
        long before = contacts.count();
        String failed = "Authentication-Results: mx.google.com; dmarc=fail (p=NONE) header.from=orbitsoft-labs.in\r\n";
        source.handle(account(), mail(failed, "f1@x", "Rahul Verma <rahul@orbitsoft-labs.in>",
                "Interview invitation - QA Engineer", INTERVIEW.replace("Priya Sharma", "Rahul Verma")), new ArrayList<>());
        source.handle(account(), mail("", "g1@x", "Orbitsoft Recruiting <no-reply@greenhouse.io>",
                "Interview invitation - QA Engineer", INTERVIEW), new ArrayList<>());
        source.handle(account(), mail("", "o1@x", "Sandeep Kumar <sandeep.kumar@gmail.com>",
                "Interview invitation - QA Engineer", INTERVIEW), new ArrayList<>());
        source.handle(account(), mail("", "n1@x", "Naukri <info@naukri.com>",
                "Your application was viewed by Orbitsoft", "Your application was viewed by Orbitsoft.\r\nRegards,\r\n"
                        + "Priya Sharma\r\n+91 98765 43210"), new ArrayList<>());
        assertThat(contacts.count()).isEqualTo(before);
    }
}
