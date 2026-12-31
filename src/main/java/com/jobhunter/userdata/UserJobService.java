package com.jobhunter.userdata;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.service.ApplicationTracker;
import com.jobhunter.util.Text;

/**
 * Each user's own side of the shared jobs: his Jobs page (with his scores), his application stage, saved and hidden
 * flags and notes per job, and his applications. Every method takes the user's id, so one user never reads or changes
 * another user's rows.
 */
@Service
public class UserJobService {

    /** The stages that make a job an application (Applications tab): every stage after NEW. */
    public static final Set<JobStatus> APPLICATION_STATUSES = EnumSet.of(JobStatus.APPLIED, JobStatus.ASSESSMENT,
            JobStatus.INTERVIEW, JobStatus.OFFER, JobStatus.REJECTED);
    /**
     * The "active" applications, still in progress: applied, at the test or interview stage, or with an offer (a
     * rejection ends one). The Applications page's "active" count and the number next to Applications in the menu
     * both come from countActiveApplications, so they always agree.
     */
    public static final Set<JobStatus> ACTIVE_APPLICATION_STATUSES = EnumSet.of(JobStatus.APPLIED, JobStatus.ASSESSMENT,
            JobStatus.INTERVIEW, JobStatus.OFFER);
    public static final int MAX_PAGE_SIZE = 200;

    private final JobRepository jobs;
    private final UserJobRepository userJobs;
    private final JobMatchRepository matches;
    private final ApplicationTracker tracker;

    public UserJobService(JobRepository jobs, UserJobRepository userJobs, JobMatchRepository matches, ApplicationTracker tracker) {
        this.jobs = jobs;
        this.userJobs = userJobs;
        this.matches = matches;
        this.tracker = tracker;
    }

    /** One page of the user's Jobs list: one query for the rows (with his score and status) and one for the total. */
    @Transactional(readOnly = true)
    public Page<JobRow> page(Long userId, JobFilter filter, int page, int size) {
        PageRequest request = PageRequest.of(Math.max(0, page), Math.min(MAX_PAGE_SIZE, Math.max(1, size)));
        return jobs.pageForUser(userId, filter, request);
    }

    /**
     * Every open job of the catalogue as the user sees it, best score first (the CSV download): every place (India,
     * remote, abroad); closed postings are left out, as in every job list.
     */
    @Transactional(readOnly = true)
    public List<JobRow> allRows(Long userId) {
        JobFilter everything = JobFilter.of("ALL", 0, false, null, null, null, null, null, "score", "all");
        return jobs.pageForUser(userId, everything, Pageable.unpaged()).getContent();
    }

    /**
     * The user changes his stage, saved and hidden flags and/or notes of one job (null parts of the change = keep).
     * Saving or hiding never touches the stage, so an application stays one. Empty when the job does not exist for
     * him: no such job, or one made from another user's application e-mail.
     */
    @Transactional
    public Optional<JobRow> update(Long userId, Long jobId, JobChange change) {
        Optional<Job> job = jobs.findById(jobId);
        if (job.isEmpty() || tracker.isOtherUsersApplicationJob(userId, job.get())) return Optional.empty();
        UserJob state = userJobs.findByUserIdAndJobId(userId, jobId).orElseGet(() -> new UserJob(userId, jobId));
        changeStage(userId, job.get(), state, change.stage());
        if (change.saved() != null) state.setSaved(change.saved());
        if (change.hidden() != null) state.setHidden(change.hidden());
        if (change.notes() != null) state.setNotes(Text.cut(change.notes(), UserJob.MAX_NOTES));
        UserJob stored = userJobs.save(state);
        return Optional.of(new JobRow(job.get(), matches.findByUserIdAndJobId(userId, jobId).orElse(null), stored));
    }

    /** A new stage gets today's date and a step in the user's timeline (ApplicationTracker); the same stage does nothing. */
    private void changeStage(Long userId, Job job, UserJob state, JobStatus newStage) {
        if (newStage == null || newStage == state.getStatus()) return;
        JobStatus before = state.getStatus();
        state.setStatus(newStage);
        state.setStatusChangedAt(Instant.now());
        tracker.statusChangedByHand(userId, job, state, before, newStage);
    }

    /**
     * The user's applications (applied ... rejected), the most recently changed first. Saved or hidden ones are
     * applications too: the flags never hide an application from this list.
     */
    @Transactional(readOnly = true)
    public List<JobRow> applications(Long userId) {
        return rowsOf(userId, userJobs.findByUserIdAndStatusIn(userId, APPLICATION_STATUSES));
    }

    /** How many of the user's applications are active (ACTIVE_APPLICATION_STATUSES): one count query. */
    @Transactional(readOnly = true)
    public long countActiveApplications(Long userId) {
        return userJobs.countInStages(userId, ACTIVE_APPLICATION_STATUSES);
    }

    /** The jobs of the given rows with the user's scores, in the same order (three queries in all). */
    private List<JobRow> rowsOf(Long userId, List<UserJob> states) {
        if (states.isEmpty()) return List.of();
        List<Long> ids = new ArrayList<>();
        for (UserJob u : states) ids.add(u.getJobId());
        Map<Long, Job> jobById = new HashMap<>();
        for (Job j : jobs.findAllById(ids)) jobById.put(j.getId(), j);
        Map<Long, JobMatch> matchById = new HashMap<>();
        for (JobMatch m : matches.findByUserIdAndJobIdIn(userId, ids)) matchById.put(m.getJobId(), m);
        List<JobRow> rows = new ArrayList<>();
        for (UserJob u : states) {
            Job j = jobById.get(u.getJobId());
            if (j != null) rows.add(new JobRow(j, matchById.get(u.getJobId()), u));   // a job removed meanwhile is skipped
        }
        return rows;
    }

    /**
     * How many jobs the user has in each list (the sidebar's counts), one query: per application stage, SAVED and
     * HIDDEN for his two flags (a saved application counts in both), and NEW for the jobs he has not applied to, saved
     * or hidden (also every job he never touched).
     */
    @Transactional(readOnly = true)
    public Map<String, Long> countByStatus(Long userId) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (JobStatus s : JobStatus.values()) out.put(s.name(), 0L);
        long touched = 0;
        for (Object[] row : userJobs.countByStageAndFlags(userId)) {
            JobStatus stage = (JobStatus) row[0];
            boolean saved = (Boolean) row[1];
            boolean hidden = (Boolean) row[2];
            long count = (Long) row[3];
            if (stage != JobStatus.NEW) addTo(out, stage, count);
            if (saved) addTo(out, JobStatus.SAVED, count);
            if (hidden) addTo(out, JobStatus.HIDDEN, count);
            if (stage != JobStatus.NEW || saved || hidden) touched += count;
        }
        out.put(JobStatus.NEW.name(), Math.max(0, jobs.count() - touched));
        return out;
    }

    private static void addTo(Map<String, Long> counts, JobStatus list, long count) {
        counts.put(list.name(), counts.get(list.name()) + count);
    }

    /** The given jobs as the user sees them (his score and status), in the same order. */
    @Transactional(readOnly = true)
    public List<JobRow> rows(Long userId, List<Job> list) {
        if (list.isEmpty()) return List.of();
        List<Long> ids = new ArrayList<>();
        for (Job j : list) ids.add(j.getId());
        Map<Long, JobMatch> matchById = new HashMap<>();
        for (JobMatch m : matches.findByUserIdAndJobIdIn(userId, ids)) matchById.put(m.getJobId(), m);
        Map<Long, UserJob> stateById = new HashMap<>();
        for (UserJob u : userJobs.findByUserIdAndJobIdIn(userId, ids)) stateById.put(u.getJobId(), u);
        List<JobRow> rows = new ArrayList<>();
        for (Job j : list) rows.add(new JobRow(j, matchById.get(j.getId()), stateById.get(j.getId())));
        return rows;
    }
}
