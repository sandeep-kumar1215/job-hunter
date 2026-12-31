package com.jobhunter.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.admin.AdminSettings;
import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.source.ats.CompanyFeedSource.BoardRead;

/**
 * Decides when a stored job is closed, so that the job lists show only postings that are still open. A closed job
 * leaves the job lists at once; MaintenanceService deletes it later (30 days after it closed, by default) unless
 * somebody saved it, applied, wrote notes or has an HR contact for it. Two rules, because sources differ in what they
 * can prove. The admin chooses their numbers in Admin → Settings → Closed jobs (AdminSettings); until he does, the
 * defaults below apply.
 * <ol>
 * <li><b>A board read whole proves that a job is gone.</b> A company careers board of a whole-board system
 * (CompanyFeedSource.WHOLE_BOARD_SYSTEMS) lists every open job in one answer. A stored open job of that board that a
 * complete read leaves out "may be closed" (missingSince); when closeAfterMissingReads complete reads in a row
 * (default 2) have left it out, it is closed. A read that looks broken (empty, or leaving out most of a sizeable
 * board) proves nothing and changes nothing.</li>
 * <li><b>Everything else can only show that a job is still there.</b> A search finds some jobs, an alert e-mail or a
 * channel post names a few, so not seeing a job proves nothing. A job not seen by any source for closeNotSeenDays
 * (default 30) is closed.</li>
 * </ol>
 * A job listed again is open again (IngestService.updateSeenAgain).
 */
@Service
public class ClosedJobService {

    private static final Logger log = LoggerFactory.getLogger(ClosedJobService.class);

    /** Rule 1's default: a job of a board read whole is closed when this many complete reads in a row left it out. */
    public static final int DEFAULT_MISSING_READS = 2;
    /** Rule 2's default: an open job no source has listed for this many days is closed. */
    public static final int DEFAULT_NOT_SEEN_DAYS = 30;
    /** Rule 1's guard: a read that leaves out more than this share of a board's open jobs is not believed... */
    static final double MAX_SHARE_MISSING = 0.8;
    /** ...when the board has at least this many open jobs (a small board can really lose most of its jobs at once). */
    static final int MIN_JOBS_FOR_SHARE_CHECK = 10;

    /** The reasons a job is closed (Job.closedReason). Rule 2's reason names the days used, see notSeenFor. */
    public static final String OFF_THE_BOARD = "no longer on the company's careers board";
    public static final String NOT_SEEN = notSeenFor(DEFAULT_NOT_SEEN_DAYS);

    /**
     * What one board read changed.
     *
     * @param missing how many open jobs of the board the read left out
     * @param closed  how many of them were closed (left out by enough reads in a row)
     * @param ignored true when the read looked broken, so nothing was changed
     */
    public record BoardResult(int missing, int closed, boolean ignored) {}

    private final JobRepository jobs;
    private final AdminSettings settings;
    private Clock clock = Clock.systemUTC();

    public ClosedJobService(JobRepository jobs, AdminSettings settings) {
        this.jobs = jobs;
        this.settings = settings;
    }

    /** Tests set the time. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    /** Rule 2's reason, e.g. "not seen for 30 days". */
    public static String notSeenFor(int days) {
        return "not seen for " + days + " days";
    }

    /**
     * Rule 1, for one company board that a refresh read whole and without an error.
     *
     * @param listedJobIds the stored jobs the refresh's answer named (IngestService.Result): a job of the board that
     *                     is not among them was left out by this read
     */
    @Transactional
    public BoardResult afterCompleteRead(BoardRead read, Set<Long> listedJobIds) {
        List<Job> open = jobs.findBySourceAndSourceDetailAndClosedAtIsNull(read.system(), read.company());
        List<Job> missing = new ArrayList<>();
        for (Job job : open) {
            if (!listedJobIds.contains(job.getId())) missing.add(job);
        }
        if (missing.isEmpty()) return new BoardResult(0, 0, false);
        if (!isBelievable(read, open.size(), missing.size())) {
            log.info("{} ({}): the read left out {} of its {} open jobs, which looks like a broken read: nothing closed",
                    read.company(), read.system(), missing.size(), open.size());
            return new BoardResult(missing.size(), 0, true);
        }
        Instant now = clock.instant();
        int readsToClose = settings.closeAfterMissingReads();
        int closed = 0;
        for (Job job : missing) {
            int readsWithoutIt = job.markMissing(now);       // the first read without it: "May be closed"
            if (readsWithoutIt >= readsToClose) {
                job.close(now, OFF_THE_BOARD);
                closed++;
            }
        }
        jobs.saveAll(missing);
        return new BoardResult(missing.size(), closed, false);
    }

    /**
     * An empty answer, or one that leaves out most of a board with many jobs, is more likely a broken read (a changed
     * page, a half-sent answer) than a company that closed nearly all its jobs at once. Such a read changes nothing;
     * if no later read lists those jobs again, rule 2 still closes them after closeNotSeenDays.
     */
    static boolean isBelievable(BoardRead read, int openJobs, int missingJobs) {
        if (read.jobs() == 0) return false;
        if (openJobs < MIN_JOBS_FOR_SHARE_CHECK) return true;
        return missingJobs <= openJobs * MAX_SHARE_MISSING;
    }

    /**
     * Rule 2, run after every complete refresh (just after all sources were read, so a job that is still listed
     * somewhere has just been seen; a month with the app closed therefore closes nothing by itself). A job made from
     * someone's application e-mail is not a posting and is never closed.
     *
     * @return how many jobs were closed
     */
    @Transactional
    public int closeJobsNoLongerSeen() {
        int days = settings.closeNotSeenDays();
        String reason = notSeenFor(days);
        Instant now = clock.instant();
        int closed = jobs.closeNotSeenSince(now.minus(Duration.ofDays(days)), now, reason, ApplicationTracker.CREATED_SOURCE);
        if (closed > 0) log.info("{} job(s) closed: {}", closed, reason);
        return closed;
    }
}
