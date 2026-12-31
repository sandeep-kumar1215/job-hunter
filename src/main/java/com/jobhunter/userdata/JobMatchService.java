package com.jobhunter.userdata;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.model.Job;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserService;
import com.jobhunter.service.MatchService;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Text;

/**
 * Writes the users' scores: one JobMatch row per (user, job), computed with that user's matcher rules.
 * New jobs are scored for every enabled user right away (IngestService, ApplicationTracker); a user's whole list is
 * re-scored by RescoreService when his skills change.
 */
@Service
public class JobMatchService {

    /** Jobs scored per database round trip. */
    public static final int BATCH_SIZE = 500;

    private final JobMatchRepository matches;
    private final MatchService matcher;
    private final AppUserService users;

    public JobMatchService(JobMatchRepository matches, MatchService matcher, AppUserService users) {
        this.matches = matches;
        this.matcher = matcher;
        this.users = users;
    }

    /** The admin's id: his rules count what the Sources tab calls "matched". Null before the first setup. */
    public Long adminId() {
        AppUser admin = users.admin();
        return admin == null ? null : admin.getId();
    }

    /** Every enabled account: their job lists are kept scored. */
    public List<Long> enabledUserIds() {
        List<Long> ids = new ArrayList<>();
        for (AppUser u : users.listUsers()) {
            if (u.isEnabled()) ids.add(u.getId());
        }
        return ids;
    }

    /** Jobs just added to the catalogue: scores them for every enabled user, in batches. Joins the caller's transaction. */
    @Transactional
    public void scoreNewJobs(List<Job> jobs) {
        scoreForEveryUser(jobs, true);
    }

    /**
     * Stored jobs whose text changed: updates every user's existing score. A user without a row for such a job gets
     * one from his own full re-score; adding it here could collide with that re-score running at the same time.
     */
    @Transactional
    public void rescoreChangedJobs(List<Job> jobs) {
        scoreForEveryUser(jobs, false);
    }

    private void scoreForEveryUser(List<Job> jobs, boolean addMissingRows) {
        if (jobs.isEmpty()) return;
        List<Long> userIds = enabledUserIds();
        Long adminId = adminId();                 // looked up once, not once per user and batch
        for (int from = 0; from < jobs.size(); from += BATCH_SIZE) {
            List<Job> batch = jobs.subList(from, Math.min(jobs.size(), from + BATCH_SIZE));
            for (Long userId : userIds) write(userId, userId.equals(adminId), batch, addMissingRows);
        }
    }

    /** Scores the jobs for one user and saves the rows that are new or changed. Returns how many were saved. */
    @Transactional
    public int scoreForUser(Long userId, List<Job> batch) {
        return write(userId, userId.equals(adminId()), batch, true);
    }

    /**
     * @param addsJobsByHand true for the admin: only he adds jobs by hand (paste, Telegram bot, his mailbox), so only
     *                       he always keeps them
     */
    private int write(Long userId, boolean addsJobsByHand, List<Job> batch, boolean addMissingRows) {
        List<RawJob> texts = new ArrayList<>();
        for (Job job : batch) texts.add(MatchService.asRawJob(job, addsJobsByHand));
        List<MatchService.Match> results = matcher.evaluateAllFor(userId, texts);
        Map<Long, JobMatch> existing = new HashMap<>();
        for (JobMatch m : matches.findByUserIdAndJobIdIn(userId, idsOf(batch))) existing.put(m.getJobId(), m);
        List<JobMatch> changed = new ArrayList<>();
        for (int i = 0; i < batch.size(); i++) {
            Job job = batch.get(i);
            MatchService.Match result = results.get(i);
            String skills = Text.cut(String.join(", ", result.skills()), JobMatch.MAX_SKILLS_TEXT);
            JobMatch row = existing.get(job.getId());
            if (row == null) {
                if (!addMissingRows) continue;
                row = new JobMatch(userId, job.getId());
            } else if (row.getScore() == result.score() && row.isRelevant() == result.keep()
                    && Objects.equals(row.getMatchedSkills(), skills)) {
                continue;   // unchanged: no write
            }
            row.setScore(result.score());
            row.setRelevant(result.keep());
            row.setMatchedSkills(skills);
            changed.add(row);
        }
        matches.saveAll(changed);
        return changed.size();
    }

    private static List<Long> idsOf(List<Job> jobs) {
        List<Long> ids = new ArrayList<>();
        for (Job j : jobs) ids.add(j.getId());
        return ids;
    }
}
