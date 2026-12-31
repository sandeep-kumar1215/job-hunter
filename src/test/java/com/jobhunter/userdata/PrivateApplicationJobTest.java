package com.jobhunter.userdata;

import static com.jobhunter.userdata.TestData.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.model.ApplicationEvent;
import com.jobhunter.model.ApplicationEvent.Kind;
import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;
import com.jobhunter.service.ApplicationTracker;
import com.jobhunter.service.IngestService;
import com.jobhunter.source.RawJob;

/**
 * A job the tracker makes from one user's application e-mail holds that e-mail's text (greeting, name, recruiter's
 * address). It is that user's alone: another user cannot open it by its id, another mailbox's mail never joins it,
 * and it loses the text once a public job feed lists the same posting.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:userdata-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class PrivateApplicationJobTest {

    /** Words that only the owner's e-mail contains. */
    private static final String PRIVATE_TEXT = "Dear Meera, thank you for applying. Your candidate number is 4471.";

    @Autowired WebApplicationContext context;
    @Autowired AppUserRepository userRepo;
    @Autowired ApplicationTracker tracker;
    @Autowired IngestService ingest;
    @Autowired JobRepository jobs;
    @Autowired UserJobRepository userJobs;
    MockMvc mvc;
    AppUser owner;
    AppUser visitor;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        // A visitor whose mailbox reports his applications (the admin does not apply for jobs)
        owner = TestData.account(userRepo, UserRole.VISITOR, "owner");
        visitor = TestData.account(userRepo, UserRole.VISITOR, "visitor");
    }

    /** The owner's mailbox reports an application at a company no stored job names: the tracker makes a job for it. */
    private Job jobFromOwnersApplicationMail(String company, String jobLink) {
        ApplicationEvent event = tracker.record(owner.getId(), new ApplicationTracker.StatusMail(Kind.APPLIED, company,
                "Platform Engineer", "Thank you for applying to " + company, "jobs@example.com", Instant.now(),
                "Owner's mailbox", jobLink, PRIVATE_TEXT));
        Job job = jobs.findById(event.getJobId()).orElseThrow();
        assertThat(job.getSource()).isEqualTo(ApplicationTracker.CREATED_SOURCE);
        return job;
    }

    @Test
    void aVisitorCannotOpenAJobMadeFromAnotherUsersApplicationMail() throws Exception {
        Job job = jobFromOwnersApplicationMail("Zorblax Systems", null);

        mvc.perform(patch("/api/jobs/" + job.getId()).with(as(visitor)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"notes\":\"mine now\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/applications/" + job.getId() + "/events").with(as(visitor)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"APPLIED\",\"text\":\"\"}"))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/jobs").param("status", "ALL").param("mode", "all").param("days", "0").param("q", "zorblax")
                        .with(as(visitor)))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/applications").with(as(visitor))).andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void theMailboxOwnerStillWorksWithHisApplicationJob() throws Exception {
        Job job = jobFromOwnersApplicationMail("Quindle Labs", null);

        mvc.perform(patch("/api/jobs/" + job.getId()).with(as(owner)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"notes\":\"Call back on Monday\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPLIED"))
                .andExpect(jsonPath("$.notes").value("Call back on Monday"));
        mvc.perform(post("/api/applications/" + job.getId() + "/events").with(as(owner)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"NOTE\",\"text\":\"Sent my portfolio\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void anotherMailboxOwnersMailAboutTheSameRoleMakesHisOwnApplicationJob() {
        AppUser secondOwner = TestData.account(userRepo, UserRole.VISITOR, "second-owner");
        Job first = jobFromOwnersApplicationMail("Plimsoll Analytics", null);

        ApplicationEvent theirs = tracker.record(secondOwner.getId(), new ApplicationTracker.StatusMail(Kind.APPLIED,
                "Plimsoll Analytics", "Platform Engineer", "Thank you for applying to Plimsoll Analytics",
                "jobs@example.com", Instant.now(), "Second mailbox", null, "Hello Ravi, thanks for your interest."));

        assertThat(theirs.getJobId()).isNotEqualTo(first.getId());
        assertThat(userJobs.findByUserIdAndJobId(secondOwner.getId(), first.getId())).isEmpty();
    }

    @Test
    void aCompanyFeedThatListsTheSamePostingTakesItOverWithoutTheMailsText() {
        String link = "https://boards.greenhouse.io/vexmoor/jobs/" + System.nanoTime();
        Job job = jobFromOwnersApplicationMail("Vexmoor", link);

        // The company's own job system lists that posting, without a description (a list view)
        ingest.ingest(List.of(RawJob.of("greenhouse").company("Vexmoor").title("Platform Engineer")
                .location("Pune, India").url(link).build()));

        Job publicJob = jobs.findById(job.getId()).orElseThrow();
        assertThat(publicJob.getSource()).isEqualTo("greenhouse");
        assertThat(publicJob.getDescription()).doesNotContain("candidate number");
    }
}
