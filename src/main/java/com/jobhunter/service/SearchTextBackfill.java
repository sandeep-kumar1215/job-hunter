package com.jobhunter.service;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.model.Job;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Gives the jobs stored before Job.searchText existed their search text, once, in the background after the start
 * (about 18,000 jobs: well under a minute), a batch at a time, each batch in its own short transaction. New and
 * changed jobs get it when they are saved (Job.refreshSearchText).
 * <p>
 * Until it has finished (done), the search reads the descriptions themselves, as before: slower, but it finds the
 * same jobs (repo.JobPageQueryImpl). Safe to run again: it only looks at jobs without a search text.
 */
@Component
public class SearchTextBackfill {

    private static final Logger log = LoggerFactory.getLogger(SearchTextBackfill.class);

    /** Jobs read and written per transaction. */
    static final int BATCH_SIZE = 500;
    /** What a description without any word gets, so it is not picked up again at every start. */
    private static final String NO_WORDS = " ";

    /** True once every stored job has its search text: the search then reads Job.searchText. */
    private static volatile boolean done;

    @PersistenceContext
    private EntityManager em;

    private final TransactionTemplate tx;

    public SearchTextBackfill(PlatformTransactionManager transactions) {
        this.tx = new TransactionTemplate(transactions);
    }

    /** Whether the search may read Job.searchText (repo.JobPageQueryImpl). */
    public static boolean done() {
        return done;
    }

    /** Tests choose which way the search reads the descriptions. */
    public static void markDone(boolean isDone) {
        done = isDone;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void fillInTheBackground() {
        Thread worker = new Thread(this::fillAndReport, "search-text");
        worker.setDaemon(true);
        worker.start();
    }

    private void fillAndReport() {
        try {
            int filled = fillStoredJobs();
            done = true;
            if (filled > 0) log.info("Search: {} stored job(s) got their search text; searches now use it", filled);
        } catch (RuntimeException e) {
            log.warn("Search: filling the search text stopped ({}); searches read the descriptions meanwhile, the rest is"
                    + " done at the next start", e.getMessage());
        }
    }

    /** Fills every job that has a description and no search text yet, a batch at a time; returns how many. */
    public int fillStoredJobs() {
        int filled = 0;
        long after = 0;
        while (true) {
            final long from = after;
            List<Object[]> batch = tx.execute(status -> fillBatch(from));
            if (batch == null || batch.isEmpty()) return filled;
            filled += batch.size();
            after = (Long) batch.get(batch.size() - 1)[0];
        }
    }

    /** The next jobs without a search text after the given id: computes and writes theirs. */
    private List<Object[]> fillBatch(long afterId) {
        List<Object[]> batch = em.createQuery("select j.id, j.description from Job j where j.searchText is null"
                        + " and j.description is not null and j.id > :after order by j.id", Object[].class)
                .setParameter("after", afterId).setMaxResults(BATCH_SIZE).getResultList();
        for (Object[] row : batch) {
            String text = Job.searchTextOf((String) row[1]);
            em.createQuery("update Job j set j.searchText = :text where j.id = :id")
                    .setParameter("text", text == null ? NO_WORDS : text).setParameter("id", row[0]).executeUpdate();
        }
        return batch;
    }
}
