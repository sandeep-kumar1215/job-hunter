package com.jobhunter.contacts;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.AppUserService;
import com.jobhunter.service.IngestService;
import com.jobhunter.service.PasteService;

/**
 * A pasted post creates one contact linked to its job, owned by the admin and waiting for his approval (SUGGESTED);
 * pasting the same post again creates no duplicate, and a visitor's own contact is never merged with it.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:contact-capture-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",
        "jobhunter.research.file=target/test-research/company-lists.xlsx",
        "logging.file.name="
})
class ContactCapturePasteTest {

    private static final String POST = "Hiring: Java Developer (Spring Boot) | Acme Technologies | Bengaluru\n"
            + "Experience: 2-5 years, CTC 12-18 LPA\n"
            + "Apply: https://careers.acme-test.in/jobs/java-developer-4711\n"
            + "Interested candidates share CV at hr@acme-test.in / WhatsApp 98765 43210 (Priya, Talent Acquisition)";

    @Autowired PasteService paste;
    @Autowired ContactRepository contacts;
    @Autowired ContactService contactService;
    @Autowired JobRepository jobs;
    @Autowired AppUserService users;
    @Autowired AppUserRepository userRepo;
    AppUser admin;

    @BeforeEach
    void setUp() {
        admin = TestUsers.admin(users);
        TestUsers.logIn(admin);                                    // pasting a post is the admin's job
    }

    @AfterEach
    void tearDown() {
        TestUsers.logOut();
    }

    /** The admin's contacts linked to this job (contacts are always read for one owner). */
    private List<Contact> adminsContactsForJob(Job job) {
        return contactService.search(admin.getId(), null, null, job.getId(), null, false);
    }

    @Test
    void aPastedPostCreatesOneSuggestedContactOfTheAdminAndNoDuplicateWhenPastedAgain() {
        AppUser visitor = TestUsers.visitor(users, userRepo, "paste-visitor");
        Contact visitorsOwn = contactService.create(visitor.getId(), Map.of("name", "Priya", "email", "hr@acme-test.in"));

        IngestService.Result first = paste.paste(POST, "WhatsApp");
        assertThat(first.added()).isEqualTo(1);
        Job job = first.addedJobs().get(0);

        List<Contact> saved = adminsContactsForJob(job);
        assertThat(saved).hasSize(1);
        Contact c = saved.get(0);
        assertThat(c.getName()).isEqualTo("Priya");
        assertThat(c.getRole()).isEqualTo("Talent Acquisition");
        assertThat(c.getEmail()).isEqualTo("hr@acme-test.in");
        assertThat(c.getPhone()).isEqualTo("+919876543210");
        assertThat(c.getSource()).isEqualTo(Contact.SOURCE_POST);
        assertThat(c.getSourceDetail()).isEqualTo("WhatsApp paste");
        assertThat(c.getOwnerUserId()).isEqualTo(admin.getId());
        assertThat(c.getVisibility()).isEqualTo(ContactVisibility.SUGGESTED);

        // the visitor's contact with the same e-mail was not touched (merging stays within the admin's contacts)
        Contact untouched = contacts.findById(visitorsOwn.getId()).orElseThrow();
        assertThat(untouched.getPhone()).isNull();
        assertThat(untouched.getJobId()).isNull();

        IngestService.Result second = paste.paste(POST, "WhatsApp");
        assertThat(second.added()).isZero();                       // the same job, seen again
        assertThat(contacts.findAll()).filteredOn(x -> job.getId().equals(x.getJobId())).hasSize(1);   // no copy for anybody
        assertThat(contacts.findByOwnerUserIdAndEmailIgnoreCaseOrderByIdAsc(admin.getId(), "hr@acme-test.in")).hasSize(1);
        assertThat(jobs.findById(job.getId())).isPresent();
    }

    @Test
    void aPostWithoutContactsSavesNone() {
        long before = contacts.count();
        paste.paste("Hiring Salesforce Developer, Pune, 3-6 yrs, Req ID 1234567890\nApply: https://jobs.example-co.in/sf-dev-99", "");
        assertThat(contacts.count()).isEqualTo(before);
    }
}
