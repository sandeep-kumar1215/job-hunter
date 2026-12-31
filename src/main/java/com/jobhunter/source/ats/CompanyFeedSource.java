package com.jobhunter.source.ats;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.jobhunter.config.AppProperties;
import com.jobhunter.model.Company;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.source.JobSource;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.RobotsTxt;
import com.jobhunter.util.Text;

/**
 * Reads the official careers feed of every enabled company that has a supported job system. A refresh also notes
 * which companies' boards it read whole (completeReads), so that ClosedJobService can close the jobs a board no
 * longer lists. A pass in which no company answered at all is an error (usually: no internet), not an empty answer.
 */
@Component
public class CompanyFeedSource implements JobSource {

    private static final Logger log = LoggerFactory.getLogger(CompanyFeedSource.class);

    /**
     * Job systems whose reader gets a company's whole board in one answer, without search words and without a cap, so
     * a job missing from a successful read is really gone from the board. Not here: the systems read by search word
     * (AtsFeeds.searchCapable: Workday, Oracle, Phenom, ...; a refresh only searches a few words, so absence proves
     * nothing), SmartRecruiters (a refresh lists India postings, at most 100), Teamtailor (at most two RSS pages,
     * and a failed second page keeps the first) and Radancy (at most three child sitemaps, and only the cities your
     * place rules allow).
     */
    public static final Set<String> WHOLE_BOARD_SYSTEMS = Set.of("greenhouse", "lever", "ashby", "workable", "recruitee",
            "breezy", "bamboohr", "keka", "zohorecruit", "freshteam", "personio", "jazzhr", "pinpoint");

    /**
     * One company's careers board that a refresh read whole and without an error.
     *
     * @param system  the job system, which is also the source name of its jobs ("greenhouse")
     * @param company the company's name, which is the source detail of its jobs
     * @param jobs    how many jobs the answer had (an empty answer proves nothing, see ClosedJobService)
     */
    public record BoardRead(String system, String company, int jobs) {}

    private final CompanyRepository companies;
    private final JobRepository jobs;
    private final AtsFeeds feeds;
    private final AppProperties props;
    private volatile String progress = "";
    /** The whole boards the latest refresh (fetch) read; replaced by the next one. */
    private volatile List<BoardRead> completeReads = List.of();

    public CompanyFeedSource(CompanyRepository companies, JobRepository jobs, AtsFeeds feeds, AppProperties props) {
        this.companies = companies;
        this.jobs = jobs;
        this.feeds = feeds;
        this.props = props;
    }

    @Override
    public String name() {
        return "company-feeds";
    }

    @Override
    public String description() {
        return "Official careers feeds of the companies from your Excel research (Greenhouse, Lever, Ashby, Workday, "
                + "SmartRecruiters, Oracle, Eightfold, Amazon, Phenom, Taleo, Zoho Recruit, Radancy, Avature, ...)";
    }

    @Override
    public boolean configured() {
        return companies.findByEnabledTrueOrderByNameAsc().stream().anyMatch(c -> AtsFeeds.supports(c.getAtsType()));
    }

    @Override
    public String setupHint() {
        return "No company with a supported job feed yet (data/companies-seed.json / companies-feeds.json).";
    }

    public String progress() {
        return progress;
    }

    /** The company boards the latest refresh read whole and without an error (empty while one runs or after an error). */
    public List<BoardRead> completeReads() {
        return completeReads;
    }

    /** Companies read at the same time. Each is a different site, and each site still gets one request at a time. */
    private static final int PARALLEL = 4;

    @Override
    public List<RawJob> fetch() throws IOException, InterruptedException {
        completeReads = List.of();
        List<Company> list = companies.findByEnabledTrueOrderByNameAsc().stream()
                .filter(c -> AtsFeeds.supports(c.getAtsType()))
                .toList();
        Pass pass = run(list, null);
        completeReads = List.copyOf(pass.wholeBoards);
        return new ArrayList<>(pass.jobs);
    }

    @Override
    public boolean searchable() {
        return true;
    }

    /** Explore: only the companies whose job system takes a search word (Workday, Oracle, Phenom, Taleo, ...). */
    @Override
    public List<RawJob> search(List<String> terms) throws IOException, InterruptedException {
        List<Company> list = companies.findByEnabledTrueOrderByNameAsc().stream()
                .filter(c -> AtsFeeds.searchCapable(c.getAtsType()))
                .toList();
        return new ArrayList<>(run(list, terms).jobs);
    }

    /** What one pass over the companies collected. They are read 4 at a time, so the lists are synchronized. */
    private static final class Pass {
        final List<RawJob> jobs = Collections.synchronizedList(new ArrayList<>());
        final List<BoardRead> wholeBoards = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger answered = new AtomicInteger();
        /** The error of one company that did not answer, for the message when none answered. */
        volatile String exampleError;
    }

    /**
     * Reads every company of the list. Throws when there were companies to read and not one of them answered: the
     * refresh then records an error (and "Find jobs" counts this source as failed) instead of "nothing found".
     */
    private Pass run(List<Company> list, List<String> terms) throws IOException, InterruptedException {
        Pass pass = new Pass();
        AtomicInteger done = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(PARALLEL);
        try {
            for (Company c : list) {
                pool.submit(() -> {
                    readOne(c, pass, terms);
                    progress = done.incrementAndGet() + "/" + list.size() + " " + c.getName();
                });
            }
        } finally {
            pool.shutdown();
        }
        // Every request has its own time limit, so the pass always ends; this is only a safety net
        if (!pool.awaitTermination(60, TimeUnit.MINUTES)) pool.shutdownNow();
        progress = "";
        if (!list.isEmpty() && pass.answered.get() == 0) {
            throw new IOException("None of the " + list.size() + " companies answered, e.g. " + pass.exampleError);
        }
        return pass;
    }

    private void readOne(Company c, Pass pass, List<String> terms) {
        Integer count = null;
        String error = null;
        String note = null;
        boolean incomplete = false;
        try {
            // Endpoints that are not a documented public API are read only where the host's robots.txt allows them;
            // a disallowed company stays as it is (a careers link) and says why
            RobotsTxt.Verdict robots = AtsFeeds.robotsCheck(c);
            if (!robots.allowed()) {
                error = robots.message();
                log.info("{}: {}", c.getName(), error);
            } else {
                note = robots.note();           // robots.txt answered 401 / 403: read, and the company says so
                List<RawJob> found = feeds.fetch(c, url -> jobs.findFirstByUrl(Text.cut(url, 2000)).isPresent(), terms);
                pass.jobs.addAll(found);
                pass.answered.incrementAndGet();
                // A refresh (no search words) of a whole-board system has read the company's complete board
                if (terms == null && WHOLE_BOARD_SYSTEMS.contains(c.getAtsType())) {
                    pass.wholeBoards.add(new BoardRead(c.getAtsType(), c.getName(), found.size()));
                }
                count = found.size();
            }
        } catch (Http.HttpStatusException e) {
            error = e.status() == 429 ? "Site asked us to slow down (HTTP 429); will retry next refresh" : e.getMessage();
        } catch (IllegalStateException e) {
            incomplete = "feed parameters missing".equals(e.getMessage());
            error = incomplete ? "Feed settings incomplete: kept as a careers link" : e.getMessage();
        } catch (Exception e) {
            error = Text.cut(e.getClass().getSimpleName() + ": " + e.getMessage(), 500);
            log.debug("Feed failed for {}: {}", c.getName(), e.toString());
        }
        if (count == null && pass.exampleError == null) pass.exampleError = c.getName() + ": " + error;
        if (note != null) error = error == null ? note : error + " (" + note + ")";
        // Update a fresh copy: an on/off change you made during the refresh must not be overwritten
        try {
            Integer n = count;
            String err = error;
            boolean inc = incomplete;
            companies.findById(c.getId()).ifPresent(fresh -> {
                fresh.setLastFetched(Instant.now());
                if (n != null) fresh.recordReadCount(n);    // keeps the count before a change (health.SelfTestService)
                fresh.setLastError(err == null ? null : Text.cut(err, 500));
                if (inc && fresh.getAtsType() != null && !fresh.getAtsType().endsWith("?")) fresh.setAtsType(fresh.getAtsType() + "?");
                companies.save(fresh);
            });
        } catch (RuntimeException e) {
            log.warn("Could not save the status of {}: {}", c.getName(), e.toString());
        }
        Http.pause(props.getPoliteDelayMs());
    }
}
