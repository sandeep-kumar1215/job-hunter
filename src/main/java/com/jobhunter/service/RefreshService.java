package com.jobhunter.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Service;

import com.jobhunter.admin.AdminSettings;
import com.jobhunter.config.AppProperties;
import com.jobhunter.model.SourceRun;
import com.jobhunter.repo.SourceRunRepository;
import com.jobhunter.search.SearchBacklog;
import com.jobhunter.search.SearchBacklogService;
import com.jobhunter.source.JobSource;
import com.jobhunter.source.RawJob;
import com.jobhunter.source.ats.CompanyFeedSource;
import com.jobhunter.util.Text;

import jakarta.annotation.PreDestroy;

/**
 * Runs the sources one after another in the background, never two runs at once: a refresh of all sources
 * ("Refresh all", or the schedule), "Find jobs" (explore), and the searches of the search backlog.
 * The schedule is the admin's cron (AdminSettings). It is planned with Spring's TaskScheduler and planned again
 * whenever the admin changes it (reschedule), so a change applies at once, without a restart.
 * Between two refreshes a light backlog search runs every few minutes (the admin's "Backlog search every N minutes",
 * 30 by default): it explores the next few searches of the backlog only (scheduledBacklogSearch), so a search people
 * made is fetched within the hour, not at the next 4-hourly refresh. It runs while the scheduled refresh is on.
 * After the reads it applies the closed-job rules (ClosedJobService): the company boards read whole, then, after a
 * refresh of all sources, "not seen for 30 days" (the admin's number of days, Admin → Settings → Closed jobs).
 */
@Service
public class RefreshService {

    private static final Logger log = LoggerFactory.getLogger(RefreshService.class);

    /** At most this many words per explore: each word is searched on every searchable source. */
    public static final int MAX_TERMS = 5;
    /** Longer search words are not sent to the job sites. */
    public static final int MAX_TERM_LENGTH = 60;
    /** Same as the default schedule: older data than this is refreshed when the app starts. */
    private static final java.time.Duration STALE_AFTER = java.time.Duration.ofHours(4);
    /** The reason a backlog search that cannot be sent to the job sites fails (see exploreBacklog). */
    static final String TOO_LONG_TO_SEARCH = "Too long to send to the job sites";

    /**
     * What one explore did.
     *
     * @param asked    how many sources were asked
     * @param answered how many of them answered (even with no job); the others failed
     * @param failures what the failed sources said, e.g. "remotive failed (HTTP 503)"
     */
    record ExploreResult(int asked, int answered, String failures) {}

    private final List<JobSource> sources;
    private final IngestService ingest;
    private final SourceRunRepository runs;
    private final AppProperties props;
    private final AdminSettings settings;
    private final SearchBacklogService backlog;
    private final ClosedJobService closedJobs;
    private final TaskScheduler scheduler;
    private final SourceSwitches switches;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "refresh");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile String current = "";
    private volatile Instant lastFinished;
    /** The planned scheduled refresh; null while the schedule is off. Only reschedule() changes it. */
    private ScheduledFuture<?> plannedRefresh;
    /** The planned light backlog searches (every N minutes); null while the schedule is off. Only reschedule() changes it. */
    private ScheduledFuture<?> plannedBacklogSearches;
    /** True while the running run is a light backlog search (a scheduled refresh then waits for it, see scheduled). */
    private volatile boolean backlogSearchRunning;
    /** A scheduled refresh came while a light backlog search was running: it starts as soon as that one ends. */
    private final AtomicBoolean refreshWaiting = new AtomicBoolean(false);
    /** Announces the end of a full refresh (FullRefreshFinished); none for the tests that build this by hand. */
    private ApplicationEventPublisher events;

    /** For the tests that build the service by hand: every source counts as switched on (SourceSwitches). */
    public RefreshService(List<JobSource> sources, IngestService ingest, SourceRunRepository runs, AppProperties props,
                          AdminSettings settings, SearchBacklogService backlog, ClosedJobService closedJobs,
                          TaskScheduler scheduler) {
        this(sources, ingest, runs, props, settings, backlog, closedJobs, scheduler, SourceSwitches.EVERY_SOURCE_ON);
    }

    /** @param switches the admin's On/Off switch of each source (Admin → Sources); see switchedOnSources */
    @Autowired
    public RefreshService(List<JobSource> sources, IngestService ingest, SourceRunRepository runs, AppProperties props,
                          AdminSettings settings, SearchBacklogService backlog, ClosedJobService closedJobs,
                          TaskScheduler scheduler, SourceSwitches switches) {
        List<JobSource> ordered = new ArrayList<>(sources);
        // Quick sources first; the long company-feed pass last
        ordered.sort(Comparator.comparing((JobSource s) -> s instanceof CompanyFeedSource).thenComparing(JobSource::name));
        this.sources = ordered;
        this.ingest = ingest;
        this.runs = runs;
        this.props = props;
        this.settings = settings;
        this.backlog = backlog;
        this.closedJobs = closedJobs;
        this.scheduler = scheduler;
        this.switches = switches;
    }

    /** Spring hands over its event publisher (a setter, so the constructors used by the tests stay as they are). */
    @Autowired
    public void setEvents(ApplicationEventPublisher events) {
        this.events = events;
    }

    /** Every source, also the ones the admin has switched off (the dashboard lists them all). */
    public List<JobSource> sources() {
        return sources;
    }

    public boolean running() {
        return running.get();
    }

    public String current() {
        return current;
    }

    public Instant lastFinished() {
        return lastFinished;
    }

    // ------------------------------------------------------------------ starting a run

    /** Starts a refresh of all sources (only = null) or of the named ones. False if one is already running. */
    public boolean start(Set<String> only) {
        return inBackground(() -> runAll(only));
    }

    /**
     * Explore / "Find jobs": searches every keyword-capable source for the given words right now.
     * False if a refresh is already running (or no usable word was given).
     */
    public boolean explore(List<String> terms) {
        List<String> clean = cleanTerms(terms);
        if (clean.isEmpty()) return false;
        return inBackground(() -> exploreRun(clean, "Finding", true));
    }

    /** "Fetch now" on a search of the backlog: explores it like "Find jobs". False if a refresh is already running. */
    public boolean exploreBacklogNow(SearchBacklog search) {
        return inBackground(() -> exploreBacklog(List.of(search), true));
    }

    /**
     * The scheduled refresh: every source, then the most searched searches of the backlog
     * (AdminSettings.backlogPerRefresh of them), in the same background run.
     */
    public void scheduled() {
        boolean started = inBackground(() -> {
            runAll(null);
            exploreBacklog(backlog.dueForExplore(settings.backlogPerRefresh()), false);
        }, false);
        if (started) return;
        if (!backlogSearchRunning) {
            log.info("Scheduled refresh skipped: one is already running");
            return;
        }
        // A light backlog search takes a few minutes: the refresh of every source must not wait 4 more hours for it
        refreshWaiting.set(true);
        log.info("Scheduled refresh waits for the backlog search that is running");
        if (!running.get()) startWaitingRefresh();      // that search ended in the meantime
    }

    /**
     * The light backlog search, every AdminSettings.backlogEveryMinutes (planned by reschedule): the next
     * AdminSettings.backlogPerRun searches of the backlog (most searched first, as dueForExplore picks them), on the
     * same worker, so never during another run: while a refresh, "Find jobs" or "Fetch now" runs, it skips this time.
     * Like the scheduled refresh, it leaves a resting source alone and asks only the switched-on sources.
     */
    public void scheduledBacklogSearch() {
        List<SearchBacklog> due = backlog.dueForExplore(settings.backlogPerRun());
        if (due.isEmpty()) return;
        boolean started = inBackground(() -> exploreBacklog(due, false), true);
        if (!started) log.info("Backlog search skipped: another run is going on; the next one is in {} minutes",
                settings.backlogEveryMinutes());
    }

    /** Runs the work on the refresh thread. False, and nothing done, when a run is already going on. */
    private boolean inBackground(Runnable work) {
        return inBackground(work, false);
    }

    /** @param lightBacklogSearch true for scheduledBacklogSearch: a scheduled refresh coming meanwhile waits for it */
    private boolean inBackground(Runnable work, boolean lightBacklogSearch) {
        if (!running.compareAndSet(false, true)) return false;
        backlogSearchRunning = lightBacklogSearch;
        try {
            worker.submit(() -> {
                try {
                    work.run();
                } catch (RuntimeException e) {
                    log.error("Refresh failed", e);
                } finally {
                    current = "";
                    lastFinished = Instant.now();
                    backlogSearchRunning = false;
                    running.set(false);
                    startWaitingRefresh();
                }
            });
        } catch (RejectedExecutionException e) {
            // the app is stopping (stop() shut the worker down): nothing runs any more
            backlogSearchRunning = false;
            running.set(false);
            return false;
        }
        return true;
    }

    /** The scheduled refresh that waited for a light backlog search starts now (once). */
    private void startWaitingRefresh() {
        if (refreshWaiting.compareAndSet(true, false)) scheduled();
    }

    /** The words worth sending to the job sites: trimmed, not blank, not too long, no repeats, at most MAX_TERMS. */
    static List<String> cleanTerms(List<String> terms) {
        if (terms == null) return List.of();
        return terms.stream().filter(Objects::nonNull).map(String::trim)
                .filter(t -> !t.isEmpty() && t.length() <= MAX_TERM_LENGTH).distinct().limit(MAX_TERMS).toList();
    }

    // ------------------------------------------------------------------ the schedule

    /**
     * Plans the next scheduled refresh from the admin's current cron, replacing the plan made before (so there is
     * never more than one): at start-up and after every change of the setting. "-" = no scheduled refresh.
     * The light backlog searches are planned with it (planBacklogSearches): they run while the scheduled refresh is on.
     */
    public synchronized void reschedule() {
        if (plannedRefresh != null) plannedRefresh.cancel(false);
        plannedRefresh = null;
        String cron = settings.refreshCron();
        if (AdminSettings.isOff(cron)) {
            log.info("The scheduled refresh is off");
            planBacklogSearches();
            return;
        }
        try {
            // CronTrigger works out each next start from the cron, in this computer's time zone
            plannedRefresh = scheduler.schedule(this::scheduled, new CronTrigger(cron));
            log.info("Scheduled refresh: {}", cron);
        } catch (IllegalArgumentException e) {
            log.error("The refresh schedule \"{}\" is not valid, so nothing refreshes by itself: {}", cron, e.getMessage());
        }
        planBacklogSearches();
    }

    /**
     * Plans the light backlog search every AdminSettings.backlogEveryMinutes, the first one that long from now,
     * replacing the plan made before. None while no scheduled refresh is planned: "-" means Job Hunter does not go
     * to the job sites by itself ("Fetch now" and "Find jobs" still work).
     */
    private void planBacklogSearches() {
        if (plannedBacklogSearches != null) plannedBacklogSearches.cancel(false);
        plannedBacklogSearches = null;
        if (plannedRefresh == null) return;
        Duration every = Duration.ofMinutes(settings.backlogEveryMinutes());
        plannedBacklogSearches = scheduler.scheduleAtFixedRate(this::scheduledBacklogSearch, Instant.now().plus(every), every);
        log.info("Backlog search: every {} minutes, {} search(es) each time", every.toMinutes(), settings.backlogPerRun());
    }

    /** When the planned scheduled refresh starts; null when the schedule is off. */
    public synchronized Instant nextScheduledRun() {
        if (plannedRefresh == null || plannedRefresh.isCancelled()) return null;
        return Instant.now().plusMillis(plannedRefresh.getDelay(TimeUnit.MILLISECONDS));
    }

    /** When the next light backlog search starts; null when none is planned (the scheduled refresh is off). */
    public synchronized Instant nextBacklogSearch() {
        if (plannedBacklogSearches == null || plannedBacklogSearches.isCancelled()) return null;
        return Instant.now().plusMillis(plannedBacklogSearches.getDelay(TimeUnit.MILLISECONDS));
    }

    @EventListener(ApplicationReadyEvent.class)
    @Order(10)
    public void onStartup() {
        reschedule();
        // Refresh at once when the data is stale: the very first start, or the last complete refresh is older than
        // the 4-hour schedule (for example the app was closed in the middle of one). The schedule takes over after.
        if (props.isRefreshOnStartup() || (props.isFirstRunRefresh() && stale())) start(null);
    }

    /**
     * A source run is saved only when the source finishes, and the company feeds always run last,
     * so their latest finished run marks the last complete refresh. While the admin has switched the company feeds
     * off, only an empty start (no run yet) counts as stale: the schedule refreshes the rest.
     */
    boolean stale() {
        String last = switchedOnSources().stream().filter(src -> src instanceof CompanyFeedSource).map(JobSource::name).findFirst().orElse(null);
        if (last == null) return runs.count() == 0;
        List<SourceRun> recent = runs.findTop3BySourceOrderByStartedAtDesc(last);
        return recent.isEmpty() || recent.get(0).getFinishedAt() == null
                || recent.get(0).getFinishedAt().isBefore(Instant.now().minus(STALE_AFTER));
    }

    // ------------------------------------------------------------------ the runs (on the refresh thread)

    /**
     * Explores the backlog searches MAX_TERMS at a time (each batch like one "Find jobs"). A batch becomes FETCHED only
     * when at least one source answered; when every source asked failed, it is one failed attempt for each search
     * (SearchBacklogService.markFailed: after 3 in a row the search is FAILED, with the reason, for the admin).
     *
     * @param byHand true for the admin's "Fetch now"; false for the scheduled refresh (see exploreRun)
     */
    private void exploreBacklog(List<SearchBacklog> searches, boolean byHand) {
        for (int from = 0; from < searches.size(); from += MAX_TERMS) {
            List<SearchBacklog> batch = searches.subList(from, Math.min(searches.size(), from + MAX_TERMS));
            List<String> terms = new ArrayList<>();
            List<Long> ids = new ArrayList<>();
            for (SearchBacklog search : batch) {
                terms.add(search.getQuery());
                ids.add(search.getId());
            }
            List<String> clean = cleanTerms(terms);
            if (clean.isEmpty()) {
                backlog.markFailed(ids, TOO_LONG_TO_SEARCH);
                continue;
            }
            ExploreResult result = exploreRun(clean, "Backlog search", byHand);
            // No source asked (all of them resting): the searches stay in the queue, as they were, for the next refresh
            if (result.asked() == 0) continue;
            if (result.answered() > 0) backlog.markFetched(ids);
            else backlog.markFailed(ids, result.failures());
        }
    }

    /**
     * @param what   what the dashboard shows while it runs, e.g. "Finding" ("Finding "java": remotive")
     * @param byHand true for "Find jobs" and "Fetch now". The scheduled refresh's backlog searches (false) leave a
     *               resting source alone, as the scheduled refresh itself does (see resting)
     */
    private ExploreResult exploreRun(List<String> terms, String what, boolean byHand) {
        SourceRun run = new SourceRun();
        run.setSource("explore");
        run.setStartedAt(Instant.now());
        List<String> notes = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        int fetched = 0, matched = 0, added = 0, asked = 0, answered = 0;
        for (JobSource s : switchedOnSources()) {
            if (!s.searchable() || !s.configured()) continue;
            if (!byHand && resting(s)) {
                notes.add(s.name() + " resting after 3 failures");
                continue;
            }
            asked++;
            current = what + " \"" + String.join(", ", terms) + "\": " + s.name();
            try {
                IngestService.Result res = ingest.ingest(s.search(terms));
                fetched += res.fetched();
                matched += res.matched();
                added += res.added();
                answered++;
                notes.add(s.name() + " " + res.added() + " new");
            } catch (Exception e) {
                String failure = s.name() + " failed (" + Text.cut(e.getMessage(), 80) + ")";
                notes.add(failure);
                failures.add(failure);
                log.warn("Explore {} failed: {}", s.name(), e.toString());
            }
        }
        run.setFetched(fetched);
        run.setMatched(matched);
        run.setAdded(added);
        // Sources were asked and not one answered: the explore failed (it found nothing because nobody answered)
        run.setOutcome(asked > 0 && answered == 0 ? "error" : "ok");
        run.setMessage(Text.cut("\"" + String.join(", ", terms) + "\": " + String.join("; ", notes), 1000));
        run.setFinishedAt(Instant.now());
        runs.save(run);
        return new ExploreResult(asked, answered, String.join("; ", failures));
    }

    /**
     * The sources the admin has not switched off (Admin → Sources, SourceSwitches), in the run order. This is the one
     * check of the switches: the refresh, "Find jobs", the backlog searches and a source's Run button read only these,
     * so a switched-off source is never asked, not even by hand. The jobs it found before stay until the closed-job
     * rules close them (they are no longer seen). The Overview counts only these (AdminOverviewService).
     */
    public List<JobSource> switchedOnSources() {
        return sources.stream().filter(s -> switches.isOn(s.name())).toList();
    }

    /**
     * A source that failed 3 times in a row rests for 6 hours: the scheduled runs leave it alone, so a site that
     * refuses us is not asked again and again. A run by hand still asks it.
     */
    private boolean resting(JobSource s) {
        List<SourceRun> recent = runs.findTop3BySourceOrderByStartedAtDesc(s.name());
        return recent.size() == 3 && recent.stream().allMatch(x -> "error".equals(x.getOutcome()))
                && recent.get(0).getStartedAt() != null
                && recent.get(0).getStartedAt().isAfter(Instant.now().minus(6, java.time.temporal.ChronoUnit.HOURS));
    }

    private void runAll(Set<String> only) {
        for (JobSource s : switchedOnSources()) {
            if (only != null && !only.isEmpty() && !only.contains(s.name())) continue;
            SourceRun run = new SourceRun();
            run.setSource(s.name());
            run.setStartedAt(Instant.now());
            if (!s.configured()) {
                run.setOutcome("skipped");
                run.setMessage(Text.cut(s.setupHint(), 1000));
                run.setFinishedAt(Instant.now());
                runs.save(run);
                continue;
            }
            // A source that failed 3 times in a row rests for 6 hours (unless you run it by hand)
            boolean byHand = only != null && only.contains(s.name());
            if (!byHand && resting(s)) {
                log.info("{} is paused after 3 failures in a row", s.name());
                continue;
            }
            current = s.name();
            try {
                List<RawJob> raws = s.fetch();
                IngestService.Result res = ingest.ingest(raws);
                run.setFetched(res.fetched());
                run.setMatched(res.matched());
                run.setAdded(res.added());
                run.setOutcome("ok");
                log.info("{}: fetched {}, matched {}, new {}", s.name(), res.fetched(), res.matched(), res.added());
                if (s instanceof CompanyFeedSource feeds) closeJobsOffTheirBoards(feeds, res.listedJobIds());
            } catch (Exception e) {
                run.setOutcome("error");
                run.setMessage(Text.cut(e.getClass().getSimpleName() + ": " + e.getMessage(), 1000));
                log.warn("{} failed: {}", s.name(), e.toString());
            }
            run.setFinishedAt(Instant.now());
            runs.save(run);
        }
        // Every source has just been read, so a job still listed anywhere has just been seen
        if (only == null || only.isEmpty()) {
            closeJobsNoLongerSeen();
            announceFullRefresh();
        }
    }

    /** Tells the listeners (the self-test) that every source was read. A problem there never stops the refresh. */
    private void announceFullRefresh() {
        if (events == null) return;
        try {
            events.publishEvent(new FullRefreshFinished(Instant.now()));
        } catch (RuntimeException e) {
            log.warn("A check after the refresh failed: {}", e.toString());
        }
    }

    /**
     * ClosedJobService rule 1 for every company board this read got whole. Never throws: a problem here is only
     * written to the log, so the read itself still counts as done.
     *
     * @param listedJobIds the stored jobs the read named (IngestService.Result)
     */
    private void closeJobsOffTheirBoards(CompanyFeedSource feeds, Set<Long> listedJobIds) {
        int missing = 0, closed = 0;
        try {
            for (CompanyFeedSource.BoardRead board : feeds.completeReads()) {
                ClosedJobService.BoardResult result = closedJobs.afterCompleteRead(board, listedJobIds);
                if (result.ignored()) continue;
                missing += result.missing() - result.closed();
                closed += result.closed();
            }
        } catch (RuntimeException e) {
            log.warn("Could not check the company boards for closed jobs: {}", e.toString());
        }
        if (missing + closed > 0) {
            log.info("Company boards: {} job(s) closed, {} more may be closed (left out by this read only)", closed, missing);
        }
    }

    /** ClosedJobService rule 2. A problem here never stops the refresh. */
    private void closeJobsNoLongerSeen() {
        try {
            closedJobs.closeJobsNoLongerSeen();
        } catch (RuntimeException e) {
            log.warn("Could not close the jobs no source has listed for a while: {}", e.toString());
        }
    }

    @PreDestroy
    public synchronized void stop() {
        if (plannedRefresh != null) plannedRefresh.cancel(false);
        if (plannedBacklogSearches != null) plannedBacklogSearches.cancel(false);
        worker.shutdownNow();
    }
}
