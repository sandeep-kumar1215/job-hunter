package com.jobhunter.userdata;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;

/**
 * The number next to Applications in the menu (GET /api/status: activeApplications) is the Applications page's
 * "active" count (GET /api/applications: active): applied, test, interview and offer; not rejected, not a job that is
 * only saved or hidden, not a job that no longer exists. One definition: UserJobService.ACTIVE_APPLICATION_STATUSES.
 */
class ActiveApplicationsBadgeTest extends AdminTestSupport {

    @Autowired JobRepository jobs;
    @Autowired UserJobRepository userJobs;

    private Job keep(AppUser user, JobStatus stage, boolean saved, boolean hidden) {
        Job job = jobs.save(TestData.job("Badgeco", "Badge " + stage + " " + System.nanoTime(), "Pune, India", "Java."));
        UserJob state = new UserJob(user.getId(), job.getId());
        state.setStatus(stage);
        state.setSaved(saved);
        state.setHidden(hidden);
        userJobs.save(state);
        return job;
    }

    @Test
    void theBadgeCountsExactlyTheActiveApplicationsOfTheApplicationsPage() throws Exception {
        // Arrange: one job in every stage, a saved application, and jobs that are only saved or hidden
        AppUser asha = visitor("badge-asha-" + System.nanoTime());
        List<Job> stages = new ArrayList<>();
        for (JobStatus stage : List.of(JobStatus.APPLIED, JobStatus.ASSESSMENT, JobStatus.INTERVIEW, JobStatus.OFFER,
                JobStatus.REJECTED)) {
            stages.add(keep(asha, stage, false, false));
        }
        keep(asha, JobStatus.INTERVIEW, true, false);
        keep(asha, JobStatus.NEW, true, false);
        keep(asha, JobStatus.NEW, false, true);

        // Act + Assert: 5 active (applied, test, interview twice, offer) of 6 applications
        mvc.perform(get("/api/status").with(as(asha))).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeApplications").value(5));
        mvc.perform(get("/api/applications").with(as(asha))).andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(5))
                .andExpect(jsonPath("$.total").value(6));

        // Act + Assert: a job that no longer exists counts in neither
        jobs.delete(stages.get(3));
        mvc.perform(get("/api/status").with(as(asha))).andExpect(jsonPath("$.activeApplications").value(4));
        mvc.perform(get("/api/applications").with(as(asha))).andExpect(jsonPath("$.active").value(4))
                .andExpect(jsonPath("$.total").value(5));
    }
}
