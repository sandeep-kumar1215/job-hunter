package com.jobhunter.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.jobhunter.model.ApplicationEvent;
import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.service.ApplicationTracker;

/**
 * GET /api/jobs/{id}, the data of a job's own page (web/JobDetailsController): the job as the user sees it, with its
 * full description. A job made from another user's application e-mail does not exist for anybody else (404).
 */
class JobPageApiTest extends SecurityTestSupport {

    private static final String LONG_DESCRIPTION = "We build payment systems in Java and Spring Boot. ".repeat(20);

    @Autowired JobRepository jobs;
    @Autowired ApplicationTracker tracker;

    @Test
    void aJobSeekerReadsOneJobWithItsFullDescription() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        Job job = jobs.save(catalogueJob("Payments Developer", LONG_DESCRIPTION));

        mvc.perform(get("/api/jobs/" + job.getId()).with(loggedInAs(visitor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.job.id").value(job.getId()))
                .andExpect(jsonPath("$.job.title").value("Payments Developer"))
                .andExpect(jsonPath("$.job.status").value("NEW"))
                .andExpect(jsonPath("$.description").value(LONG_DESCRIPTION));
    }

    @Test
    void aJobMadeFromAnotherUsersApplicationMailDoesNotExistForAnybodyElse() throws Exception {
        AppUser owner = newAccount(UserRole.VISITOR);
        AppUser other = newAccount(UserRole.VISITOR);
        ApplicationEvent applied = tracker.record(owner.getId(), new ApplicationTracker.StatusMail(ApplicationEvent.Kind.APPLIED,
                "Brimwell Analytics", "Data Engineer", "Thank you for applying to Brimwell Analytics", "jobs@example.com",
                Instant.now(), "Owner's mailbox", null, "Dear Asha, your candidate number is 5521."));

        mvc.perform(get("/api/jobs/" + applied.getJobId()).with(loggedInAs(other))).andExpect(status().isNotFound());
        mvc.perform(get("/api/jobs/" + applied.getJobId()).with(loggedInAs(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.job.status").value("APPLIED"));
    }

    @Test
    void aJobThatDoesNotExistAnswers404AndNobodySignedOutGets401() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        mvc.perform(get("/api/jobs/987654321").with(loggedInAs(visitor))).andExpect(status().isNotFound());
        mvc.perform(get("/api/jobs/1")).andExpect(status().isUnauthorized());
    }

    private static Job catalogueJob(String title, String description) {
        Job job = new Job();
        long unique = System.nanoTime();
        job.setDedupeKey("page-test|" + title + "|" + unique);
        job.setSource("greenhouse");
        job.setCompany("Quillfeather Pay");
        job.setTitle(title);
        job.setLocation("Bengaluru, India");
        job.setDescription(description);
        job.setUrl("https://boards.example.com/quillfeather/jobs/" + unique);
        job.setFirstSeen(Instant.now());
        job.setLastSeen(Instant.now());
        return job;
    }
}
