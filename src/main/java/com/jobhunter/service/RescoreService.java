package com.jobhunter.service;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.userdata.JobMatchService;
import com.jobhunter.userdata.ProfileChangedEvent;

import jakarta.annotation.PreDestroy;

/**
 * Re-scores all jobs for one user after he changed his skills, experience range or job preferences (ProfileService
 * publishes ProfileChangedEvent). Runs in the background (one worker thread), so the Skills tab gets its answer at
 * once; the new scores appear a few seconds later.
 */
@Service
public class RescoreService {

    private static final Logger log = LoggerFactory.getLogger(RescoreService.class);

    private final JobRepository jobs;
    private final JobMatchService jobMatches;
    private final MatchService matcher;
    private final TransactionTemplate tx;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "rescore");
        t.setDaemon(true);
        return t;
    });
    /** Users whose re-score is queued: five quick skill edits queue one re-score, not five. */
    private final Set<Long> queued = ConcurrentHashMap.newKeySet();

    /** One batch of the walk through the catalogue. */
    private record Batch(int size, long lastId, int changed) {}

    public RescoreService(JobRepository jobs, JobMatchService jobMatches, MatchService matcher,
                          PlatformTransactionManager txManager) {
        this.jobs = jobs;
        this.jobMatches = jobMatches;
        this.matcher = matcher;
        this.tx = new TransactionTemplate(txManager);
    }

    /** Runs only after the change was committed, so the new rules are read from the database. */
    @TransactionalEventListener(fallbackExecution = true)
    public void onProfileChanged(ProfileChangedEvent event) {
        matcher.forgetUser(event.userId());
        rescoreInBackground(event.userId());
    }

    /** Queues a re-score of every job for the user and returns at once. False when one is already queued. */
    public boolean rescoreInBackground(Long userId) {
        if (userId == null || !queued.add(userId)) return false;
        worker.submit(() -> {
            queued.remove(userId);   // a change made while this runs queues another pass
            try {
                int changed = rescoreUser(userId);
                log.info("Re-scored the jobs of user {}: {} score(s) changed", userId, changed);
            } catch (RuntimeException e) {
                log.error("Re-scoring the jobs of user {} failed", userId, e);
            }
        });
        return true;
    }

    /**
     * Re-scores every job for one user now, batch by batch, each batch in its own short transaction. Newest jobs
     * first: they are the ones he looks at first, and every batch shows up in his list as soon as it is saved.
     */
    public int rescoreUser(Long userId) {
        int changed = 0;
        long beforeId = Long.MAX_VALUE;
        while (true) {
            Batch batch = rescoreBatch(userId, beforeId);
            if (batch.size() == 0) return changed;
            changed += batch.changed();
            beforeId = batch.lastId();
        }
    }

    /** The next batch of jobs (by id, below beforeId, newest first), scored for the user. */
    private Batch rescoreBatch(Long userId, long beforeId) {
        return tx.execute(status -> {
            List<Job> page = jobs.findTop500ByIdLessThanOrderByIdDesc(beforeId);
            if (page.isEmpty()) return new Batch(0, beforeId, 0);
            int changed = jobMatches.scoreForUser(userId, page);
            return new Batch(page.size(), page.get(page.size() - 1).getId(), changed);
        });
    }

    @PreDestroy
    public void stop() {
        worker.shutdownNow();
    }
}
