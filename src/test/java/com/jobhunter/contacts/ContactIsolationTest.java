package com.jobhunter.contacts;

import static com.jobhunter.contacts.TestUsers.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.AppUserService;
import com.jobhunter.userdata.UserJob;
import com.jobhunter.userdata.UserJobRepository;

/** Two visitors never see or change each other's contacts; the admin can read anybody's ("view as"). */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:contacts-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class ContactIsolationTest {

    @Autowired WebApplicationContext ctx;
    @Autowired ContactService service;
    @Autowired ContactRepository contacts;
    @Autowired JobRepository jobs;
    @Autowired UserJobRepository userJobs;
    @Autowired AppUserService users;
    @Autowired AppUserRepository userRepo;
    MockMvc mvc;
    AppUser admin;
    AppUser asha;
    AppUser bilal;

    @BeforeEach
    void setUp() {
        contacts.deleteAll();
        mvc = MockMvcBuilders.webAppContextSetup(ctx).apply(springSecurity()).build();
        admin = TestUsers.admin(users);
        asha = TestUsers.visitor(users, userRepo, "asha");
        bilal = TestUsers.visitor(users, userRepo, "bilal");
    }

    private Contact contactOf(AppUser owner, String name, String email) {
        return service.create(owner.getId(), Map.of("name", name, "email", email, "notes", "private notes of " + name));
    }

    @Test
    void aVisitorSeesOnlyHisOwnContactsEvenWhenHeAsksForAnotherUser() throws Exception {
        contactOf(asha, "Priya Sharma", "priya@acme.example");
        contactOf(bilal, "Rahul Verma", "rahul@globex.example");

        mvc.perform(get("/api/contacts").with(as(bilal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].name").value("Rahul Verma"))
                .andExpect(jsonPath("$.companies.length()").value(0));
        // a visitor's ?userId= is ignored: still his own list
        mvc.perform(get("/api/contacts").param("userId", String.valueOf(asha.getId())).with(as(bilal)))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].name").value("Rahul Verma"));
        // the admin may read Asha's list ("view as")
        mvc.perform(get("/api/contacts").param("userId", String.valueOf(asha.getId())).with(as(admin)))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].name").value("Priya Sharma"));
    }

    @Test
    void anotherUsersContactIdGives404ForChangeDeleteAndSuggest() throws Exception {
        Contact ashas = contactOf(asha, "Priya Sharma", "priya@acme.example");

        mvc.perform(patch("/api/contacts/" + ashas.getId()).with(as(bilal)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"notes\":\"hacked\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/contacts/" + ashas.getId()).with(as(bilal)).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/contacts/" + ashas.getId() + "/suggest").with(as(bilal)).with(csrf()))
                .andExpect(status().isNotFound());

        Contact unchanged = contacts.findById(ashas.getId()).orElseThrow();
        assertThat(unchanged.getNotes()).isEqualTo("private notes of Priya Sharma");
        assertThat(unchanged.getVisibility()).isEqualTo(ContactVisibility.PRIVATE);
    }

    @Test
    void theExportHoldsOnlyTheUsersOwnContacts() throws Exception {
        contactOf(asha, "Priya Sharma", "priya@acme.example");
        contactOf(bilal, "Rahul Verma", "rahul@globex.example");

        String csv = new String(mvc.perform(get("/api/contacts/export.csv").with(as(bilal)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);

        assertThat(csv).contains("Rahul Verma").doesNotContain("Priya Sharma", "priya@acme.example");

        // a visitor's ?userId= is ignored; the admin may export Asha's contacts ("view as")
        String asked = new String(mvc.perform(get("/api/contacts/export.csv").param("userId", String.valueOf(asha.getId()))
                .with(as(bilal))).andReturn().getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(asked).contains("Rahul Verma").doesNotContain("Priya Sharma");
        String viewedAs = new String(mvc.perform(get("/api/contacts/export.csv").param("userId", String.valueOf(asha.getId()))
                .with(as(admin))).andReturn().getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(viewedAs).contains("Priya Sharma").doesNotContain("Rahul Verma");
    }

    @Test
    void theJobStatusShownWithAContactIsTheViewersOwn() throws Exception {
        Job job = new Job();
        job.setDedupeKey("isolation|java");
        job.setSource("paste");
        job.setTitle("Java Developer");
        job.setCompany("Acme");
        job.setUrl("https://jobs.example.com/isolation-java");
        job.setFirstSeen(Instant.now());
        job = jobs.save(job);
        service.create(asha.getId(), Map.of("name", "Priya", "jobId", job.getId()));
        service.create(bilal.getId(), Map.of("name", "Rahul", "jobId", job.getId()));
        UserJob applied = new UserJob(asha.getId(), job.getId());
        applied.setStatus(JobStatus.APPLIED);
        userJobs.save(applied);

        mvc.perform(get("/api/contacts").with(as(asha))).andExpect(jsonPath("$.items[0].jobStatus").value("APPLIED"));
        mvc.perform(get("/api/contacts").with(as(bilal))).andExpect(jsonPath("$.items[0].jobStatus").value("NEW"));
        assertThat(service.countByJobIds(bilal.getId(), java.util.List.of(job.getId()))).containsEntry(job.getId(), 1);
    }
}
