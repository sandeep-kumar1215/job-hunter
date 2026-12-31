package com.jobhunter.admin;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.companies.CompanyCoverage;
import com.jobhunter.contacts.HrDirectoryService;
import com.jobhunter.model.Company;
import com.jobhunter.model.SourceRun;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.repo.SourceRunRepository;
import com.jobhunter.search.SearchBacklogService;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;
import com.jobhunter.service.RefreshService;
import com.jobhunter.source.JobSource;
import com.jobhunter.source.ats.AtsFeeds;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** The numbers of the admin's Overview: users, jobs, sources, the backlog, contacts waiting, and the refresh times. */
@Service
public class AdminOverviewService {

    /**
     * @param companiesRead     companies whose careers feed the app reads (enabled, with a supported job system)
     * @param sourcesWithErrors switched-on sources whose latest run failed (Admin → Sources)
     * @param contactsSuggested contacts waiting for the admin's HR-directory decision
     * @param nextRefresh       when the scheduled refresh starts next; null when the schedule is off
     * @param companyCoverage   every company by how the app reads it: with a job reader, link only, waiting, ...
     */
    public record Overview(long users, long visitors, long jobs, long jobsToday, long companiesRead,
                           long sourcesWithErrors, long backlogWaiting, long contactsSuggested, Instant lastRefresh,
                           Instant nextRefresh, CompanyCoverage companyCoverage) {}

    private final AppUserRepository users;
    private final JobRepository jobs;
    private final CompanyRepository companies;
    private final SourceRunRepository runs;
    private final RefreshService refresh;
    private final SearchBacklogService backlog;
    private final HrDirectoryService directory;

    @PersistenceContext
    private EntityManager em;

    public AdminOverviewService(AppUserRepository users, JobRepository jobs, CompanyRepository companies,
                                SourceRunRepository runs, RefreshService refresh, SearchBacklogService backlog,
                                HrDirectoryService directory) {
        this.users = users;
        this.jobs = jobs;
        this.companies = companies;
        this.runs = runs;
        this.refresh = refresh;
        this.backlog = backlog;
        this.directory = directory;
    }

    @Transactional(readOnly = true)
    public Overview overview() {
        Instant dayAgo = Instant.now().minus(1, ChronoUnit.DAYS);
        return new Overview(users.count(), countVisitors(), jobs.count(), countJobsFirstSeenSince(dayAgo),
                countCompaniesRead(), countSourcesWithErrors(), backlog.countWaiting(), directory.suggestions(0, 1).total(),
                lastRefresh(), refresh.nextScheduledRun(), CompanyCoverage.of(companies.findAll(), Instant.now()));
    }

    private long countVisitors() {
        return em.createQuery("select count(u) from AppUser u where u.role = :role", Long.class)
                .setParameter("role", UserRole.VISITOR)
                .getSingleResult();
    }

    /** "Jobs new today": first seen in the last 24 hours (as the sidebar's "new today"). */
    private long countJobsFirstSeenSince(Instant since) {
        return em.createQuery("select count(j) from Job j where j.firstSeen >= :since", Long.class)
                .setParameter("since", since)
                .getSingleResult();
    }

    private long countCompaniesRead() {
        long read = 0;
        for (Company c : companies.findByEnabledTrueOrderByNameAsc()) {
            if (AtsFeeds.supports(c.getAtsType())) read++;
        }
        return read;
    }

    private long countSourcesWithErrors() {
        long failing = 0;
        for (JobSource source : refresh.switchedOnSources()) {      // a switched-off source is not read: not counted
            boolean lastRunFailed = runs.findFirstBySourceOrderByStartedAtDesc(source.name())
                    .map(run -> "error".equals(run.getOutcome())).orElse(false);
            if (lastRunFailed) failing++;
        }
        return failing;
    }

    /** When a refresh last finished: known in memory since the app started, else the newest finished source run. */
    private Instant lastRefresh() {
        if (refresh.lastFinished() != null) return refresh.lastFinished();
        Instant newest = null;
        for (SourceRun run : runs.findTop50ByOrderByStartedAtDesc()) {
            Instant finished = run.getFinishedAt();
            if (finished != null && (newest == null || finished.isAfter(newest))) newest = finished;
        }
        return newest;
    }
}
