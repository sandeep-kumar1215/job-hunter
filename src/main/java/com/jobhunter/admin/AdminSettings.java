package com.jobhunter.admin;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.config.AppProperties;
import com.jobhunter.security.protection.SignUpMode;
import com.jobhunter.security.protection.SignUpSettings;
import com.jobhunter.service.ClosedJobService;
import com.jobhunter.service.MaintenanceService;
import com.jobhunter.service.SettingsStore;

/**
 * The admin's settings that change how the app works, without a restart: the refresh schedule (a cron), the
 * four numbers of the search backlog, the three numbers of closed jobs (when a job counts as closed, when a closed
 * job is deleted) and who may create an account (the sign-up mode, security/protection/SignUpMode).
 * Saved as AppSetting rows; until the admin saves them, the defaults apply (jobhunter.refresh-cron in
 * application.yml, the backlog defaults below, the closed-job rules' own constants in ClosedJobService and
 * MaintenanceService, and APPROVAL for sign-up).
 */
@Service
public class AdminSettings {

    /** The schedule "-" means: no scheduled refresh ("Refresh all" still works). Spring's own word for "off". */
    public static final String TURNED_OFF = Scheduled.CRON_DISABLED;
    /**
     * Each backlog search is searched on every searchable source and company job system (like "Find jobs"), so a few
     * per refresh are plenty; more would put too much load on those sites.
     */
    public static final int MAX_BACKLOG_PER_REFRESH = 10;
    public static final int MAX_BACKLOG_MIN_RESULTS = 100;
    /**
     * The light backlog search between two refreshes (RefreshService.scheduledBacklogSearch): every 30 minutes, 2
     * searches each time, by default. At least every 4 hours (the refresh's own pace), at most every 15 minutes, and
     * 1 to 10 searches each time, to stay polite to the job sites.
     */
    public static final int DEFAULT_BACKLOG_EVERY_MINUTES = 30;
    public static final int MIN_BACKLOG_EVERY_MINUTES = 15;
    public static final int MAX_BACKLOG_EVERY_MINUTES = 240;
    public static final int DEFAULT_BACKLOG_PER_RUN = 2;
    public static final int MIN_BACKLOG_PER_RUN = 1;
    public static final int MAX_BACKLOG_PER_RUN = 10;
    /** Refreshing more often would put too much load on the job sites. */
    static final Duration MIN_TIME_BETWEEN_REFRESHES = Duration.ofHours(1);
    /** Closed jobs: a company-board job closes after 1 to 10 complete reads in a row without it. */
    public static final int MIN_MISSING_READS = 1;
    public static final int MAX_MISSING_READS = 10;
    /** Closed jobs: both numbers of days are at least a week (a short break of a job site) and at most a year. */
    public static final int MIN_CLOSED_JOB_DAYS = 7;
    public static final int MAX_CLOSED_JOB_DAYS = 365;
    /** "Delete a closed job 0 days after it closed" means: never delete closed jobs. */
    public static final int NEVER_DELETE = 0;

    static final String REFRESH_CRON = "refresh.cron";
    static final String BACKLOG_PER_REFRESH = "backlog.per-refresh";
    static final String BACKLOG_MIN_RESULTS = "backlog.min-results";
    static final String BACKLOG_EVERY_MINUTES = "backlog.every-minutes";
    static final String BACKLOG_PER_RUN = "backlog.per-run";
    static final String CLOSE_AFTER_MISSING_READS = "closed-jobs.close-after-missing-reads";
    static final String CLOSE_NOT_SEEN_DAYS = "closed-jobs.close-not-seen-days";
    static final String DELETE_CLOSED_AFTER_DAYS = "closed-jobs.delete-closed-after-days";
    private static final int MAX_CRON_LENGTH = 100;
    /** How many upcoming runs the "at most once an hour" check looks at (two days of hourly runs). */
    private static final int RUNS_CHECKED = 48;

    /**
     * What PUT /api/admin/settings may change; null keeps the current value.
     *
     * @param backlogEveryMinutes the light backlog search runs every this many minutes
     * @param backlogPerRun       and explores this many searches of the backlog each time
     */
    public record Change(String refreshCron, Integer backlogPerRefresh, Integer backlogMinResults,
                         Integer backlogEveryMinutes, Integer backlogPerRun) {

        /** The refresh schedule and the first two backlog numbers only (the light backlog search keeps its own). */
        public Change(String refreshCron, Integer backlogPerRefresh, Integer backlogMinResults) {
            this(refreshCron, backlogPerRefresh, backlogMinResults, null, null);
        }
    }

    /** What PUT /api/admin/settings/closed-jobs may change; null keeps the current value. */
    public record ClosedJobsChange(Integer closeAfterMissingReads, Integer closeNotSeenDays, Integer deleteClosedAfterDays) {}

    private final SettingsStore settings;
    private final AppProperties props;
    private final SignUpSettings signUpSettings;
    private final int defaultPerRefresh;
    private final int defaultMinResults;

    public AdminSettings(SettingsStore settings, AppProperties props,
                         @Value("${jobhunter.backlog.per-refresh:5}") int defaultPerRefresh,
                         @Value("${jobhunter.backlog.min-results:5}") int defaultMinResults) {
        this.settings = settings;
        this.props = props;
        // The sign-up mode lives with the other account rules; SignUpSettings only reads and writes its AppSetting
        this.signUpSettings = new SignUpSettings(settings);
        this.defaultPerRefresh = defaultPerRefresh;
        this.defaultMinResults = defaultMinResults;
    }

    // ------------------------------------------------------------------ reading

    /** The refresh schedule: a Spring cron (second minute hour day month weekday) or "-" for off. */
    public String refreshCron() {
        return settings.get(REFRESH_CRON).orElse(props.getRefreshCron().trim());
    }

    public static boolean isOff(String cron) {
        return TURNED_OFF.equals(cron);
    }

    /** Who may create an account (see SignUpMode); APPROVAL until the admin picks another. */
    public SignUpMode signUpMode() {
        return signUpSettings.mode();
    }

    /**
     * How many backlog searches each scheduled refresh explores (0 = none). The form's limits also hold for the
     * default from a config file and for a value edited in the database: never more than MAX_BACKLOG_PER_REFRESH.
     */
    public int backlogPerRefresh() {
        return within(storedNumber(BACKLOG_PER_REFRESH, defaultPerRefresh), 0, MAX_BACKLOG_PER_REFRESH);
    }

    /** A search that finds fewer jobs than this goes into the backlog (kept within the form's limits, as above). */
    public int backlogMinResults() {
        return within(storedNumber(BACKLOG_MIN_RESULTS, defaultMinResults), 1, MAX_BACKLOG_MIN_RESULTS);
    }

    /** The light backlog search runs every this many minutes (15 to 240, also for a value edited in the database). */
    public int backlogEveryMinutes() {
        return within(storedNumber(BACKLOG_EVERY_MINUTES, DEFAULT_BACKLOG_EVERY_MINUTES),
                MIN_BACKLOG_EVERY_MINUTES, MAX_BACKLOG_EVERY_MINUTES);
    }

    /** How many backlog searches each light backlog search explores (1 to 10). */
    public int backlogPerRun() {
        return within(storedNumber(BACKLOG_PER_RUN, DEFAULT_BACKLOG_PER_RUN), MIN_BACKLOG_PER_RUN, MAX_BACKLOG_PER_RUN);
    }

    /**
     * Closed jobs, rule 1 (ClosedJobService): a job of a company board read whole is closed when this many complete
     * reads in a row left it out. Kept within the form's limits, also for a value edited in the database.
     */
    public int closeAfterMissingReads() {
        return within(storedNumber(CLOSE_AFTER_MISSING_READS, ClosedJobService.DEFAULT_MISSING_READS),
                MIN_MISSING_READS, MAX_MISSING_READS);
    }

    /** Closed jobs, rule 2 (ClosedJobService): a job no source has listed for this many days is closed. */
    public int closeNotSeenDays() {
        return within(storedNumber(CLOSE_NOT_SEEN_DAYS, ClosedJobService.DEFAULT_NOT_SEEN_DAYS),
                MIN_CLOSED_JOB_DAYS, MAX_CLOSED_JOB_DAYS);
    }

    /**
     * The nightly clean-up (MaintenanceService) deletes a closed job that nobody keeps this many days after it
     * closed; NEVER_DELETE (0): never. A value below 0 edited in the database also means never (keeping a job is the
     * safe side); any other value is kept within the form's limits.
     */
    public int deleteClosedAfterDays() {
        int days = storedNumber(DELETE_CLOSED_AFTER_DAYS, MaintenanceService.DELETE_CLOSED_AFTER_DAYS);
        if (days <= NEVER_DELETE) return NEVER_DELETE;
        return within(days, MIN_CLOSED_JOB_DAYS, MAX_CLOSED_JOB_DAYS);
    }

    private static int within(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private int storedNumber(String name, int defaultValue) {
        try {
            return settings.get(name).map(Integer::parseInt).orElse(defaultValue);
        } catch (NumberFormatException e) {
            return defaultValue;     // a value edited by hand in the database: the default is safer than an error
        }
    }

    /** The next start times of the schedule after now; empty when it is off (or the cron is broken). */
    public List<Instant> nextRefreshes(int count) {
        List<Instant> runs = new ArrayList<>();
        String cron = refreshCron();
        if (isOff(cron) || !CronExpression.isValidExpression(cron)) return runs;
        ZonedDateTime next = ZonedDateTime.now(ZoneId.systemDefault());
        CronExpression expression = CronExpression.parse(cron);
        for (int i = 0; i < count; i++) {
            next = expression.next(next);
            if (next == null) break;
            runs.add(next.toInstant());
        }
        return runs;
    }

    // ------------------------------------------------------------------ changing

    /** Checks every value first and saves only when all are right; the message says what to fix. */
    @Transactional
    public void change(Change change) {
        String cron = change.refreshCron() == null ? null : checkedCron(change.refreshCron());
        Integer perRefresh = change.backlogPerRefresh() == null ? null
                : checkedNumber(change.backlogPerRefresh(), 0, MAX_BACKLOG_PER_REFRESH, "Backlog searches per refresh");
        Integer minResults = change.backlogMinResults() == null ? null
                : checkedNumber(change.backlogMinResults(), 1, MAX_BACKLOG_MIN_RESULTS, "The backlog threshold (jobs found)");
        Integer everyMinutes = change.backlogEveryMinutes() == null ? null : checkedNumber(change.backlogEveryMinutes(),
                MIN_BACKLOG_EVERY_MINUTES, MAX_BACKLOG_EVERY_MINUTES, "Backlog search every N minutes");
        Integer perRun = change.backlogPerRun() == null ? null : checkedNumber(change.backlogPerRun(),
                MIN_BACKLOG_PER_RUN, MAX_BACKLOG_PER_RUN, "Backlog searches per run");
        if (cron != null) settings.set(REFRESH_CRON, cron);
        if (perRefresh != null) settings.set(BACKLOG_PER_REFRESH, String.valueOf(perRefresh));
        if (minResults != null) settings.set(BACKLOG_MIN_RESULTS, String.valueOf(minResults));
        if (everyMinutes != null) settings.set(BACKLOG_EVERY_MINUTES, String.valueOf(everyMinutes));
        if (perRun != null) settings.set(BACKLOG_PER_RUN, String.valueOf(perRun));
    }

    /** Admin → Settings → Sign-up (PUT /api/admin/settings/sign-up-mode): APPROVAL, OPEN_WITH_EMAIL, INVITE_ONLY or CLOSED. */
    @Transactional
    public void changeSignUpMode(String mode) {
        signUpSettings.setMode(SignUpMode.parse(mode));
    }

    /**
     * Admin → Settings → Closed jobs (PUT /api/admin/settings/closed-jobs). Checks every value first and saves only
     * when all are right; the next refresh and the next nightly clean-up use them.
     */
    @Transactional
    public void changeClosedJobs(ClosedJobsChange change) {
        Integer reads = change.closeAfterMissingReads() == null ? null : checkedNumber(change.closeAfterMissingReads(),
                MIN_MISSING_READS, MAX_MISSING_READS, "Missed reads before a job is closed");
        Integer notSeenDays = change.closeNotSeenDays() == null ? null : checkedNumber(change.closeNotSeenDays(),
                MIN_CLOSED_JOB_DAYS, MAX_CLOSED_JOB_DAYS, "Days unseen before a job is closed");
        Integer deleteDays = change.deleteClosedAfterDays() == null ? null : checkedDeleteDays(change.deleteClosedAfterDays());
        if (reads != null) settings.set(CLOSE_AFTER_MISSING_READS, String.valueOf(reads));
        if (notSeenDays != null) settings.set(CLOSE_NOT_SEEN_DAYS, String.valueOf(notSeenDays));
        if (deleteDays != null) settings.set(DELETE_CLOSED_AFTER_DAYS, String.valueOf(deleteDays));
    }

    /**
     * A schedule the app can use: "-" (off), or a valid Spring cron that runs at least once and at most once an hour.
     * Extra spaces between the fields are tidied up.
     */
    static String checkedCron(String typed) {
        String cron = typed.trim().replaceAll("\\s+", " ");
        if (cron.isEmpty()) {
            throw new IllegalArgumentException("Type a schedule, for example 0 15 */4 * * * (every 4 hours), "
                    + "or - to turn the scheduled refresh off");
        }
        if (isOff(cron)) return cron;
        if (cron.length() > MAX_CRON_LENGTH) throw new IllegalArgumentException("The schedule is too long");
        CronExpression expression;
        try {
            expression = CronExpression.parse(cron);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Not a valid schedule (" + e.getMessage() + "). Use six fields: second "
                    + "minute hour day month weekday, e.g. 0 15 */4 * * * for every 4 hours at minute 15");
        }
        requireAtMostHourly(expression);
        return cron;
    }

    private static void requireAtMostHourly(CronExpression expression) {
        ZonedDateTime previous = expression.next(ZonedDateTime.now(ZoneId.systemDefault()));
        if (previous == null) throw new IllegalArgumentException("This schedule never runs: check the day and the month");
        for (int i = 0; i < RUNS_CHECKED; i++) {
            ZonedDateTime next = expression.next(previous);
            if (next == null) return;
            if (Duration.between(previous, next).compareTo(MIN_TIME_BETWEEN_REFRESHES) < 0) {
                throw new IllegalArgumentException("That refreshes more than once an hour, which is too much for the job "
                        + "sites: leave at least one hour between refreshes (e.g. 0 15 * * * * = every hour)");
            }
            previous = next;
        }
    }

    private static int checkedNumber(int value, int min, int max, String label) {
        if (value < min || value > max) throw new IllegalArgumentException(label + " must be between " + min + " and " + max);
        return value;
    }

    /** A number of days the form allows, or 0 for never. */
    private static int checkedDeleteDays(int days) {
        if (days == NEVER_DELETE) return days;
        if (days < MIN_CLOSED_JOB_DAYS || days > MAX_CLOSED_JOB_DAYS) {
            throw new IllegalArgumentException("Days before a closed job is deleted must be between " + MIN_CLOSED_JOB_DAYS
                    + " and " + MAX_CLOSED_JOB_DAYS + ", or 0 for never");
        }
        return days;
    }
}
