package com.jobhunter.companies;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;

import com.jobhunter.config.AppProperties;
import com.jobhunter.model.Company;
import com.jobhunter.model.DiscoveryStatus;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.service.CompanyOnboarding;
import com.jobhunter.service.SourceSwitches;
import com.jobhunter.source.ats.AtsDetector;
import com.jobhunter.source.ats.AtsFeeds;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;
import com.jobhunter.util.RobotsTxt;
import com.jobhunter.util.Text;

import jakarta.annotation.PreDestroy;

/**
 * Finds the job system of the companies that have a careers page but no reader yet (for example the companies of a
 * workbook import): every refresh checks the next ones (CompanyDiscoveryStep, as many as the admin's "careers pages
 * to check per run", DiscoverySettings), "Check the next ... now" does that at once, and "Check all now" checks every
 * waiting company in the background (startCheckAll; it can be stopped).
 * <p>
 * Each company costs at most one request: its careers page, read through util/Http once the host's robots.txt allows
 * it; AtsDetector then looks at the page. When the careers address itself shows the job system (jobs.lever.co/acme),
 * no page is requested at all. A job system the app reads, whose feed the robots.txt allows: the company gets its feed,
 * and every refresh reads its jobs from then on (the company feeds run after this step, so the same refresh already
 * does). Otherwise the company stays a careers link, with the reason, and is not checked again for 30 days. The checks
 * run one after the other, with the polite pause after each request, and never two runs at once. Workday addresses are
 * never requested here: AtsDetector reads a Workday feed from the address alone, so all calls to Workday stay the
 * refresh's, behind its shared Workday limiter (AtsFeeds).
 * <p>
 * The admin's switch of the source "company-discovery" (Admin -> Sources, SourceSwitches) covers every way in: with
 * it off, neither a refresh, nor "Check the next ... now", nor "Check all now", nor the start-up switch checks a page.
 */
@Service
public class CompanyDiscovery {

    private static final Logger log = LoggerFactory.getLogger(CompanyDiscovery.class);

    /** A company kept as a link is checked again after this long: its careers site may have moved to a readable system. */
    static final Duration RECHECK_AFTER = Duration.ofDays(30);
    /** The most recent checks shown in Admin → Companies. */
    static final int RECENT_SHOWN = 10;
    /** Company.discoveryNote holds at most this much; an error message is cut shorter. */
    private static final int MAX_NOTE = 300;
    private static final int MAX_PROBLEM = 150;

    private static final int HTTP_UNAUTHORIZED = 401;
    private static final int HTTP_FORBIDDEN = 403;
    private static final int HTTP_NOT_FOUND = 404;
    private static final int HTTP_GONE = 410;
    private static final int HTTP_TOO_MANY_REQUESTS = 429;
    private static final String WORKDAY = "workday";
    /** At start-up: after CompanyService loads the company files (order 0), before ImportFolder and the refresh (10). */
    static final int STARTUP_ORDER = 4;

    static final String IN_ADDRESS = "in the careers address";
    static final String ON_PAGE = "on the careers page";
    static final String NO_SYSTEM = "No job system the app reads was found on the careers page: kept as a careers link";
    static final String BOT_CHECK = "The careers page answered with a Cloudflare bot check, which the app does not get "
            + "around: kept as a careers link";
    static final String WORKDAY_WITHOUT_SITE = "A Workday address without the name of its career site. The app does not "
            + "request Workday pages here (Workday limits every caller): open it, copy the full address (…/en-US/<site>) "
            + "and paste it in Add company";
    static final String GUESS_NOTE = "Its job system looked like %s, which was never confirmed: the discovery looks at "
            + "its careers page";
    /** Text that only Cloudflare's bot-check page has (ordinary pages behind Cloudflare do not). */
    private static final List<String> BOT_CHECK_MARKERS = List.of("_cf_chl_opt", "<title>Just a moment...</title>",
            "cf-browser-verification");
    private static final List<String> WORKDAY_SITES = List.of("myworkdayjobs.com", "myworkdaysite.com");

    /** What one check found: the new status, the job system (null when none), why, and whether it went online. */
    record Check(DiscoveryStatus status, AtsDetector.Detected system, String note, boolean wentOnline) {}

    /** What one run did. */
    public record BatchResult(int checked, int detected, int linkOnly, int failed, int waiting, Instant finishedAt) {}

    /** One of the most recent checks. */
    public record RecentCheck(Long id, String name, String careersUrl, DiscoveryStatus status, String atsType,
                              String note, Instant checkedAt) {}

    /**
     * Where "Check all now" stands (the running one, or the last one). total: the companies that were waiting when it
     * started; checked = detected (found readers) + linkOnly + failed + nextTime (could not be decided, e.g. robots.txt
     * unreadable: the next run tries again); left: still to check; stopped: the admin stopped it before the end.
     */
    public record CheckAllProgress(boolean running, boolean stopRequested, boolean stopped, int total, int checked,
                                   int detected, int linkOnly, int failed, int nextTime, int left, String current,
                                   Instant startedAt, Instant finishedAt) {}

    /**
     * The numbers of Admin → Companies. waiting: the companies the next runs will check; detected / linkOnly / failed:
     * the other checked companies by their result; readByRefresh: the companies whose feed every refresh reads.
     * batchSize: the careers pages each refresh checks (the admin's setting, within minPerRun..maxPerRun).
     * current: what the running check is doing ("7/100 Acme"), "" when none runs; lastRun: null before the first run.
     * coverage: every company in one group (CompanyCoverage); checkAll: null before the first "Check all now".
     */
    public record Progress(int companies, int readByRefresh, int withoutCareersPage, int detected, int linkOnly,
                           int failed, int waiting, int batchSize, int minPerRun, int maxPerRun, boolean running,
                           String current, BatchResult lastRun, List<RecentCheck> recent, CompanyCoverage coverage,
                           CheckAllProgress checkAll, boolean switchedOn) {}

    /** What the admin is told when a check is asked for while the source is switched off. */
    public static final String SWITCHED_OFF = "Company discovery is switched off in Admin -> Sources";

    /** Never checked first (in the order they were added), then the ones checked longest ago. */
    private static final Comparator<Company> QUEUE = Comparator
            .comparing(Company::getDiscoveryCheckedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(Company::getId, Comparator.nullsLast(Comparator.naturalOrder()));

    private final CompanyRepository companies;
    private final CareersPageReader pages;
    private final AppProperties props;
    private final IntSupplier perRun;
    private final BooleanSupplier switchedOn;
    /** Held by the run that checks companies now (a refresh's batch or "Check all now"): never two at once. */
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private final ExecutorService checkAllWorker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "company-discovery");
        thread.setDaemon(true);
        return thread;
    });
    private Clock clock = Clock.systemUTC();
    private volatile String current = "";
    private volatile BatchResult lastRun;
    private volatile CheckAllRun checkAll;

    @Autowired
    public CompanyDiscovery(CompanyRepository companies, CareersPageReader pages, AppProperties props,
                            DiscoverySettings settings, SourceSwitches switches) {
        this(companies, pages, props, settings::perRun, () -> switches.isOn(CompanyDiscoveryStep.NAME));
    }

    /** Tests: a fixed number of careers pages per run, the source switched on. */
    CompanyDiscovery(CompanyRepository companies, CareersPageReader pages, AppProperties props, IntSupplier perRun) {
        this(companies, pages, props, perRun, () -> true);
    }

    /** Tests: a fixed number of careers pages per run and a switch of their own. */
    CompanyDiscovery(CompanyRepository companies, CareersPageReader pages, AppProperties props, IntSupplier perRun,
                     BooleanSupplier switchedOn) {
        this.companies = companies;
        this.pages = pages;
        this.props = props;
        this.perRun = perRun;
        this.switchedOn = switchedOn;
    }

    /** False when the admin has switched the source "company-discovery" off (Admin -> Sources). */
    public boolean isSwitchedOn() {
        return switchedOn.getAsBoolean();
    }

    /** Tests set a fixed time. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    /** The careers pages each refresh checks (the admin's setting). */
    public int perRun() {
        return perRun.getAsInt();
    }

    /** True while a run checks companies (a refresh's batch or "Check all now"). */
    public boolean isChecking() {
        return busy.get();
    }

    // ------------------------------------------------------------------ a refresh's run

    /**
     * Checks the next perRun() waiting companies, one after the other (on the refresh thread). While "Check all now"
     * runs it checks nothing: that run is checking these companies already. Nor while the source is switched off.
     */
    public BatchResult checkNextBatch() throws InterruptedException {
        if (!isSwitchedOn()) {
            log.info("Company discovery: switched off in Admin -> Sources, so this run checks no careers page");
            return new BatchResult(0, 0, 0, 0, 0, clock.instant());
        }
        if (!busy.compareAndSet(false, true)) {
            log.info("Company discovery: \"Check all now\" is checking the companies, so this run checks none");
            return new BatchResult(0, 0, 0, 0, 0, clock.instant());
        }
        try {
            List<Company> batch = nextBatch();
            Tally tally = new Tally();
            for (int i = 0; i < batch.size(); i++) {
                Company company = batch.get(i);
                current = (i + 1) + "/" + batch.size() + " " + company.getName();
                tally.count(checkAndSave(company));
            }
            lastRun = tally.result(clock.instant());
            if (!batch.isEmpty()) {
                log.info("Company discovery: {} checked, {} job systems found, {} kept as links, {} failed, {} for next time",
                        lastRun.checked(), lastRun.detected(), lastRun.linkOnly(), lastRun.failed(), lastRun.waiting());
            }
            return lastRun;
        } finally {
            current = "";
            busy.set(false);
        }
    }

    /** The next companies to check: the first perRun() of dueCompanies(). */
    List<Company> nextBatch() {
        List<Company> due = dueCompanies();
        int size = perRun();
        return due.size() > size ? new ArrayList<>(due.subList(0, size)) : due;
    }

    /** Every company the discovery should look at now: switched on and due (see isDue), never checked first. */
    List<Company> dueCompanies() {
        Instant now = clock.instant();
        List<Company> due = new ArrayList<>();
        for (Company c : companies.findByEnabledTrueOrderByNameAsc()) {
            if (isDue(c, now)) due.add(c);
        }
        due.sort(QUEUE);
        return due;
    }

    /**
     * True for a company with a careers page and no job system the app reads, that was never checked, could not be
     * decided last time (WAITING), or was checked RECHECK_AFTER ago or longer. "No job system the app reads" covers
     * the undecided types (none, "unknown", "none", a guess such as "successfactors?", see AtsTypes) as well as the
     * systems the app only recognises (darwinbox, custom, ...). A company that the discovery once gave a reader
     * (DETECTED) and has none now (an older version reloaded data/companies-feeds.json over it) is due at once.
     */
    static boolean isDue(Company c, Instant now) {
        if (Text.blank(c.getCareersUrl()) || AtsFeeds.supports(c.getAtsType())) return false;
        DiscoveryStatus status = c.getDiscoveryStatus();
        if (c.getDiscoveryCheckedAt() == null || status == null) return true;
        if (status == DiscoveryStatus.WAITING || status == DiscoveryStatus.DETECTED) return true;
        return !c.getDiscoveryCheckedAt().isAfter(now.minus(RECHECK_AFTER));
    }

    /** Checks one company, saves the result and pauses politely after a request. */
    private DiscoveryStatus checkAndSave(Company company) throws InterruptedException {
        Check check;
        try {
            check = check(company.getCareersUrl());
        } catch (RuntimeException e) {          // an address nothing expected: this company fails, the run goes on
            log.warn("Company discovery: {} could not be checked: {}", company.getName(), e.toString());
            check = new Check(DiscoveryStatus.FAILED, null, "The careers page could not be checked: "
                    + Text.cut(Text.firstNonBlank(e.getMessage(), e.getClass().getSimpleName()), MAX_PROBLEM), false);
        }
        save(company.getId(), check);
        if (check.wentOnline()) Http.pause(props.getPoliteDelayMs());
        return check.status();
    }

    // ------------------------------------------------------------------ "Check all now"

    /**
     * Checks every waiting company in the background, one after the other with the polite pause (the same rules as a
     * refresh's run). False, and nothing started, while a run is checking companies already or while the source is
     * switched off (isSwitchedOn tells which).
     */
    public boolean startCheckAll() {
        if (!isSwitchedOn()) {
            log.info("Company discovery: \"Check all now\" not started: {}", SWITCHED_OFF);
            return false;
        }
        if (!busy.compareAndSet(false, true)) return false;
        List<Long> queue = new ArrayList<>();
        for (Company c : dueCompanies()) queue.add(c.getId());
        CheckAllRun run = new CheckAllRun(queue.size(), clock.instant());
        checkAll = run;
        try {
            checkAllWorker.submit(() -> runCheckAll(run, queue));
        } catch (RejectedExecutionException e) {           // the app is shutting down
            run.finish(clock.instant());
            busy.set(false);
            return false;
        }
        log.info("Company discovery: \"Check all now\" started for {} companies", queue.size());
        return true;
    }

    /** Asks the running "Check all now" to stop after the company it is checking. False when none runs. */
    public boolean stopCheckAll() {
        CheckAllRun run = checkAll;
        if (run == null || !run.isRunning()) return false;
        run.requestStop();
        return true;
    }

    /** Where the running or the last "Check all now" stands; null before the first one. */
    public CheckAllProgress checkAllProgress() {
        CheckAllRun run = checkAll;
        return run == null ? null : run.snapshot();
    }

    /** "Check all now" itself, on its own thread: a refresh goes on meanwhile and reads what is found so far. */
    private void runCheckAll(CheckAllRun run, List<Long> queue) {
        try {
            for (Long id : queue) {
                if (run.isStopRequested() || Thread.currentThread().isInterrupted()) break;
                Optional<Company> fresh = companies.findById(id);
                // Switched off, deleted, or given a reader meanwhile: nothing left to find
                if (fresh.isEmpty() || !fresh.get().isEnabled() || !isDue(fresh.get(), clock.instant())) {
                    run.skip();
                    continue;
                }
                run.startCompany(fresh.get().getName());
                current = (run.done() + 1) + "/" + run.total + " " + fresh.get().getName();
                run.count(checkAndSave(fresh.get()));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.warn("Company discovery: \"Check all now\" stopped by an error: {}", e.toString());
        } finally {
            run.finish(clock.instant());
            current = "";
            busy.set(false);
            CheckAllProgress done = run.snapshot();
            log.info("Company discovery: \"Check all now\" {}: {} checked, {} job systems found, {} kept as links, {} failed, "
                    + "{} for next time, {} left", done.stopped() ? "stopped" : "finished", done.checked(), done.detected(),
                    done.linkOnly(), done.failed(), done.nextTime(), done.left());
        }
    }

    @PreDestroy
    void stopWorker() {
        CheckAllRun run = checkAll;
        if (run != null) run.requestStop();
        checkAllWorker.shutdownNow();
    }

    // ------------------------------------------------------------------ one company

    /** One company's check: its address first, then its robots.txt, then its careers page (the one request). */
    Check check(String careersUrl) throws InterruptedException {
        Optional<AtsDetector.Detected> inAddress = AtsDetector.detect(careersUrl);
        if (inAddress.isPresent()) return feedAllowed(found(inAddress.get(), IN_ADDRESS, false), careersUrl);
        if (isWorkday(careersUrl)) return new Check(DiscoveryStatus.LINK_ONLY, null, WORKDAY_WITHOUT_SITE, false);
        RobotsTxt.Verdict robots = RobotsTxt.shared().check(careersUrl);
        if (!robots.allowed()) return robotsSaysNo(robots);
        return readPage(careersUrl);
    }

    private Check readPage(String careersUrl) throws InterruptedException {
        Http.Page page;
        try {
            page = pages.read(careersUrl);
        } catch (Http.HttpStatusException e) {
            return httpProblem(e.status());
        } catch (IOException | IllegalArgumentException e) {
            String problem = Text.firstNonBlank(e.getMessage(), e.getClass().getSimpleName());
            return new Check(DiscoveryStatus.FAILED, null, "The careers page could not be read: " + Text.cut(problem, MAX_PROBLEM), true);
        }
        if (isBotCheck(page.body())) return new Check(DiscoveryStatus.LINK_ONLY, null, BOT_CHECK, true);
        Optional<AtsDetector.Detected> onPage = AtsDetector.detectPage(page.finalUrl(), page.body());
        if (onPage.isPresent()) return feedAllowed(found(onPage.get(), ON_PAGE, true), careersUrl);
        return new Check(DiscoveryStatus.LINK_ONLY, null, NO_SYSTEM, true);
    }

    /** A system the app reads gives the company its feed; one it only recognises (Darwinbox, iCIMS, ...) stays a link. */
    private static Check found(AtsDetector.Detected system, String where, boolean wentOnline) {
        if (AtsFeeds.supports(system.type())) {
            return new Check(DiscoveryStatus.DETECTED, system, "Found its " + system.type() + " job feed " + where
                    + ": every refresh reads its jobs", wentOnline);
        }
        return new Check(DiscoveryStatus.LINK_ONLY, system, "Found " + system.type() + " " + where + ", "
                + CompanyOnboarding.unreadableReason(system.type()) + ": kept as a careers link", wentOnline);
    }

    /**
     * A feed the refresh would read through the company's own site (AtsFeeds.ROBOTS_GUARDED) counts only when that
     * site's robots.txt allows the feed's addresses: otherwise the company would be "read" by every refresh and give
     * nothing. Workday is left to the refresh's Workday limiter (never requested here).
     */
    private static Check feedAllowed(Check found, String careersUrl) {
        if (found.status() != DiscoveryStatus.DETECTED) return found;
        String type = found.system().type();
        if (!AtsFeeds.robotsGuarded(type) || WORKDAY.equals(type)) return found;
        Company probe = new Company();
        probe.setAtsType(type);
        probe.setAtsParams(Json.write(found.system().params()));
        probe.setCareersUrl(careersUrl);
        RobotsTxt.Verdict robots = AtsFeeds.robotsCheck(probe);
        if (robots.allowed()) return new Check(found.status(), found.system(), found.note(), true);
        if (robots.note() != null) return new Check(DiscoveryStatus.WAITING, null, robots.note(), true);
        return new Check(DiscoveryStatus.LINK_ONLY, null, "Found its " + type + " job feed, but the robots.txt of "
                + robots.host() + " disallows " + robots.path() + ", where the feed is read: kept as a careers link", true);
    }

    /** robots.txt says no: because it could not be read at all (then only for now), or because it disallows the page. */
    private static Check robotsSaysNo(RobotsTxt.Verdict robots) {
        // RobotsTxt adds a note to a "no" only when the file could not be read (RFC 9309: assume "no" for now)
        if (robots.note() != null) return new Check(DiscoveryStatus.WAITING, null, robots.note(), true);
        return new Check(DiscoveryStatus.LINK_ONLY, null, "The robots.txt of " + robots.host() + " disallows "
                + robots.path() + ", so the app does not read the careers page: kept as a careers link", true);
    }

    private static Check httpProblem(int status) {
        if (status == HTTP_UNAUTHORIZED || status == HTTP_FORBIDDEN) {
            return new Check(DiscoveryStatus.LINK_ONLY, null, "The careers page refuses the app (HTTP " + status
                    + "), often a bot check such as Cloudflare's, which the app does not get around: kept as a careers link", true);
        }
        if (status == HTTP_TOO_MANY_REQUESTS) {
            return new Check(DiscoveryStatus.WAITING, null, "The site asked the app to slow down (HTTP 429): checked again next time", true);
        }
        if (status == HTTP_NOT_FOUND || status == HTTP_GONE) {
            return new Check(DiscoveryStatus.FAILED, null, "The careers page is gone (HTTP " + status + ")", true);
        }
        return new Check(DiscoveryStatus.FAILED, null, "The careers page answered HTTP " + status, true);
    }

    static boolean isBotCheck(String body) {
        if (body == null) return false;
        for (String marker : BOT_CHECK_MARKERS) {
            if (body.contains(marker)) return true;
        }
        return false;
    }

    static boolean isWorkday(String url) {
        String host = CompanyWorkbook.host(url);
        if (host == null) return false;
        for (String site : WORKDAY_SITES) {
            if (host.equals(site) || host.endsWith("." + site)) return true;
        }
        return false;
    }

    /** Saves a check on a fresh copy of the company: what the admin changed meanwhile (on / off, a feed) is kept. */
    private void save(Long companyId, Check check) {
        Optional<Company> fresh = companies.findById(companyId);
        if (fresh.isEmpty() || AtsFeeds.supports(fresh.get().getAtsType())) return;   // gone, or it got a reader meanwhile
        apply(fresh.get(), check);
        companies.save(fresh.get());
    }

    private void apply(Company c, Check check) {
        c.setDiscoveryStatus(check.status());
        c.setDiscoveryNote(Text.cut(check.note(), MAX_NOTE));
        c.setDiscoveryCheckedAt(clock.instant());
        if (AtsTypes.isGuess(c.getAtsType())) c.setAtsType(AtsTypes.UNKNOWN);     // the check replaces the guess
        if (check.system() == null) return;
        c.setAtsType(check.system().type());
        c.setAtsParams(Json.write(check.system().params()));
        if (check.status() == DiscoveryStatus.DETECTED) c.setLastError(null);   // an older "no job system found" is over
    }

    // ------------------------------------------------------------------ at start-up

    /**
     * Stores every company's job system in its one spelling (AtsTypes.normalise): a guess such as "successfactors?"
     * becomes "unknown", with the guess in its note, so the discovery looks for the real system. Runs at start-up
     * (onStartup), after the company files are loaded and before the import folder and the start-up refresh.
     *
     * @return how many companies changed
     */
    public int normaliseStoredTypes() {
        int changed = 0;
        for (Company c : companies.findAll()) {
            String stored = c.getAtsType();
            String clean = AtsTypes.normalise(stored);
            if (Objects.equals(stored, clean)) continue;
            String guess = AtsTypes.guessedSystem(stored);
            if (guess != null && Text.blank(c.getDiscoveryNote())) c.setDiscoveryNote(Text.cut(GUESS_NOTE.formatted(guess), MAX_NOTE));
            c.setAtsType(clean);
            companies.save(c);
            changed++;
        }
        if (changed > 0) log.info("Company discovery: the job system of {} companies written in its one spelling", changed);
        return changed;
    }

    /** At start-up: see normaliseStoredTypes. */
    @EventListener(ApplicationReadyEvent.class)
    @Order(STARTUP_ORDER)
    public void onStartup() {
        normaliseStoredTypes();
    }

    // ------------------------------------------------------------------ for the workbook import

    /**
     * The job system that shows in the careers address itself (jobs.lever.co/acme, acme.freshteam.com, ...), taken at
     * once and without any request. A company that already has a reader, or whose address shows none, stays as it is:
     * the next runs look at its careers page.
     *
     * @return true when the company got a reader
     */
    public boolean recogniseFromAddress(Company c) {
        if (AtsFeeds.supports(c.getAtsType()) || Text.blank(c.getCareersUrl())) return false;
        Optional<AtsDetector.Detected> inAddress = AtsDetector.detect(c.getCareersUrl());
        if (inAddress.isEmpty() || !AtsFeeds.supports(inAddress.get().type())) return false;
        apply(c, found(inAddress.get(), IN_ADDRESS, false));
        return true;
    }

    // ------------------------------------------------------------------ Admin → Companies

    public Progress progress() {
        Instant now = clock.instant();
        List<Company> all = companies.findAll();
        ProgressCounts counts = new ProgressCounts();
        for (Company c : all) counts.add(c, now);
        return new Progress(all.size(), counts.readByRefresh, counts.withoutCareersPage, counts.detected, counts.linkOnly,
                counts.failed, counts.waiting, perRun(), DiscoverySettings.MIN_PER_RUN, DiscoverySettings.MAX_PER_RUN,
                busy.get(), current, lastRun, recent(all), CompanyCoverage.of(all, now), checkAllProgress(),
                isSwitchedOn());
    }

    /** The RECENT_SHOWN companies checked last, the last one first. */
    private static List<RecentCheck> recent(List<Company> all) {
        List<Company> checked = new ArrayList<>();
        for (Company c : all) {
            if (c.getDiscoveryCheckedAt() != null) checked.add(c);
        }
        checked.sort(Comparator.comparing(Company::getDiscoveryCheckedAt).reversed());
        List<RecentCheck> out = new ArrayList<>();
        for (Company c : checked.subList(0, Math.min(RECENT_SHOWN, checked.size()))) {
            out.add(new RecentCheck(c.getId(), c.getName(), c.getCareersUrl(), c.getDiscoveryStatus(), c.getAtsType(),
                    c.getDiscoveryNote(), c.getDiscoveryCheckedAt()));
        }
        return out;
    }

    /** Counts what one run did. */
    private static final class Tally {
        private int checked;
        private int detected;
        private int linkOnly;
        private int failed;
        private int waiting;

        void count(DiscoveryStatus status) {
            checked++;
            switch (status) {
                case DETECTED -> detected++;
                case LINK_ONLY -> linkOnly++;
                case FAILED -> failed++;
                case WAITING -> waiting++;
            }
        }

        BatchResult result(Instant finishedAt) {
            return new BatchResult(checked, detected, linkOnly, failed, waiting, finishedAt);
        }
    }

    /**
     * One "Check all now": written by its own thread, read by the page's requests, so every method is synchronized.
     * skipped: companies that needed no check any more when their turn came (switched off, or given a reader).
     */
    private static final class CheckAllRun {
        private final int total;
        private final Instant startedAt;
        private final Tally tally = new Tally();
        private int skipped;
        private String company = "";
        private boolean running = true;
        private boolean stopRequested;
        private Instant finishedAt;

        CheckAllRun(int total, Instant startedAt) {
            this.total = total;
            this.startedAt = startedAt;
        }

        synchronized void startCompany(String name) {
            company = name;
        }

        synchronized void count(DiscoveryStatus status) {
            tally.count(status);
        }

        synchronized void skip() {
            skipped++;
        }

        synchronized int done() {
            return tally.checked + skipped;
        }

        synchronized boolean isRunning() {
            return running;
        }

        synchronized boolean isStopRequested() {
            return stopRequested;
        }

        synchronized void requestStop() {
            stopRequested = true;
        }

        synchronized void finish(Instant at) {
            running = false;
            company = "";
            finishedAt = at;
        }

        synchronized CheckAllProgress snapshot() {
            int left = total - tally.checked - skipped;
            return new CheckAllProgress(running, stopRequested, !running && left > 0, total, tally.checked,
                    tally.detected, tally.linkOnly, tally.failed, tally.waiting, left, company, startedAt, finishedAt);
        }
    }

    /** Counts the companies for Progress: each checked company is in one group only (waiting comes first). */
    private static final class ProgressCounts {
        private int readByRefresh;
        private int withoutCareersPage;
        private int detected;
        private int linkOnly;
        private int failed;
        private int waiting;

        void add(Company c, Instant now) {
            if (c.isEnabled() && AtsFeeds.supports(c.getAtsType())) readByRefresh++;
            if (Text.blank(c.getCareersUrl())) withoutCareersPage++;
            if (c.isEnabled() && isDue(c, now)) {
                waiting++;
            } else if (c.getDiscoveryStatus() == DiscoveryStatus.DETECTED) {
                detected++;
            } else if (c.getDiscoveryStatus() == DiscoveryStatus.LINK_ONLY) {
                linkOnly++;
            } else if (c.getDiscoveryStatus() == DiscoveryStatus.FAILED) {
                failed++;
            }
        }
    }
}
