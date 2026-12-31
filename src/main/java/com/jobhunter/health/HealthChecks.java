package com.jobhunter.health;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import com.jobhunter.admin.AdminSettings;
import com.jobhunter.admin.RegionSettingsService;
import com.jobhunter.model.Company;
import com.jobhunter.model.SourceRun;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.repo.SourceRunRepository;
import com.jobhunter.service.RefreshService;
import com.jobhunter.service.Regions;
import com.jobhunter.source.JobSource;
import com.jobhunter.source.ats.AtsFeeds;
import com.jobhunter.source.ats.CompanyFeedSource;
import com.jobhunter.userdata.JobFilter;
import com.jobhunter.util.Text;

/**
 * The seven checks of the self-test (SelfTestService runs them), each answering one question a job seeker would
 * otherwise answer the hard way, by finding nothing:
 * a. do the sample searches find open jobs, through the same query as the Jobs page ("Match my skills" off, All places)?
 * b. does every place of the Jobs page's switch (India, Remote, each region) have open jobs?
 * c. are there open internships and open fresher jobs?
 * d. did every switched-on source read successfully within the last 2 refresh periods?
 * e. did a company's job reader silently drop to 0 jobs?
 * f. did the last full refresh end within the last 2 refresh periods (is the schedule alive)?
 * g. does the database answer within 2 seconds?
 * They only read the database: never a request to a job site.
 */
@Component
public class HealthChecks {

    /** The seven checks, in the order the Health card lists them: a short fixed key and what is checked. */
    public enum Check {
        SEARCHES("searches", "Sample searches find open jobs"),
        REGIONS("regions", "Every place of the Jobs page has open jobs"),
        ENTRY_LEVEL("entry-level", "Internships and fresher jobs are open"),
        SOURCES("sources", "Every switched-on source read successfully lately"),
        READERS("readers", "No company job reader silently dropped to 0"),
        REFRESH("refresh", "The scheduled refresh is alive"),
        DATABASE("database", "The database answers quickly");

        private final String key;
        private final String title;

        Check(String key, String title) {
            this.key = key;
            this.title = title;
        }

        /** This check's line with its verdict, its sentence and its numbers. */
        public HealthCheck result(HealthStatus status, String message, Map<String, Long> numbers) {
            return new HealthCheck(key, title, status, message, numbers);
        }
    }

    /** Fewer open jobs than this for a sample search is a warning (0 is a failure). */
    static final int FEW_JOBS = 5;
    /** A source or the refresh may be late by up to this many refresh periods (one missed refresh is fine). */
    static final int PERIODS_ALLOWED = 2;
    /** A source that failed this many times in a row (it then rests, see RefreshService) is a warning. */
    static final int FAILURES_IN_A_ROW = 3;
    static final Duration SLOW_DATABASE = Duration.ofSeconds(2);
    /** At most this many names in one message (the numbers still count all of them). */
    static final int MAX_NAMES_SHOWN = 10;
    /** No user: nobody's score or saved state counts, as in repo.JobPageQueryImpl.countOpenForSearch. */
    private static final Long NOBODY = -1L;
    private static final String OK = "ok";
    private static final String ERROR = "error";
    private static final String SKIPPED = "skipped";

    private final JobRepository jobs;
    private final HealthQueries queries;
    private final HealthSearchesService searches;
    private final RegionSettingsService regions;
    private final RefreshService refresh;
    private final SourceRunRepository runs;
    private final AdminSettings settings;

    public HealthChecks(JobRepository jobs, HealthQueries queries, HealthSearchesService searches,
                        RegionSettingsService regions, RefreshService refresh, SourceRunRepository runs,
                        AdminSettings settings) {
        this.jobs = jobs;
        this.queries = queries;
        this.searches = searches;
        this.regions = regions;
        this.refresh = refresh;
        this.runs = runs;
        this.settings = settings;
    }

    // ------------------------------------------------------------------ a. sample searches

    public HealthCheck sampleSearches() {
        Map<String, Long> numbers = new LinkedHashMap<>();
        List<String> none = new ArrayList<>();
        List<String> few = new ArrayList<>();
        for (String search : searches.searches()) {
            long open = jobs.countOpenForSearch(search);       // the Jobs page's own query, every place
            numbers.put(search, open);
            if (open == 0) none.add(search);
            else if (open < FEW_JOBS) few.add(search);
        }
        if (!none.isEmpty()) {
            return Check.SEARCHES.result(HealthStatus.FAIL, "No open job for " + quoted(none)
                    + ". A student searching this finds nothing: check the sources and Admin → Settings → Search synonyms.", numbers);
        }
        if (!few.isEmpty()) {
            return Check.SEARCHES.result(HealthStatus.WARN, "Fewer than " + FEW_JOBS + " open jobs for " + quoted(few)
                    + ". Check the sources, or add a synonym.", numbers);
        }
        return Check.SEARCHES.result(HealthStatus.PASS, "All " + numbers.size() + " searches find open jobs.", numbers);
    }

    // ------------------------------------------------------------------ b. every place of the switch

    /** The places of GET /api/site/regions, without "All" (it is every place together, not a place of its own). */
    public HealthCheck regions() {
        Map<String, Long> numbers = new LinkedHashMap<>();
        List<String> empty = new ArrayList<>();
        boolean indiaEmpty = false;
        for (RegionSettingsService.SwitchOption place : regions.switchOptions()) {
            if (JobFilter.Where.ALL.name().equalsIgnoreCase(place.key())) continue;
            long open = countOpen(JobFilter.of("ALL", 0, false, null, null, null, null, null, "score", place.key()));
            numbers.put(place.label(), open);
            if (open > 0) continue;
            empty.add(place.label());
            if (Regions.INDIA_KEY.equals(place.key())) indiaEmpty = true;
        }
        if (indiaEmpty) {
            return Check.REGIONS.result(HealthStatus.FAIL, "India has no open job: the Jobs page's default list is empty"
                    + (empty.size() > 1 ? "; also empty: " + String.join(", ", empty.subList(1, empty.size())) : "") + ".", numbers);
        }
        if (!empty.isEmpty()) {
            return Check.REGIONS.result(HealthStatus.WARN, "No open job in " + String.join(", ", empty)
                    + ". Check the region's place names in Admin → Settings → Regions.", numbers);
        }
        return Check.REGIONS.result(HealthStatus.PASS, "India, Remote and every region have open jobs.", numbers);
    }

    // ------------------------------------------------------------------ c. internships and freshers

    public HealthCheck internshipsAndFreshers() {
        long internships = countOpen(everyPlace().withJobType("internship"));
        long freshers = queries.countOpenFresherJobs();
        Map<String, Long> numbers = new LinkedHashMap<>();
        numbers.put("internships", internships);
        numbers.put("fresher jobs (0 years)", freshers);
        List<String> missing = new ArrayList<>();
        if (internships == 0) missing.add("no open internship");
        if (freshers == 0) missing.add("no open job for freshers (0 years)");
        if (!missing.isEmpty()) {
            return Check.ENTRY_LEVEL.result(HealthStatus.FAIL, cap(String.join(" and ", missing))
                    + ": students find nothing in the Experience filter.", numbers);
        }
        return Check.ENTRY_LEVEL.result(HealthStatus.PASS, internships + " internships and " + freshers
                + " fresher jobs are open.", numbers);
    }

    // ------------------------------------------------------------------ d. sources

    public HealthCheck sources(Instant now) {
        Optional<Duration> period = refreshPeriod();
        if (period.isEmpty()) {
            return Check.SOURCES.result(HealthStatus.WARN, "The scheduled refresh is off (Admin → Settings), so the "
                    + "sources are only read by hand.", Map.of());
        }
        Duration allowed = period.get().multipliedBy(PERIODS_ALLOWED);
        SourceStates states = sourceStates(now.minus(allowed));
        Map<String, Long> numbers = new LinkedHashMap<>();
        numbers.put("read lately", (long) states.fresh().size());
        numbers.put("late", (long) states.late().size());
        numbers.put("failing", (long) states.failing().size());
        numbers.put("not set up", (long) states.notSetUp().size());
        String setUpNote = states.notSetUp().isEmpty() ? "" : " Not set up, so skipped: " + names(states.notSetUp()) + ".";
        if (states.late().isEmpty() && states.failing().isEmpty()) {
            return Check.SOURCES.result(HealthStatus.PASS, states.fresh().size() + " sources read successfully within "
                    + "the last " + hours(allowed) + "." + setUpNote, numbers);
        }
        List<String> problems = new ArrayList<>();
        if (!states.failing().isEmpty()) problems.add("failed " + FAILURES_IN_A_ROW + " times in a row: " + names(states.failing()));
        if (!states.late().isEmpty()) problems.add("no successful read for over " + hours(allowed) + ": " + names(states.late()));
        return Check.SOURCES.result(HealthStatus.WARN, cap(String.join("; ", problems))
                + ". See Admin → Sources." + setUpNote, numbers);
    }

    /** The switched-on sources by state, each a list of names (see sourceStates). */
    private record SourceStates(List<String> fresh, List<String> late, List<String> failing, List<String> notSetUp) {}

    /**
     * Sorts the switched-on sources: not set up (its newest run was "skipped": a key is missing; not a failure),
     * failing (its last FAILURES_IN_A_ROW runs all failed), late (no successful read since tooOld) or fresh.
     */
    private SourceStates sourceStates(Instant tooOld) {
        SourceStates states = new SourceStates(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        for (JobSource source : refresh.switchedOnSources()) {
            String name = source.name();
            List<SourceRun> recent = runs.findTop3BySourceOrderByStartedAtDesc(name);
            if (!recent.isEmpty() && SKIPPED.equals(recent.get(0).getOutcome())) states.notSetUp().add(name);
            else if (failedEveryTime(recent)) states.failing().add(name);
            else if (lastSuccess(name).filter(at -> at.isAfter(tooOld)).isEmpty()) states.late().add(name);
            else states.fresh().add(name);
        }
        return states;
    }

    private static boolean failedEveryTime(List<SourceRun> recent) {
        if (recent.size() < FAILURES_IN_A_ROW) return false;
        for (SourceRun run : recent) {
            if (!ERROR.equals(run.getOutcome())) return false;
        }
        return true;
    }

    private Optional<Instant> lastSuccess(String source) {
        return runs.findFirstBySourceAndOutcomeOrderByStartedAtDesc(source, OK).map(SourceRun::getFinishedAt);
    }

    // ------------------------------------------------------------------ e. company readers that dropped to 0

    public HealthCheck readersDroppedToZero() {
        List<String> dropped = new ArrayList<>();
        long jobsBefore = 0;
        for (Company company : queries.companiesDroppedToZero()) {
            if (!AtsFeeds.supports(company.getAtsType())) continue;       // no reader any more: nothing to read
            dropped.add(company.getName() + " (" + company.getPreviousCount() + " → 0)");
            jobsBefore += company.getPreviousCount();
        }
        Map<String, Long> numbers = new LinkedHashMap<>();
        numbers.put("readers at 0", (long) dropped.size());
        numbers.put("jobs they had", jobsBefore);
        if (dropped.isEmpty()) {
            return Check.READERS.result(HealthStatus.PASS, "No company reader went from jobs to 0 jobs.", numbers);
        }
        return Check.READERS.result(HealthStatus.WARN, dropped.size() + " company reader(s) found 0 jobs after "
                + "finding some before: " + names(dropped) + ". Open their careers page: the company may have moved "
                + "its job system (Admin → Companies).", numbers);
    }

    // ------------------------------------------------------------------ f. the scheduler

    public HealthCheck lastFullRefresh(Instant now) {
        Optional<Duration> period = refreshPeriod();
        if (period.isEmpty()) {
            return Check.REFRESH.result(HealthStatus.WARN, "The scheduled refresh is off (Admin → Settings): new "
                    + "jobs come in only when you press Refresh all.", Map.of());
        }
        Instant last = lastFullRefreshEnd();
        Duration allowed = period.get().multipliedBy(PERIODS_ALLOWED);
        Map<String, Long> numbers = new LinkedHashMap<>();
        numbers.put("hours between refreshes", period.get().toHours());
        if (last == null) {
            return Check.REFRESH.result(HealthStatus.FAIL, "No full refresh has finished yet.", numbers);
        }
        long hoursAgo = Duration.between(last, now).toHours();
        numbers.put("hours since the last one", hoursAgo);
        if (last.isBefore(now.minus(allowed))) {
            return Check.REFRESH.result(HealthStatus.FAIL, "The last full refresh ended " + hoursAgo + " hours ago "
                    + "(more than " + hours(allowed) + "): the schedule may have stopped. Restart the app and look in the log.", numbers);
        }
        return Check.REFRESH.result(HealthStatus.PASS, "The last full refresh ended " + hoursAgo + " hour(s) ago.", numbers);
    }

    /**
     * When the last refresh of every source ended. A source run is saved when the source finishes and the company
     * feeds always run last (RefreshService), so their newest finished run marks it; while the company feeds are
     * switched off, the newest finished run of any switched-on source does.
     */
    private Instant lastFullRefreshEnd() {
        List<JobSource> switchedOn = refresh.switchedOnSources();
        for (JobSource source : switchedOn) {
            if (source instanceof CompanyFeedSource) return newestFinished(List.of(source));
        }
        return newestFinished(switchedOn);
    }

    private Instant newestFinished(List<JobSource> sources) {
        Instant newest = null;
        for (JobSource source : sources) {
            Optional<SourceRun> run = runs.findFirstBySourceOrderByStartedAtDesc(source.name());
            Instant finished = run.map(SourceRun::getFinishedAt).orElse(null);
            if (finished != null && (newest == null || finished.isAfter(newest))) newest = finished;
        }
        return newest;
    }

    // ------------------------------------------------------------------ g. the database

    public HealthCheck database() {
        long started = System.nanoTime();
        long open = queries.countOpenJobs();
        Duration took = Duration.ofNanos(System.nanoTime() - started);
        Map<String, Long> numbers = new LinkedHashMap<>();
        numbers.put("milliseconds", took.toMillis());
        numbers.put("open jobs", open);
        if (took.compareTo(SLOW_DATABASE) > 0) {
            return Check.DATABASE.result(HealthStatus.FAIL, "Counting the open jobs took " + took.toMillis()
                    + " ms (more than " + SLOW_DATABASE.toSeconds() + " s): pages will be slow. Close other heavy "
                    + "programs; if it stays slow, restart PostgreSQL.", numbers);
        }
        return Check.DATABASE.result(HealthStatus.PASS, "Answered in " + took.toMillis() + " ms.", numbers);
    }

    // ------------------------------------------------------------------ helpers

    /**
     * The time between two scheduled refreshes, from the admin's cron (the longest gap of the next few, for a cron
     * like "8:15 and 20:15"); empty while the schedule is off.
     */
    Optional<Duration> refreshPeriod() {
        List<Instant> next = settings.nextRefreshes(4);
        Duration longest = null;
        for (int i = 1; i < next.size(); i++) {
            Duration gap = Duration.between(next.get(i - 1), next.get(i));
            if (longest == null || gap.compareTo(longest) > 0) longest = gap;
        }
        return Optional.ofNullable(longest);
    }

    /** How many open jobs the Jobs page lists for this filter, as nobody in particular sees them. */
    private long countOpen(JobFilter filter) {
        return jobs.pageForUser(NOBODY, filter, PageRequest.of(0, 1)).getTotalElements();
    }

    private static JobFilter everyPlace() {
        return JobFilter.of("ALL", 0, false, null, null, null, null, null, "score", "all");
    }

    /** "a", "b" and 3 more: the first MAX_NAMES_SHOWN names. */
    private static String names(List<String> all) {
        if (all.size() <= MAX_NAMES_SHOWN) return String.join(", ", all);
        return String.join(", ", all.subList(0, MAX_NAMES_SHOWN)) + " and " + (all.size() - MAX_NAMES_SHOWN) + " more";
    }

    private static String quoted(List<String> searches) {
        List<String> quoted = new ArrayList<>();
        for (String search : searches) quoted.add("\"" + Text.cut(search, 60) + "\"");
        return names(quoted);
    }

    private static String hours(Duration duration) {
        return duration.toHours() + " hours";
    }

    private static String cap(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }
}
