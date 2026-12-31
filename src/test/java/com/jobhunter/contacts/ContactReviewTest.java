package com.jobhunter.contacts;

import static com.jobhunter.contacts.TestUsers.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.AppUserService;

import jakarta.persistence.EntityManagerFactory;

/** Regression tests for the review of the HR contacts feature (same context as ContactApiTest). */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:contacts-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class ContactReviewTest {

    @Autowired WebApplicationContext ctx;
    @Autowired ContactService service;
    @Autowired ContactRepository contacts;
    @Autowired JobRepository jobs;
    @Autowired AppUserService users;
    @Autowired AppUserRepository userRepo;
    @Autowired EntityManagerFactory emf;
    MockMvc mvc;
    AppUser me;

    @BeforeEach
    void setUp() {
        contacts.deleteAll();
        jobs.deleteAll();
        service.setClock(Clock.fixed(Instant.parse("2026-12-22T06:00:00Z"), ZoneId.of("Asia/Kolkata")));
        mvc = MockMvcBuilders.webAppContextSetup(ctx).apply(springSecurity()).build();
        me = TestUsers.visitor(users, userRepo, "review-visitor");
    }

    private Job job(String title, String company) {
        Job j = new Job();
        j.setDedupeKey(title + "|" + company);
        j.setSource("paste");
        j.setTitle(title);
        j.setCompany(company);
        j.setUrl("https://jobs.example.com/" + title.replace(' ', '-'));
        j.setFirstSeen(Instant.now());
        return jobs.save(j);
    }

    private Contact contact(String name, String email, String phone, Long jobId) {
        Contact c = new Contact();
        c.setOwnerUserId(me.getId());
        c.setName(name);
        c.setEmail(email);
        c.setPhone(phone);
        c.setJobId(jobId);
        c.setSource(Contact.SOURCE_MANUAL);
        c.setStatus(Contact.TO_CONTACT);
        c.setCreatedAt(Instant.now());
        return contacts.save(c);
    }

    private Contact captured(String name, String email, String phone) {
        Contact c = new Contact();
        c.setOwnerUserId(me.getId());
        c.setName(name);
        c.setEmail(email);
        c.setPhone(phone);
        return c;
    }

    @Test
    void sharedMailboxIsNotMixedIntoAnotherPerson() {
        Contact priya = contact("Priya Sharma", "hr@acme.example", null, null);

        Contact saved = service.upsertCaptured(captured("Rahul Verma", "HR@acme.example", "+91 91234 56789"));
        assertThat(saved.getId()).isNotEqualTo(priya.getId());
        assertThat(contacts.findById(priya.getId()).orElseThrow().getPhone()).isNull();   // Rahul's phone stays off Priya

        // Rahul again (same mailbox, his phone in another form) -> his own record, not Priya's and not a third one
        assertThat(service.upsertCaptured(captured("Rahul V", "hr@acme.example", "091234 56789")).getId()).isEqualTo(saved.getId());
        // the same person with a fuller name still merges ("Priya" / "Priya Sharma")
        Contact p2 = captured("Priya", "hr@acme.example", null);
        p2.setRole("Talent Acquisition");
        Contact merged = service.upsertCaptured(p2);
        assertThat(merged.getId()).isEqualTo(priya.getId());
        assertThat(merged.getName()).isEqualTo("Priya Sharma");
        assertThat(contacts.count()).isEqualTo(2);

        assertThat(ContactService.sameName("Mr. Rahul", "Mr. Amit")).isFalse();
        assertThat(ContactService.sameName("R. Sharma", "Rahul Sharma")).isTrue();
        assertThat(ContactService.sameName("HR Team", "Priya")).isFalse();
        assertThat(ContactService.sameName("HR Team", "hr  team")).isTrue();
        assertThat(ContactService.sameName(null, "Priya")).isTrue();
    }

    @Test
    void searchFindsPhonesTypedWithTrunkZero() {
        contact("Priya", null, "+919876543210", null);
        assertThat(service.search(me.getId(), "098765 43210", null, null, null, false)).hasSize(1);
        assertThat(service.search(me.getId(), "0091 98765 43210", null, null, null, false)).hasSize(1);
        assertThat(service.search(me.getId(), "98765", null, null, null, false)).hasSize(1);
        assertThat(service.search(me.getId(), "12345", null, null, null, false)).isEmpty();
    }

    @Test
    void companyFilterListFollowsTheData() throws Exception {
        service.create(me.getId(), Map.of("name", "A", "company", "Acme Pvt Ltd"));
        service.create(me.getId(), Map.of("name", "B", "company", "Acme Technologies"));   // same company key "acme"
        Contact g = service.create(me.getId(), Map.of("name", "C", "company", "Globex"));
        mvc.perform(get("/api/contacts").with(as(me)))
                .andExpect(jsonPath("$.companies.length()").value(2))
                .andExpect(jsonPath("$.companies[1]").value("Globex"));
        mvc.perform(delete("/api/contacts/" + g.getId()).with(as(me)).with(csrf()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/contacts").with(as(me)))
                .andExpect(jsonPath("$.companies.length()").value(1));
    }

    @Test
    void csvEscapesFormulasAfterLeadingSpaceOrLineBreak() {
        assertThat(ContactsController.cell(" =1+1")).isEqualTo("\"' =1+1\"");
        assertThat(ContactsController.cell("\r=HYPERLINK(\"x\")")).isEqualTo("\"' =HYPERLINK(\"\"x\"\")\"");
        assertThat(ContactsController.cell("\n@SUM(1)")).isEqualTo("\"' @SUM(1)\"");
        assertThat(ContactsController.cell("\tx")).isEqualTo("\"'\tx\"");
        assertThat(ContactsController.cell("Priya")).isEqualTo("\"Priya\"");
        assertThat(ContactsController.cell("  ")).isEqualTo("\"  \"");
    }

    @Test
    void aPageOfJobsCountsItsContactsWithOneQuery() {
        List<Long> jobIds = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Job j = job("Java Developer " + i, "Acme " + i);
            jobIds.add(j.getId());
            if (i < 2) contact("HR " + i, null, null, j.getId());
        }
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        boolean was = stats.isStatisticsEnabled();
        stats.setStatisticsEnabled(true);
        stats.clear();
        try {
            Map<Long, Integer> counts = service.countByJobIds(me.getId(), jobIds);
            assertThat(counts).hasSize(2).containsEntry(jobIds.get(0), 1).containsEntry(jobIds.get(1), 1);
            long grouped = stats.getQueryStatistics(
                    "select c.jobId, count(c) from Contact c where c.ownerUserId = :owner and c.jobId in :ids group by c.jobId")
                    .getExecutionCount();
            assertThat(grouped).isEqualTo(1);
        } finally {
            stats.setStatisticsEnabled(was);
        }
    }
}
