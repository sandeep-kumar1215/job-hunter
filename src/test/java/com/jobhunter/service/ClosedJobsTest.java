package com.jobhunter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import java.io.IOException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;

import com.jobhunter.TestProps;
import com.jobhunter.admin.AdminSettings;
import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.config.AppProperties;
import com.jobhunter.contacts.Contact;
import com.jobhunter.contacts.ContactRepository;
import com.jobhunter.model.ApplicationEvent;
import com.jobhunter.model.Company;
import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.repo.ApplicationEventRepository;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.repo.SourceRunRepository;
import com.jobhunter.search.SearchBacklogService;
import com.jobhunter.security.AppUser;
import com.jobhunter.source.JobSource;
import com.jobhunter.source.RawJob;
import com.jobhunter.source.ats.AtsFeeds;
import com.jobhunter.source.ats.CompanyFeedSource;
import com.jobhunter.source.ats.CompanyFeedSource.BoardRead;
import com.jobhunter.userdata.JobMatch;
import com.jobhunter.userdata.JobMatchRepository;
import com.jobhunter.userdata.UserJob;
import com.jobhunter.userdata.UserJobRepository;

/**
 * Closed jobs: a company board read whole closes the jobs it left out twice in a row (ClosedJobService rule 1), every
 * other job closes after 30 days unseen (rule 2), a closed job leaves the job list at once but stays in the lists of
 * whoever saved it, and the nightly clean-up deletes it 30 days later unless somebody keeps it. Those are the
 * defaults; the last tests change the admin's numbers (Admin → Settings → Closed jobs) and put the defaults back. The
 * company boards here are fakes (a mocked AtsFeeds behind the real CompanyFeedSource and RefreshService): no job site
 * is asked.
 */
class ClosedJobsTest extends AdminTestSupport {

    @Autowired JobRepository jobs;
    @Autowired IngestService ingest;
    @Autowired SourceRunRepository runs;
    @Autowired AppProperties props;
    @Autowired AdminSettings settings;
    @Autowired SearchBacklogService backlogService;
    @Autowired ClosedJobService closedJobs;
    @Autowired TaskScheduler scheduler;
    @Autowired MaintenanceService maintenance;
    @Autowired JobMatchRepository matches;
    @Autowired UserJobRepository userJobs;
    @Autowired ContactRepository contacts;
    @Autowired ApplicationEventRepository events;
    @Autowired JdbcTemplate jdbc;

    /** One company's careers board, read by the real CompanyFeedSource and RefreshService; the test sets the answer. */
    private final class Board {
        private final CompanyFeedSource source;
        private final RefreshService refresh;
        private volatile List<RawJob> answer = List.of();
        private volatile boolean failing;

        Board(String company, String system) throws Exception {
            Company c = new Company();
            c.setName(company);
            c.setAtsType(system);
            c.setEnabled(true);
            CompanyRepository companies = mock(CompanyRepository.class);
            when(companies.findByEnabledTrueOrderByNameAsc()).thenReturn(List.of(c));
            AtsFeeds feeds = mock(AtsFeeds.class);
            when(feeds.fetch(any(Company.class), any(), any())).thenAnswer(call -> {
                if (failing) throw new IOException("HTTP 503 Service Unavailable");
                return answer;
            });
            AppProperties quiet = TestProps.load();
            quiet.setPoliteDelayMs(0);
            source = new CompanyFeedSource(companies, jobs, feeds, quiet);
            refresh = new RefreshService(List.of(source), ingest, runs, props, settings, backlogService, closedJobs, scheduler);
        }

        void answers(RawJob... jobsOnTheBoard) {
            answer = List.of(jobsOnTheBoard);
        }

        /** "Refresh" of this one source, as the admin starts it on the Sources tab. */
        void isRead() {
            assertThat(refresh.start(Set.of(source.name()))).isTrue();
            await().atMost(Duration.ofSeconds(20)).until(() -> !refresh.running());
        }
    }

    /** The tests share one Spring context: the next test starts with the default closed-job rules again. */
    @AfterEach
    void theDefaultClosedJobNumbersAgain() {
        settings.changeClosedJobs(new AdminSettings.ClosedJobsChange(ClosedJobService.DEFAULT_MISSING_READS,
                ClosedJobService.DEFAULT_NOT_SEEN_DAYS, MaintenanceService.DELETE_CLOSED_AFTER_DAYS));
    }

    private static String unique(String name) {
        return name + System.nanoTime();
    }

    private static RawJob boardJob(String system, String company, String title) {
        return RawJob.of(system).detail(company).company(company).title(title).location("Pune, India")
                .url("https://boards.example.com/" + company + "/jobs/" + System.nanoTime()).description("Java, Spring Boot")
                .build();
    }

    private Job stored(RawJob posting) {
        return jobs.findFirstByUrl(posting.url()).orElseThrow();
    }

    private Job stored(Job job) {
        return jobs.findById(job.getId()).orElseThrow();
    }

    /** A job saved straight into the catalogue, last seen at the given time. */
    private Job savedJob(String source, String title, Instant lastSeen) {
        Job j = new Job();
        long n = System.nanoTime();
        j.setDedupeKey("closed-jobs-test|" + title + "|" + n);
        j.setSource(source);
        j.setCompany("Closedco");
        j.setTitle(title);
        j.setLocation("Pune, India");
        j.setUrl("https://boards.example.com/closedco/jobs/" + n);
        j.setFirstSeen(Instant.now());
        j.setLastSeen(lastSeen);
        return jobs.save(j);
    }

    private Job closedJob(String title, Instant closedAt) {
        Job j = savedJob("greenhouse", title, closedAt);
        j.close(closedAt, ClosedJobService.NOT_SEEN);
        return jobs.save(j);
    }

    /** A user's own row for a job, to be filled in by the test (saved, hidden, stage, notes) and then saved. */
    private static UserJob stateOf(AppUser user, Job job) {
        return new UserJob(user.getId(), job.getId());
    }

    // ------------------------------------------------------------------ rule 1: boards read whole

    @Test
    void aJobLeftOutOfTwoCompleteReadsInARowIsClosedAndOpenAgainWhenListedAgain() throws Exception {
        // Arrange: a board with three jobs, read once
        String company = unique("Boardco");
        RawJob java = boardJob("greenhouse", company, "Java Developer");
        RawJob backend = boardJob("greenhouse", company, "Backend Engineer");
        RawJob salesforce = boardJob("greenhouse", company, "Salesforce Developer");
        Board board = new Board(company, "greenhouse");
        board.answers(java, backend, salesforce);
        board.isRead();

        // Act 1: the next read leaves one out: it may be closed
        board.answers(java, backend);
        board.isRead();
        assertThat(stored(salesforce).isStale()).isTrue();
        assertThat(stored(salesforce).isClosed()).isFalse();

        // Act 2: the read after that leaves it out too: closed
        board.isRead();
        assertThat(stored(salesforce).isClosed()).isTrue();
        assertThat(stored(salesforce).getClosedReason()).isEqualTo(ClosedJobService.OFF_THE_BOARD);
        assertThat(stored(java).isClosed()).isFalse();
        assertThat(stored(java).isStale()).isFalse();

        // Act 3: the board lists it again: open again
        board.answers(java, backend, salesforce);
        board.isRead();
        assertThat(stored(salesforce).isClosed()).isFalse();
        assertThat(stored(salesforce).isStale()).isFalse();
    }

    @Test
    void anEmptyReadOrOneThatLeavesOutMostOfABigBoardChangesNothing() throws Exception {
        // Arrange: a board with 10 open jobs
        String company = unique("Bigco");
        List<RawJob> ten = new ArrayList<>();
        for (int i = 0; i < 10; i++) ten.add(boardJob("greenhouse", company, "Java Developer " + i));
        Board board = new Board(company, "greenhouse");
        board.answers(ten.toArray(new RawJob[0]));
        board.isRead();

        // Act: an empty answer, then one with only 1 of the 10 (9 left out is more than 80 %)
        board.answers();
        board.isRead();
        board.answers(ten.get(0));
        board.isRead();

        // Assert
        for (RawJob posting : ten) assertThat(stored(posting).getMissingSince()).as(posting.title()).isNull();
    }

    @Test
    void aBoardReadBySearchWordNeverProvesThatAJobIsGone() throws Exception {
        // Arrange: a Workday company (searched with a few words, so a refresh sees only some of its jobs)
        String company = unique("Searchco");
        RawJob first = boardJob("workday", company, "Java Developer");
        RawJob second = boardJob("workday", company, "Spring Boot Developer");
        Board board = new Board(company, "workday");
        board.answers(first, second);
        board.isRead();

        // Act: two reads without the second job
        board.answers(first);
        board.isRead();
        board.isRead();

        // Assert: it waits for the 30-day rule
        assertThat(stored(second).getMissingSince()).isNull();
        assertThat(stored(second).isClosed()).isFalse();
    }

    @Test
    void aPassInWhichNoCompanyAnsweredIsAnErrorAndReadsNoBoardWhole() throws Exception {
        Board board = new Board(unique("Downco"), "greenhouse");
        board.failing = true;

        assertThatThrownBy(board.source::fetch).isInstanceOf(IOException.class)
                .hasMessageContaining("None of the 1 companies answered").hasMessageContaining("HTTP 503");
        assertThat(board.source.completeReads()).isEmpty();
    }

    @Test
    void aReadIsBelievedUnlessItIsEmptyOrLeavesOutMoreThan80PercentOfABoardOfTenOrMore() {
        BoardRead someJobs = new BoardRead("greenhouse", "Acme", 5);

        assertThat(ClosedJobService.isBelievable(new BoardRead("greenhouse", "Acme", 0), 3, 1)).isFalse();
        assertThat(ClosedJobService.isBelievable(someJobs, 9, 8)).isTrue();      // a small board may lose most jobs
        assertThat(ClosedJobService.isBelievable(someJobs, 10, 8)).isTrue();     // 80 % exactly
        assertThat(ClosedJobService.isBelievable(someJobs, 10, 9)).isFalse();    // more than 80 %
    }

    @Test
    void aCopyInAnAlertMailDoesNotReopenAJobItsBoardClosed() {
        // Arrange: a company-board job its board closed
        Job closed = savedJob("greenhouse", "Java Developer " + System.nanoTime(), Instant.now());
        closed.close(Instant.now(), ClosedJobService.OFF_THE_BOARD);
        jobs.save(closed);
        RawJob copy = RawJob.of("email:linkedin").detail("LinkedIn").company(closed.getCompany()).title(closed.getTitle())
                .location(closed.getLocation()).url(closed.getUrl()).build();

        // Act
        ingest.ingest(List.of(copy));

        // Assert
        assertThat(stored(closed).isClosed()).isTrue();
    }

    // ------------------------------------------------------------------ rule 2: not seen for 30 days

    @Test
    void aJobNotSeenFor30DaysIsClosedAfterARefreshOfAllSourcesButNotOfOneSource() {
        // Arrange
        Job old = savedJob("workday", "Old Developer", Instant.now().minus(Duration.ofDays(31)));
        Job recent = savedJob("email:linkedin", "Recent Developer", Instant.now().minus(Duration.ofDays(29)));
        Job application = savedJob(ApplicationTracker.CREATED_SOURCE, "Application at Closedco",
                Instant.now().minus(Duration.ofDays(40)));
        JobSource quiet = new JobSource() {
            @Override public String name() { return "quiet-source"; }
            @Override public String description() { return "test source that finds nothing"; }
            @Override public List<RawJob> fetch() { return List.of(); }
        };
        RefreshService refresh = new RefreshService(List.of(quiet), ingest, runs, props, settings, backlogService,
                closedJobs, scheduler);
        try {
            // Act 1: one source by hand: the other sources were not read, so nothing closes
            refresh.start(Set.of("quiet-source"));
            await().atMost(Duration.ofSeconds(20)).until(() -> !refresh.running());
            assertThat(stored(old).isClosed()).isFalse();

            // Act 2: all sources
            refresh.start(null);
            await().atMost(Duration.ofSeconds(20)).until(() -> !refresh.running());

            // Assert
            assertThat(stored(old).isClosed()).isTrue();
            assertThat(stored(old).getClosedReason()).isEqualTo(ClosedJobService.NOT_SEEN);
            assertThat(stored(recent).isClosed()).isFalse();
            assertThat(stored(application).isClosed()).isFalse();      // not a posting
        } finally {
            refresh.stop();
        }
    }

    // ------------------------------------------------------------------ the lists and the clean-up

    @Test
    void aClosedJobLeavesTheJobListAtOnceButStaysInTheListOfWhoeverSavedIt() throws Exception {
        // Arrange: a job Asha saved, then closed
        AppUser asha = visitor("closed-asha");
        String word = unique("tapir");
        Job job = savedJob("greenhouse", word + " developer", Instant.now());
        UserJob saved = stateOf(asha, job);
        saved.setSaved(true);
        userJobs.save(saved);
        job.close(Instant.now(), ClosedJobService.NOT_SEEN);
        jobs.save(job);

        // Act + Assert
        mvc.perform(get("/api/jobs").param("q", word).param("status", "ACTIVE").param("mode", "all").param("days", "0")
                        .with(as(asha)))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/jobs").param("q", word).param("status", "SAVED").param("mode", "all").param("days", "0")
                        .with(as(asha)))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].closed").value(true));
    }

    @Test
    void aJobClosedForOver30DaysIsDeletedWithItsRowsUnlessSomebodyKeepsIt() {
        // Arrange
        AppUser asha = visitor("closed-asha");
        Instant longAgo = Instant.now().minus(Duration.ofDays(MaintenanceService.DELETE_CLOSED_AFTER_DAYS + 1));
        Job nobodys = closedJob("Hidden and scored", longAgo);
        matches.save(new JobMatch(asha.getId(), nobodys.getId()));
        UserJob hiddenState = stateOf(asha, nobodys);
        hiddenState.setHidden(true);
        userJobs.save(hiddenState);
        Job saved = closedJob("Saved", longAgo);
        UserJob savedState = stateOf(asha, saved);
        savedState.setSaved(true);
        userJobs.save(savedState);
        Job applied = closedJob("Applied", longAgo);
        UserJob appliedState = stateOf(asha, applied);
        appliedState.setStatus(JobStatus.APPLIED);
        userJobs.save(appliedState);
        Job noted = closedJob("Noted", longAgo);
        UserJob notedState = stateOf(asha, noted);
        notedState.setNotes("Called the recruiter");
        userJobs.save(notedState);
        Job withContact = closedJob("With a contact", longAgo);
        contacts.save(contactFor(asha, withContact));
        Job inTimeline = closedJob("In the timeline", longAgo);
        events.save(eventFor(asha, inTimeline));
        Job recentlyClosed = closedJob("Closed 10 days ago", Instant.now().minus(Duration.ofDays(10)));

        // Act
        maintenance.run();

        // Assert: the job nobody keeps is gone, with every user's score and status rows
        assertThat(jobs.findById(nobodys.getId())).isEmpty();
        assertThat(matches.findByUserIdAndJobId(asha.getId(), nobodys.getId())).isEmpty();
        assertThat(userJobs.findByUserIdAndJobId(asha.getId(), nobodys.getId())).isEmpty();
        for (Job kept : List.of(saved, applied, noted, withContact, inTimeline, recentlyClosed)) {
            assertThat(jobs.findById(kept.getId())).as(kept.getTitle()).isPresent();
            assertThat(stored(kept).isClosed()).as(kept.getTitle()).isTrue();
        }
    }

    // ------------------------------------------------------------------ the admin's numbers (Settings → Closed jobs)

    @Test
    void aJobMarkedMayBeClosedBeforeReadsWereCountedClosesAtTheNextReadWithoutItAsBefore() throws Exception {
        // Arrange: a board read once; then one of its jobs gets "May be closed" as an older version stored it
        // (missingSince without the count of reads)
        String company = unique("Oldco");
        RawJob java = boardJob("greenhouse", company, "Java Developer");
        RawJob backend = boardJob("greenhouse", company, "Backend Engineer");
        Board board = new Board(company, "greenhouse");
        board.answers(java, backend);
        board.isRead();
        jdbc.update("update job set missing_since = ?, missing_reads = null where id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofHours(4))), stored(backend).getId());
        assertThat(stored(backend).isStale()).isTrue();
        assertThat(stored(backend).missedReads()).isEqualTo(1);

        // Act: the next read leaves it out again
        board.answers(java);
        board.isRead();

        // Assert: the second read in a row without it, so closed (the default)
        assertThat(stored(backend).isClosed()).isTrue();
        assertThat(stored(java).isClosed()).isFalse();
    }

    @Test
    void withOneMissedReadAJobLeftOutOfACompleteReadIsClosedAtOnce() throws Exception {
        // Arrange: the admin chose 1, and a board with two jobs was read once
        settings.changeClosedJobs(new AdminSettings.ClosedJobsChange(1, null, null));
        String company = unique("Quickco");
        RawJob java = boardJob("greenhouse", company, "Java Developer");
        RawJob backend = boardJob("greenhouse", company, "Backend Engineer");
        Board board = new Board(company, "greenhouse");
        board.answers(java, backend);
        board.isRead();

        // Act: the next read leaves one out
        board.answers(java);
        board.isRead();

        // Assert: closed at once, without a "May be closed" read first
        assertThat(stored(backend).isClosed()).isTrue();
        assertThat(stored(backend).getClosedReason()).isEqualTo(ClosedJobService.OFF_THE_BOARD);
        assertThat(stored(java).isClosed()).isFalse();
    }

    @Test
    void withThreeMissedReadsAJobClosesOnlyAfterThreeReadsInARowWithoutIt() throws Exception {
        // Arrange: the admin chose 3; a board with two jobs, read once
        settings.changeClosedJobs(new AdminSettings.ClosedJobsChange(3, null, null));
        String company = unique("Patientco");
        RawJob java = boardJob("greenhouse", company, "Java Developer");
        RawJob backend = boardJob("greenhouse", company, "Backend Engineer");
        Board board = new Board(company, "greenhouse");
        board.answers(java, backend);
        board.isRead();

        // Act 1: one read without it, then one with it again: the count starts over
        board.answers(java);
        board.isRead();
        board.answers(java, backend);
        board.isRead();
        assertThat(stored(backend).missedReads()).isZero();

        // Act 2: two reads in a row without it: still only "May be closed"
        board.answers(java);
        board.isRead();
        board.isRead();
        assertThat(stored(backend).missedReads()).isEqualTo(2);
        assertThat(stored(backend).isStale()).isTrue();
        assertThat(stored(backend).isClosed()).isFalse();

        // Act 3: the third read in a row without it closes it
        board.isRead();
        assertThat(stored(backend).isClosed()).isTrue();
        assertThat(stored(java).isClosed()).isFalse();
    }

    @Test
    void withSevenDaysAJobNotSeenForEightDaysIsClosedAndOneSeenSixDaysAgoIsNot() {
        // Arrange
        settings.changeClosedJobs(new AdminSettings.ClosedJobsChange(null, 7, null));
        Job eightDays = savedJob("workday", "Eight Days Developer", Instant.now().minus(Duration.ofDays(8)));
        Job sixDays = savedJob("email:linkedin", "Six Days Developer", Instant.now().minus(Duration.ofDays(6)));

        // Act: what a refresh of all sources runs after its reads
        closedJobs.closeJobsNoLongerSeen();

        // Assert: the reason names the admin's number of days
        assertThat(stored(eightDays).isClosed()).isTrue();
        assertThat(stored(eightDays).getClosedReason()).isEqualTo("not seen for 7 days");
        assertThat(stored(sixDays).isClosed()).isFalse();
    }

    @Test
    void withNeverDeleteTheCleanUpKeepsAJobClosedLongAgoThatNobodyKeeps() {
        // Arrange
        settings.changeClosedJobs(new AdminSettings.ClosedJobsChange(null, null, AdminSettings.NEVER_DELETE));
        Job closedLongAgo = closedJob("Closed over a year ago", Instant.now().minus(Duration.ofDays(400)));

        // Act
        maintenance.run();

        // Assert
        assertThat(jobs.findById(closedLongAgo.getId())).isPresent();
        assertThat(stored(closedLongAgo).isClosed()).isTrue();
    }

    @Test
    void withSevenDaysAClosedJobIsDeletedAWeekAfterItClosedButAJobSomebodyKeepsStays() {
        // Arrange
        settings.changeClosedJobs(new AdminSettings.ClosedJobsChange(null, null, 7));
        AppUser asha = visitor("closed-asha");
        Instant eightDaysAgo = Instant.now().minus(Duration.ofDays(8));
        Job nobodys = closedJob("Closed 8 days ago", eightDaysAgo);
        Job recentlyClosed = closedJob("Closed 6 days ago", Instant.now().minus(Duration.ofDays(6)));
        Job saved = closedJob("Saved", eightDaysAgo);
        UserJob savedState = stateOf(asha, saved);
        savedState.setSaved(true);
        userJobs.save(savedState);
        Job applied = closedJob("Applied", eightDaysAgo);
        UserJob appliedState = stateOf(asha, applied);
        appliedState.setStatus(JobStatus.APPLIED);
        userJobs.save(appliedState);
        Job noted = closedJob("Noted", eightDaysAgo);
        UserJob notedState = stateOf(asha, noted);
        notedState.setNotes("Interview on Monday");
        userJobs.save(notedState);
        Job withContact = closedJob("With a contact", eightDaysAgo);
        contacts.save(contactFor(asha, withContact));
        Job inTimeline = closedJob("In the timeline", eightDaysAgo);
        events.save(eventFor(asha, inTimeline));

        // Act
        maintenance.run();

        // Assert
        assertThat(jobs.findById(nobodys.getId())).isEmpty();
        for (Job kept : List.of(recentlyClosed, saved, applied, noted, withContact, inTimeline)) {
            assertThat(jobs.findById(kept.getId())).as(kept.getTitle()).isPresent();
            assertThat(stored(kept).isClosed()).as(kept.getTitle()).isTrue();
        }
    }

    private static Contact contactFor(AppUser owner, Job job) {
        Contact c = new Contact();
        c.setOwnerUserId(owner.getId());
        c.setJobId(job.getId());
        c.setName("Priya Sharma");
        c.setStatus(Contact.TO_CONTACT);
        c.setSource(Contact.SOURCE_MANUAL);
        c.setCreatedAt(Instant.now());
        c.setUpdatedAt(Instant.now());
        return c;
    }

    private static ApplicationEvent eventFor(AppUser user, Job job) {
        ApplicationEvent e = new ApplicationEvent();
        e.setUserId(user.getId());
        e.setJobId(job.getId());
        e.setKind(ApplicationEvent.Kind.APPLIED);
        e.setOrigin("manual");
        return e;
    }
}
