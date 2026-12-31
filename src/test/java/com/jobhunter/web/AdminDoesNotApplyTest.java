package com.jobhunter.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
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
import org.springframework.http.MediaType;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.Job;
import com.jobhunter.repo.ApplicationEventRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.userdata.UserJobRepository;

/**
 * The admin runs the platform and does not apply for jobs (the owner's decision; to apply he uses a visitor account).
 * Every change to a personal job pipeline answers him 403 with a message that says so, and nothing is stored. Reading
 * stays open, so "View as" shows a visitor's jobs and applications, and the admin's own Jobs list shows every job.
 */
class AdminDoesNotApplyTest extends AdminTestSupport {

    /** Save, Hide, a stage, notes, and the old forms of Save and Hide: every change the job card can send. */
    private static final List<String> PIPELINE_CHANGES = List.of("{\"saved\":true}", "{\"hidden\":true}",
            "{\"status\":\"APPLIED\"}", "{\"notes\":\"Referral from Priya\"}", "{\"status\":\"SAVED\"}",
            "{\"status\":\"HIDDEN\"}");

    @Autowired JobRepository jobs;
    @Autowired UserJobRepository userJobs;
    @Autowired ApplicationEventRepository events;
    Job job;
    /** A company name no other test uses: the company filter picks this test's job out of the shared catalogue. */
    String company;

    @BeforeEach
    void setUp() {
        company = "Nobody Applies Ltd " + System.nanoTime();
        Job j = new Job();
        j.setDedupeKey("admin-does-not-apply|" + company);
        j.setSource("greenhouse");
        j.setTitle("Backend Developer");
        j.setCompany(company);
        j.setLocation("Pune, India");
        j.setUrl("https://boards.example.com/jobs/" + System.nanoTime());
        j.setFirstSeen(Instant.now());
        j.setLastSeen(Instant.now());
        job = jobs.save(j);
    }

    @Test
    void theAdminCannotSaveHideMarkOrAddNotesToAJob() throws Exception {
        for (String change : PIPELINE_CHANGES) {
            mvc.perform(patch("/api/jobs/" + job.getId()).with(as(admin)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(change))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value(AdminDoesNotApplyException.MESSAGE));
        }

        assertThat(userJobs.findByUserIdAndJobId(admin.getId(), job.getId())).isEmpty();
    }

    @Test
    void theAdminCannotAddAStepToAnApplication() throws Exception {
        mvc.perform(post("/api/applications/" + job.getId() + "/events").with(as(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"INTERVIEW\",\"text\":\"HR call\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(AdminDoesNotApplyException.MESSAGE));

        assertThat(events.findByUserIdAndJobIdOrderByOccurredAtDesc(admin.getId(), job.getId())).isEmpty();
        assertThat(userJobs.findByUserIdAndJobId(admin.getId(), job.getId())).isEmpty();
    }

    @Test
    void aVisitorStillAppliesAndTheAdminStillReadsItThroughViewAs() throws Exception {
        // Arrange: a visitor applies and adds a step
        AppUser asha = visitor("applies-" + System.nanoTime());
        mvc.perform(patch("/api/jobs/" + job.getId()).with(as(asha)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPLIED\",\"saved\":true}"))
                .andExpect(status().isOk());
        mvc.perform(post("/api/applications/" + job.getId() + "/events").with(as(asha)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"NOTE\",\"text\":\"Sent my portfolio\"}"))
                .andExpect(status().isOk());
        String ashaId = String.valueOf(asha.getId());

        // Act + Assert: the admin reads her applications and her Saved list (read only)
        mvc.perform(get("/api/applications").param("userId", ashaId).with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].job.status").value("APPLIED"));
        mvc.perform(get("/api/jobs").param("status", "SAVED").param("userId", ashaId).with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));
    }

    @Test
    void theAdminsOwnJobListShowsEveryJobButViewAsShowsTheVisitorsOwnChoice() throws Exception {
        // Arrange: "Match my skills" is on for both, and the job is scored for neither of them (it fits nobody)
        AppUser bilal = visitor("matches-" + System.nanoTime());
        mvc.perform(get("/api/profile").with(as(admin))).andExpect(jsonPath("$.skillMode").value(true));
        mvc.perform(get("/api/profile").with(as(bilal))).andExpect(jsonPath("$.skillMode").value(true));

        // Act + Assert: the admin's own list does not narrow to his skills ...
        mvc.perform(get("/api/jobs").param("status", "ALL").param("company", company).with(as(admin)))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.skillMode").value(false));
        // ... his "View as" shows the visitor's list the way the visitor sees it (only jobs that fit his skills)
        mvc.perform(get("/api/jobs").param("status", "ALL").param("company", company)
                        .param("userId", String.valueOf(bilal.getId())).with(as(admin)))
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.skillMode").value(true));
        mvc.perform(get("/api/jobs").param("status", "ALL").param("company", company).with(as(bilal)))
                .andExpect(jsonPath("$.total").value(0));
    }
}
