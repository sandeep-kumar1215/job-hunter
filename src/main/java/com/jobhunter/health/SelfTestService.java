package com.jobhunter.health;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.jobhunter.health.HealthChecks.Check;
import com.jobhunter.service.FullRefreshFinished;
import com.jobhunter.util.Json;
import com.jobhunter.util.Text;

/**
 * The daily self-test: "working is a must, a student must never miss an opportunity because the app silently
 * stopped working". It runs the checks of HealthChecks after every full refresh, once a day at a fixed time (07:00,
 * so the admin sees the result in the morning even when no refresh ran) and when the admin presses "Run self-test
 * now" (Admin → Overview → Health). It only reads the database: no request ever goes to a job site.
 * Each result is stored (HealthRun, the last KEEP_RUNS of them) and every check that is not PASS writes one WARN line
 * to the log, so a problem is visible to the admin before job seekers notice it.
 */
@Service
public class SelfTestService {

    private static final Logger log = LoggerFactory.getLogger(SelfTestService.class);

    /** How many results are kept: two weeks of daily runs (the refreshes add more, the oldest go first). */
    static final int KEEP_RUNS = 14;
    /** The daily run: every day at 07:00 on this computer's clock (second minute hour day month weekday). */
    static final String DAILY_CRON = "0 0 7 * * *";
    /** The longest error text kept in a failed check's sentence. */
    private static final int MAX_ERROR_LENGTH = 300;

    /** Why a self-test ran, as the Health card says it. */
    public enum Trigger {
        AFTER_REFRESH("after a refresh"), DAILY("daily check"), BY_ADMIN("run by you");

        private final String text;

        Trigger(String text) {
            this.text = text;
        }

        public String text() {
            return text;
        }
    }

    /** One stored run in the history list of the card: when, why, and the overall verdict. */
    public record PastRun(Instant ranAt, String trigger, HealthStatus overall) {}

    /** GET /api/admin/health: the newest result (null before the first run) and the stored runs, newest first. */
    public record HealthView(HealthReport latest, List<PastRun> history) {}

    private final HealthChecks checks;
    private final HealthRunRepository stored;

    public SelfTestService(HealthChecks checks, HealthRunRepository stored) {
        this.checks = checks;
        this.stored = stored;
    }

    @Scheduled(cron = DAILY_CRON)
    public void dailyRun() {
        runSafely(Trigger.DAILY);
    }

    /** RefreshService announces the end of every full refresh (on its own thread, so the refresh waits a moment). */
    @EventListener
    public void afterFullRefresh(FullRefreshFinished event) {
        runSafely(Trigger.AFTER_REFRESH);
    }

    /** The admin's "Run self-test now". */
    public HealthReport runNow() {
        return run(Trigger.BY_ADMIN);
    }

    /**
     * Runs every check, stores the result and logs the problems. One at a time (synchronized): a refresh and the
     * admin's button may come together, and their results must not mix.
     */
    public synchronized HealthReport run(Trigger trigger) {
        Instant started = Instant.now();
        List<HealthCheck> results = runChecks(started);
        HealthStatus overall = HealthStatus.PASS;
        for (HealthCheck check : results) overall = overall.worst(check.status());
        HealthReport report = new HealthReport(started, trigger.text(), overall,
                Instant.now().toEpochMilli() - started.toEpochMilli(), results);
        logProblems(report);
        store(report);
        return report;
    }

    public HealthView view() {
        List<HealthRun> runs = stored.findAllByOrderByRanAtDescIdDesc();
        List<PastRun> history = new ArrayList<>();
        for (HealthRun run : runs) history.add(new PastRun(run.getRanAt(), run.getTrigger(), run.getOverall()));
        HealthReport latest = runs.isEmpty() ? null : reportOf(runs.get(0)).orElse(null);
        return new HealthView(latest, history);
    }

    private List<HealthCheck> runChecks(Instant now) {
        List<HealthCheck> results = new ArrayList<>();
        results.add(safely(Check.SEARCHES, checks::sampleSearches));
        results.add(safely(Check.REGIONS, checks::regions));
        results.add(safely(Check.ENTRY_LEVEL, checks::internshipsAndFreshers));
        results.add(safely(Check.SOURCES, () -> checks.sources(now)));
        results.add(safely(Check.READERS, checks::readersDroppedToZero));
        results.add(safely(Check.REFRESH, () -> checks.lastFullRefresh(now)));
        results.add(safely(Check.DATABASE, checks::database));
        return results;
    }

    /** A check that cannot run at all (e.g. the database is down) is a failure, never a crash of the self-test. */
    private static HealthCheck safely(Check which, Supplier<HealthCheck> check) {
        try {
            return check.get();
        } catch (RuntimeException e) {
            return which.result(HealthStatus.FAIL, "The check could not run: "
                    + Text.cut(e.getClass().getSimpleName() + ": " + e.getMessage(), MAX_ERROR_LENGTH), Map.of());
        }
    }

    /** One WARN line per check that is not PASS, e.g. "Self-test FAIL · Sample searches find open jobs: ...". */
    private static void logProblems(HealthReport report) {
        for (HealthCheck check : report.checks()) {
            if (check.status() == HealthStatus.PASS) continue;
            log.warn("Self-test {} · {}: {}", check.status(), check.title(), check.message());
        }
        if (report.overall() == HealthStatus.PASS) log.info("Self-test ({}): every check passed", report.trigger());
    }

    /** Saves the result and removes the oldest beyond KEEP_RUNS. A database that cannot save is only logged. */
    private void store(HealthReport report) {
        try {
            String json = Json.write(report);
            if (json.length() > HealthRun.MAX_REPORT_LENGTH) {
                log.warn("Self-test result too long to store ({} characters)", json.length());
                return;
            }
            stored.save(new HealthRun(report.ranAt(), report.trigger(), report.overall(), json));
            List<HealthRun> runs = stored.findAllByOrderByRanAtDescIdDesc();
            if (runs.size() > KEEP_RUNS) stored.deleteAll(runs.subList(KEEP_RUNS, runs.size()));
        } catch (RuntimeException e) {
            log.warn("Could not store the self-test result: {}", e.toString());
        }
    }

    private static Optional<HealthReport> reportOf(HealthRun run) {
        try {
            return Optional.of(Json.MAPPER.readValue(run.getReport(), HealthReport.class));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** Runs without ever throwing: the refresh thread and the scheduler must go on whatever happens here. */
    private void runSafely(Trigger trigger) {
        try {
            run(trigger);
        } catch (RuntimeException e) {
            log.warn("The self-test ({}) could not run: {}", trigger.text(), e.toString());
        }
    }
}
