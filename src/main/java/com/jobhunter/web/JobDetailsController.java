package com.jobhunter.web;

import java.util.List;
import java.util.Optional;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.model.ApplicationEvent;
import com.jobhunter.model.Company;
import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.CurrentUser;
import com.jobhunter.service.ApplicationTracker;
import com.jobhunter.service.CompanyService;
import com.jobhunter.userdata.JobRow;
import com.jobhunter.userdata.UserJobService;

/**
 * One job for its own page (/jobs/{id}): the job as the job list shows it (the user's score, the skills of his that
 * it asks for, his stage, Saved and notes), plus the full description, the company's careers and LinkedIn pages and
 * the user's timeline for it. Read only: changes still go through PATCH /api/jobs/{id} (ApiController).
 * The admin may add ?userId= ("View as"). A job made from another user's application e-mail does not exist for
 * this user (404), exactly as in the job list.
 */
@RestController
public class JobDetailsController {

    public record JobDetails(ApiController.JobView job, String description, String careersUrl, String linkedinUrl,
                             List<ApplicationEvent> events) {}

    private final JobRepository jobs;
    private final ApplicationTracker tracker;
    private final UserJobService userJobs;
    private final CompanyService companies;
    private final ApiController api;
    private final CurrentUser currentUser;

    public JobDetailsController(JobRepository jobs, ApplicationTracker tracker, UserJobService userJobs,
                                CompanyService companies, ApiController api, CurrentUser currentUser) {
        this.jobs = jobs;
        this.tracker = tracker;
        this.userJobs = userJobs;
        this.companies = companies;
        this.api = api;
        this.currentUser = currentUser;
    }

    @GetMapping("/api/jobs/{id}")
    public ResponseEntity<JobDetails> job(@PathVariable Long id, @RequestParam(required = false) Long userId) {
        Long viewer = currentUser.viewUserId(userId);
        Optional<Job> found = jobs.findById(id);
        if (found.isEmpty() || tracker.isOtherUsersApplicationJob(viewer, found.get())) {
            return ResponseEntity.notFound().build();
        }
        Job job = found.get();
        List<JobRow> rows = userJobs.rows(viewer, List.of(job));
        ApiController.JobView view = api.views(viewer, rows).get(0);
        Optional<Company> company = companies.lookup(job.getCompany());
        List<ApplicationEvent> events = tracker.timelines(viewer, List.of(job.getId())).getOrDefault(job.getId(), List.of());
        return ResponseEntity.ok(new JobDetails(view, job.getDescription(),
                company.map(Company::getCareersUrl).orElse(null), company.map(Company::getLinkedinUrl).orElse(null), events));
    }
}
