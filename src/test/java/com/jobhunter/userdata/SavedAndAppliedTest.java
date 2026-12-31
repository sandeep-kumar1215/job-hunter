package com.jobhunter.userdata;

import static com.jobhunter.userdata.TestData.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;

/**
 * Saved, hidden and the application stage are independent: "Save" on an applied job used to wipe the application.
 * Through the real API, as a visitor: a change keeps everything it does not name, the Applications tab keeps the
 * application, and the user's own lists show every job he put there, whatever the filters for finding jobs say.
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
class SavedAndAppliedTest {

    /** Older than the page's default "found within the last 7 days". */
    private static final int DAYS_AGO = 10;

    @Autowired WebApplicationContext context;
    @Autowired AppUserRepository userRepo;
    @Autowired JobRepository jobs;
    @Autowired UserJobRepository userJobs;
    MockMvc mvc;
    AppUser visitor;
    Job job;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        // A new visitor: "Match my skills" is on and he has no skills yet, so no job fits him
        visitor = TestData.account(userRepo, UserRole.VISITOR, "applicant");
        job = oldJob("Saved Applied Developer " + System.nanoTime());
    }

    /** A job first seen DAYS_AGO days ago, with no score for the visitor (score 0, outside his skills). */
    private Job oldJob(String title) {
        Job j = TestData.job("Acme", title, "Pune, India", "Java and Spring Boot.");
        j.setFirstSeen(Instant.now().minus(DAYS_AGO, ChronoUnit.DAYS));
        return jobs.save(j);
    }

    /** One PATCH of the visitor's own state of a job, as the job card sends it. */
    private ResultActions change(Job j, String body) throws Exception {
        return mvc.perform(patch("/api/jobs/" + j.getId()).with(as(visitor)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    private UserJob visitorsStateOf(Job j) {
        return userJobs.findByUserIdAndJobId(visitor.getId(), j.getId()).orElseThrow();
    }

    /** The visitor's list on the Jobs page with the page's default filters: "Match my skills", 40 points, 7 days. */
    private ResultActions listWithDefaultFilters(String list, String search) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/jobs").param("status", list).param("minScore", "40")
                .param("days", "7").with(as(visitor));
        if (search != null) request.param("q", search);
        return mvc.perform(request).andExpect(status().isOk());
    }

    @Test
    void anApplicationStaysAnApplicationWhenTheJobIsSavedHiddenAndShownAgain() throws Exception {
        // Arrange: the visitor applies
        change(job, "{\"status\":\"APPLIED\"}").andExpect(jsonPath("$.status").value("APPLIED"));
        UserJob applied = visitorsStateOf(job);

        // Act: Save, Hide and Unhide, one change each
        change(job, "{\"saved\":true}")
                .andExpect(jsonPath("$.status").value("APPLIED"))
                .andExpect(jsonPath("$.saved").value(true));
        change(job, "{\"hidden\":true}")
                .andExpect(jsonPath("$.status").value("APPLIED"))
                .andExpect(jsonPath("$.saved").value(true))
                .andExpect(jsonPath("$.hidden").value(true));
        change(job, "{\"hidden\":false}")
                .andExpect(jsonPath("$.saved").value(true))
                .andExpect(jsonPath("$.hidden").value(false));

        // Assert: still the same application, with its date and its one step in the timeline
        UserJob after = visitorsStateOf(job);
        assertThat(after.getStatus()).isEqualTo(JobStatus.APPLIED);
        assertThat(after.getAppliedAt()).isNotNull().isEqualTo(applied.getAppliedAt());
        assertThat(after.getStatusChangedAt()).isEqualTo(applied.getStatusChangedAt());
        mvc.perform(get("/api/applications").with(as(visitor)))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.counts.APPLIED").value(1))
                .andExpect(jsonPath("$.items[0].job.saved").value(true))
                .andExpect(jsonPath("$.items[0].events.length()").value(1))
                .andExpect(jsonPath("$.items[0].events[0].kind").value("APPLIED"));
    }

    @Test
    void theOldSavedAndHiddenStatusesSetTheFlagsAndKeepTheStage() throws Exception {
        // Arrange
        change(job, "{\"status\":\"INTERVIEW\"}");

        // Act: the way the dashboard sent Save and Hide before they were flags
        change(job, "{\"status\":\"SAVED\"}")
                .andExpect(jsonPath("$.status").value("INTERVIEW"))
                .andExpect(jsonPath("$.saved").value(true));
        change(job, "{\"status\":\"HIDDEN\"}")
                .andExpect(jsonPath("$.status").value("INTERVIEW"))
                .andExpect(jsonPath("$.hidden").value(true));

        // Assert: the sidebar counts it as an interview, a saved job and a hidden job
        mvc.perform(get("/api/status").with(as(visitor)))
                .andExpect(jsonPath("$.byStatus.INTERVIEW").value(1))
                .andExpect(jsonPath("$.byStatus.SAVED").value(1))
                .andExpect(jsonPath("$.byStatus.HIDDEN").value(1));
        mvc.perform(get("/api/applications").with(as(visitor))).andExpect(jsonPath("$.counts.INTERVIEW").value(1));
    }

    @Test
    void eachChangeLeavesWhatItDoesNotName() throws Exception {
        // Arrange
        change(job, "{\"status\":\"APPLIED\",\"saved\":true,\"notes\":\"Referral from Priya\"}");

        // Act + Assert: unsaving keeps the stage and the notes ...
        change(job, "{\"saved\":false}")
                .andExpect(jsonPath("$.status").value("APPLIED"))
                .andExpect(jsonPath("$.notes").value("Referral from Priya"));
        // ... and "not applied" (a mistaken click undone) keeps the bookmark, but ends the application
        change(job, "{\"saved\":true}");
        change(job, "{\"status\":\"NEW\"}")
                .andExpect(jsonPath("$.saved").value(true))
                .andExpect(jsonPath("$.notes").value("Referral from Priya"));
        mvc.perform(get("/api/applications").with(as(visitor))).andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void theUsersOwnListsShowEveryJobHePutThereWhateverTheFiltersForFindingJobsSay() throws Exception {
        // Arrange: three old jobs that fit none of his skills: one saved, one hidden, one applied to
        Job hidden = oldJob("Hidden Developer " + System.nanoTime());
        Job applied = oldJob("Applied Developer " + System.nanoTime());
        change(job, "{\"saved\":true}");
        change(hidden, "{\"hidden\":true}");
        change(applied, "{\"status\":\"APPLIED\"}");

        // Act + Assert: the page's default filters do not empty his own lists
        listWithDefaultFilters("SAVED", null)
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(job.getId()))
                .andExpect(jsonPath("$.skillMode").value(false));
        listWithDefaultFilters("HIDDEN", null).andExpect(jsonPath("$.total").value(1));
        listWithDefaultFilters("APPLIED", null).andExpect(jsonPath("$.total").value(1));
        // The reproduced case: Saved with "Match my skills" asked for explicitly
        mvc.perform(get("/api/jobs").param("status", "SAVED").param("mode", "skills").with(as(visitor)))
                .andExpect(jsonPath("$.total").value(1));
        // ... while the list for finding jobs still filters (Match my skills, 40 points, 7 days) ...
        listWithDefaultFilters("ACTIVE", null).andExpect(jsonPath("$.total").value(0));
        // ... a search there shows every job that has its words, whatever those filters say (userdata.JobFilter) ...
        listWithDefaultFilters("ACTIVE", job.getTitle()).andExpect(jsonPath("$.total").value(1));
        // ... and the search text still narrows his own lists
        listWithDefaultFilters("SAVED", "no job is called like this").andExpect(jsonPath("$.total").value(0));
    }
}
