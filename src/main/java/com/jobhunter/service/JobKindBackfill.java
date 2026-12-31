package com.jobhunter.service;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.model.ProfileSetting;
import com.jobhunter.model.ProfileSetting.JobType;
import com.jobhunter.repo.JobKindRepository;
import com.jobhunter.repo.JobPlace;
import com.jobhunter.repo.JobText;
import com.jobhunter.repo.ProfileSettingRepository;

import jakarta.annotation.PreDestroy;

/**
 * Gives the stored jobs their kind (JobKind: region, years asked, type), which new jobs get when they are stored
 * (IngestService):
 * <ul>
 *   <li>at every start, the jobs that have none yet (all of them, the first time: the real catalogue has about
 *       12,000), a batch at a time, each batch in its own short transaction. Safe to run again: a job that has its
 *       kind is never read twice, and a start that stops half-way goes on where it stopped next time;</li>
 *   <li>the regions of the jobs abroad again when the admin changed the regions (Admin → Settings → Regions), in the
 *       background, and then the matches of the users who want a region (RescoreService). A setting notes which
 *       regions the stored jobs were worked out with, so a start after a change (or a new default) does it too.</li>
 * </ul>
 * Every run writes its counts to the log.
 */
@Service
public class JobKindBackfill {

    private static final Logger log = LoggerFactory.getLogger(JobKindBackfill.class);

    /** Jobs read and written per transaction. */
    static final int BATCH_SIZE = 500;
    /** The AppSetting that notes the regions the stored jobs' regions were worked out with (Regions.fingerprint). */
    static final String REGIONS_USED = "jobs.kind.regions-used";

    /**
     * What one run did.
     *
     * @param classified  jobs that got their kind
     * @param internships of them, internships
     * @param entryLevel  of them, other jobs asking for at most a year (JobKind.ENTRY_LEVEL_MAX_YEARS)
     * @param byRegion    of them, how many are in each region abroad, by key
     */
    public record Counts(int classified, int internships, int entryLevel, Map<String, Integer> byRegion) {}

    private final JobKindRepository kinds;
    private final SettingsStore settings;
    private final ProfileSettingRepository profiles;
    private final RescoreService rescore;
    private final TransactionTemplate tx;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "job-regions");
        t.setDaemon(true);
        return t;
    });

    public JobKindBackfill(JobKindRepository kinds, SettingsStore settings, ProfileSettingRepository profiles,
                           RescoreService rescore, PlatformTransactionManager txManager) {
        this.kinds = kinds;
        this.settings = settings;
        this.profiles = profiles;
        this.rescore = rescore;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * At start-up, after the admin's regions and cities are read (admin/RegionSettingsService runs first). A problem
     * never stops the start: the jobs left are done at the next start, and new jobs get their kind anyway.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Order(Ordered.LOWEST_PRECEDENCE)
    public void onStartup() {
        try {
            Counts counts = classifyStoredJobs();
            if (counts.classified() > 0) {
                log.info("Job kinds: {} stored job(s) classified: {} internship(s), {} entry-level, by region {}",
                        counts.classified(), counts.internships(), counts.entryLevel(), counts.byRegion());
            }
            if (!Regions.fingerprint().equals(settings.get(REGIONS_USED).orElse(""))) updateRegions();
        } catch (RuntimeException e) {
            log.error("Job kinds: classifying the stored jobs stopped; the rest is done at the next start", e);
        }
    }

    // ------------------------------------------------------------------ the jobs without a kind

    /** Gives every stored job without a kind its kind, a batch at a time. */
    public Counts classifyStoredJobs() {
        Tally tally = new Tally();
        long afterId = 0;
        while (true) {
            long from = afterId;
            Long last = tx.execute(status -> classifyBatch(from, tally));
            if (last == null) return tally.counts();
            afterId = last;
        }
    }

    /** One batch: the next jobs without a kind after afterId. Returns the last id, or null when there are none. */
    private Long classifyBatch(long afterId, Tally tally) {
        List<JobText> batch = kinds.withoutKindAfter(afterId, PageRequest.of(0, BATCH_SIZE));
        if (batch.isEmpty()) return null;
        for (JobText job : batch) {
            JobKind kind = kindOf(job);
            kinds.saveKind(job.id(), kind.region(), kind.expMinYears(), kind.expMaxYears(), kind.jobType());
            tally.add(kind);
        }
        return batch.get(batch.size() - 1).id();
    }

    /** The job's kind; a text no rule can read counts as a full-time job (so it is not read again at every start). */
    private static JobKind kindOf(JobText job) {
        try {
            return JobKind.of(job.title(), job.description(), job.location(), job.overseas(), job.expMin(), job.expMax());
        } catch (RuntimeException e) {
            log.warn("Job kinds: job {} could not be read ({}); counted as full-time", job.id(), e.toString());
            return new JobKind(null, null, null, JobType.FULL_TIME);
        }
    }

    // ------------------------------------------------------------------ the regions of the jobs abroad

    /**
     * After the admin changed the regions: the stored jobs abroad get their region again, then the users who want a
     * region are scored again (whether a job abroad is one of their matches depends on its region). In the
     * background: the admin's Save answers at once.
     */
    public void regionsChanged() {
        worker.submit(() -> {
            try {
                updateRegions();
                for (ProfileSetting ps : profiles.findAll()) {
                    if (!ps.wantedRegionList().isEmpty()) rescore.rescoreInBackground(ps.getUserId());
                }
            } catch (RuntimeException e) {
                log.error("Job kinds: updating the regions of the stored jobs failed", e);
            }
        });
    }

    /** Works out the region of every stored job abroad again; returns how many moved to another region (or none). */
    public int updateRegions() {
        String used = Regions.fingerprint();
        int moved = 0;
        long afterId = 0;
        while (true) {
            long from = afterId;
            Batch batch = tx.execute(status -> regionBatch(from));
            if (batch == null) break;
            moved += batch.moved();
            afterId = batch.lastId();
        }
        settings.set(REGIONS_USED, used);
        log.info("Job kinds: regions {} applied to the jobs abroad; {} job(s) changed region", Regions.keys(), moved);
        return moved;
    }

    private record Batch(long lastId, int moved) {}

    private Batch regionBatch(long afterId) {
        List<JobPlace> batch = kinds.abroadAfter(afterId, PageRequest.of(0, BATCH_SIZE));
        if (batch.isEmpty()) return null;
        int moved = 0;
        for (JobPlace job : batch) {
            String region = Regions.regionOf(job.location(), true);
            if (!Objects.equals(region, job.region())) {
                kinds.saveRegion(job.id(), region);
                moved++;
            }
        }
        return new Batch(batch.get(batch.size() - 1).id(), moved);
    }

    @PreDestroy
    public void stop() {
        worker.shutdownNow();
    }

    /** Counts what a run classified. */
    private static final class Tally {
        private int classified;
        private int internships;
        private int entryLevel;
        private final Map<String, Integer> byRegion = new TreeMap<>();

        void add(JobKind kind) {
            classified++;
            if (kind.jobType() == JobType.INTERNSHIP) internships++;
            else if (kind.forBeginners()) entryLevel++;
            if (kind.region() != null) byRegion.merge(kind.region(), 1, Integer::sum);
        }

        Counts counts() {
            return new Counts(classified, internships, entryLevel, Collections.unmodifiableMap(new TreeMap<>(byRegion)));
        }
    }
}
