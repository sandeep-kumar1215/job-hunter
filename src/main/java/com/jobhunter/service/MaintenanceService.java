package com.jobhunter.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.admin.AdminSettings;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.userdata.JobMatchRepository;
import com.jobhunter.userdata.UserJobRepository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Daily housekeeping: remove the closed postings nobody keeps, old noise, keep the database small.
 * The catalogue is shared, so a job is removed only when no user needs it any more. (When a job counts as closed is
 * decided after the refreshes, by ClosedJobService.) How long a closed job stays is the admin's choice, "never"
 * included (Admin → Settings → Closed jobs, AdminSettings.deleteClosedAfterDays).
 * An open job always stays, even when it fits nobody today: a search of the Jobs page shows every open job, and an
 * internship nobody has the skills for yet is still a real opening. The rules for jobs that fit nobody (NOISE, HIDDEN)
 * therefore remove a job only once it is no longer open: closed, or not seen by any source for the admin's
 * closeNotSeenDays (AdminSettings, the same number that closes it).
 */
@Service
public class MaintenanceService {

    private static final Logger log = LoggerFactory.getLogger(MaintenanceService.class);

    /**
     * The default: a closed job is deleted this long after it closed, unless somebody keeps it (see LONG_CLOSED).
     * The admin can choose another number of days, or never.
     */
    public static final int DELETE_CLOSED_AFTER_DAYS = 30;
    private static final int NOISE_AFTER_DAYS = 30;
    private static final int HIDDEN_AFTER_DAYS = 60;
    private static final int DELETE_BATCH = 500;

    /** A job that has HR contacts is never removed: the contacts keep their job (title, link) for good. */
    private static final String WITHOUT_CONTACTS = " and not exists (select c.id from Contact c where c.jobId = j.id)";
    /** A job in somebody's application timeline is never removed by the rules for jobs that fit nobody either. */
    private static final String WITHOUT_EVENTS = " and not exists (select e.id from ApplicationEvent e where e.jobId = j.id)";
    /**
     * No longer open: closed, or not seen by any source since :notSeenSince (the admin's closeNotSeenDays ago). The
     * rules for jobs that fit nobody add it, so an open job always stays.
     */
    private static final String NO_LONGER_OPEN = " and (j.closedAt is not null or j.lastSeen < :notSeenSince)";

    /**
     * Jobs closed long ago that nobody keeps. A job stays, marked closed, while somebody has it in his own history:
     * he saved it, applied (any stage after New), wrote notes, has an event in his application timeline, or an HR
     * contact for it, whatever the admin's number of days. Hidden alone keeps nothing: that user did not want the job.
     */
    private static final String LONG_CLOSED = "select j.id from Job j where j.closedAt < :before"
            + " and not exists (select u.id from UserJob u where u.jobId = j.id and (u.saved = true"
            + "     or u.status <> com.jobhunter.model.JobStatus.NEW or (u.notes is not null and u.notes <> '')))"
            + " and not exists (select e.id from ApplicationEvent e where e.jobId = j.id)"
            + WITHOUT_CONTACTS;

    /**
     * Old jobs nobody acted on and that fit nobody, once they are no longer open: scored at least once (a job not
     * scored yet is kept), relevant to no user, no user has a status or notes for it, and closed or not seen for the
     * admin's closeNotSeenDays.
     */
    private static final String NOISE = "select j.id from Job j where j.firstSeen < :before"
            + " and exists (select m.id from JobMatch m where m.jobId = j.id)"
            + " and not exists (select m.id from JobMatch m where m.jobId = j.id and m.relevant = true)"
            + " and not exists (select u.id from UserJob u where u.jobId = j.id)"
            + NO_LONGER_OPEN + WITHOUT_EVENTS + WITHOUT_CONTACTS;

    /**
     * Old jobs that everybody who touched them hid long ago, and that fit nobody else (a user who hid one may still
     * have it as "relevant": his hide wins), once they are no longer open (as NOISE).
     */
    private static final String HIDDEN = "select j.id from Job j"
            + " where exists (select u.id from UserJob u where u.jobId = j.id)"
            + " and not exists (select u.id from UserJob u where u.jobId = j.id"
            + "     and (u.hidden = false or u.status <> com.jobhunter.model.JobStatus.NEW"
            + "          or coalesce(u.statusChangedAt, j.firstSeen) >= :before))"
            + " and not exists (select m.id from JobMatch m where m.jobId = j.id and m.relevant = true"
            + "     and not exists (select u.id from UserJob u where u.jobId = j.id and u.userId = m.userId))"
            + NO_LONGER_OPEN + WITHOUT_EVENTS + WITHOUT_CONTACTS;

    private final JobRepository jobs;
    private final JobMatchRepository matches;
    private final UserJobRepository userJobs;
    private final AdminSettings settings;

    @PersistenceContext
    private EntityManager em;

    public MaintenanceService(JobRepository jobs, JobMatchRepository matches, UserJobRepository userJobs,
                              AdminSettings settings) {
        this.jobs = jobs;
        this.matches = matches;
        this.userJobs = userJobs;
        this.settings = settings;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Order(20)
    @Transactional // needed here too: run() is called from inside this class, which bypasses its own proxy
    public void onStartup() {
        run();
    }

    @Scheduled(cron = "0 30 3 * * *")
    @Transactional
    public void run() {
        Instant now = Instant.now();
        int closedDays = settings.deleteClosedAfterDays();
        int closed = deleteClosedFor(closedDays, now);
        Instant notSeenSince = now.minus(settings.closeNotSeenDays(), ChronoUnit.DAYS);
        // "Never delete" means never: the two rules for jobs that fit nobody also remove only jobs that are no longer
        // open, so they stop too when the admin chose to keep closed jobs for good
        boolean keepForGood = closedDays == AdminSettings.NEVER_DELETE;
        int noise = keepForGood ? 0 : delete(noLongerOpenIdsOf(NOISE, now.minus(NOISE_AFTER_DAYS, ChronoUnit.DAYS), notSeenSince));
        int hidden = keepForGood ? 0 : delete(noLongerOpenIdsOf(HIDDEN, now.minus(HIDDEN_AFTER_DAYS, ChronoUnit.DAYS), notSeenSince));
        if (closed + noise + hidden > 0) {
            String closedRule = closedDays == AdminSettings.NEVER_DELETE ? "never deleted" : "deleted after " + closedDays + " days";
            log.info("Housekeeping: {} closed, {} old non-matching and {} old hidden job(s) no longer open removed "
                    + "(closed jobs: {})", closed, noise, hidden, closedRule);
        }
    }

    /** Deletes the jobs closed more than this many days ago that nobody keeps; none when the admin chose "never". */
    private int deleteClosedFor(int days, Instant now) {
        if (days == AdminSettings.NEVER_DELETE) return 0;
        return delete(idsOf(LONG_CLOSED, now.minus(days, ChronoUnit.DAYS)));
    }

    private List<Long> idsOf(String query, Instant before) {
        return em.createQuery(query, Long.class).setParameter("before", before).getResultList();
    }

    /** The jobs of a rule for jobs that fit nobody (NOISE, HIDDEN): only those not seen since notSeenSince, or closed. */
    private List<Long> noLongerOpenIdsOf(String query, Instant before, Instant notSeenSince) {
        return em.createQuery(query, Long.class).setParameter("before", before)
                .setParameter("notSeenSince", notSeenSince).getResultList();
    }

    /** Removes the jobs and every user's score and status rows for them, a batch at a time. */
    private int delete(List<Long> jobIds) {
        for (int from = 0; from < jobIds.size(); from += DELETE_BATCH) {
            List<Long> batch = jobIds.subList(from, Math.min(jobIds.size(), from + DELETE_BATCH));
            matches.deleteForJobs(batch);
            userJobs.deleteForJobs(batch);
            jobs.deleteAllByIdInBatch(batch);
        }
        return jobIds.size();
    }
}
