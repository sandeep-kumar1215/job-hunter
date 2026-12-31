package com.jobhunter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.Job;
import com.jobhunter.model.ProfileSetting.JobType;
import com.jobhunter.repo.JobKindRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.userdata.JobMatchRepository;

/**
 * The jobs stored before job kinds existed get theirs (JobKindBackfill): at start-up, a batch at a time, only the
 * ones without a kind, so a second run changes nothing; it writes only the kind columns. After the admin changed the
 * regions, the jobs abroad get their region again.
 */
class JobKindBackfillTest extends AdminTestSupport {

    private static final AtomicInteger NEXT = new AtomicInteger();

    @Autowired JobKindBackfill backfill;
    @Autowired JobRepository jobs;
    @Autowired JobKindRepository kinds;
    @Autowired SettingsStore settings;
    @Autowired JobMatchRepository matches;
    @Autowired PlatformTransactionManager txManager;
    /** The jobs this test made: removed afterwards, so the tests that count jobs in the shared database never see them. */
    private final List<Long> made = new ArrayList<>();

    @AfterEach
    void defaultRegionsAgainAndNoJobsLeft() {
        Regions.use(null);
        backfill.updateRegions();
        if (made.isEmpty()) return;
        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            matches.deleteForJobs(made);
            jobs.deleteAllByIdInBatch(made);
        });
        made.clear();
    }

    /** A job as an older version stored it: no region, no years in the new columns, no type. */
    private Job oldJob(String title, String location, Boolean overseas, String description, Integer expMin, Integer expMax) {
        Job j = new Job();
        String key = "backfill-" + NEXT.incrementAndGet() + "-" + System.nanoTime();
        j.setDedupeKey(key);
        j.setSource("greenhouse");
        j.setTitle(title);
        j.setCompany("Acme");
        j.setLocation(location);
        j.setOverseas(overseas);
        j.setDescription(description);
        j.setExpMin(expMin);
        j.setExpMax(expMax);
        j.setUrl("https://boards.example.com/jobs/" + key);
        j.setFirstSeen(Instant.now().minus(3, ChronoUnit.DAYS));
        j.setLastSeen(Instant.now().minus(1, ChronoUnit.DAYS));
        Job saved = jobs.save(j);
        made.add(saved.getId());
        return saved;
    }

    private Job reload(Job j) {
        return jobs.findById(j.getId()).orElseThrow();
    }

    @Test
    void everyOldJobGetsItsKindOnceAndNothingElseChanges() {
        // Arrange: four jobs stored by an older version; one of them closed
        Job tokyoIntern = oldJob("Software Engineering Intern", "Tokyo, Japan", true, "Summer internship", null, null);
        Job berlinSenior = oldJob("Senior Backend Engineer", "Berlin, Germany (Hybrid)", true, "Go and Kafka", null, null);
        Job puneJava = oldJob("Java Developer", "Pune", false, "Java, Spring Boot. 2-4 years of experience.", 2, 4);
        Job usContract = oldJob("Contract Java Developer", "Remote US", true, "6 month contract", null, null);
        Instant closedAt = Instant.now().minus(2, ChronoUnit.DAYS);
        usContract.close(closedAt, ClosedJobService.NOT_SEEN);
        jobs.save(usContract);

        // Act
        JobKindBackfill.Counts first = backfill.classifyStoredJobs();
        JobKindBackfill.Counts second = backfill.classifyStoredJobs();

        // Assert
        assertThat(first.classified()).isGreaterThanOrEqualTo(4);
        assertThat(first.internships()).isGreaterThanOrEqualTo(1);
        assertThat(first.byRegion()).containsKeys("japan", "europe", "usa");
        assertThat(second.classified()).isZero();                   // safe to run again: nothing left to do
        assertThat(kinds.countWithoutKind()).isZero();

        Job intern = reload(tokyoIntern);
        assertThat(intern.getRegion()).isEqualTo("japan");
        assertThat(intern.getJobType()).isEqualTo(JobType.INTERNSHIP);
        assertThat(intern.getExpMinYears()).isZero();
        assertThat(intern.getExpMaxYears()).isZero();
        Job senior = reload(berlinSenior);
        assertThat(senior.getRegion()).isEqualTo("europe");
        assertThat(senior.getExpMinYears()).isEqualTo(4);
        assertThat(senior.getExpMaxYears()).isNull();
        Job java = reload(puneJava);
        assertThat(java.getRegion()).isNull();
        assertThat(java.getJobType()).isEqualTo(JobType.FULL_TIME);
        assertThat(java.getExpMinYears()).isEqualTo(2);
        assertThat(java.getExpMaxYears()).isEqualTo(4);
        Job contract = reload(usContract);
        assertThat(contract.getRegion()).isEqualTo("usa");
        assertThat(contract.getJobType()).isEqualTo(JobType.CONTRACT);
        // only the kind columns were written: the closed job stays closed, its dates stay
        assertThat(contract.isClosed()).isTrue();
        assertThat(contract.getClosedReason()).isEqualTo(ClosedJobService.NOT_SEEN);
        assertThat(contract.getLastSeen()).isCloseTo(usContract.getLastSeen(), within(1, ChronoUnit.MILLIS));
        assertThat(contract.getTitle()).isEqualTo("Contract Java Developer");
    }

    @Test
    void afterTheAdminChangedTheRegionsTheJobsAbroadAreSortedIntoTheNewOnes() {
        // Arrange: classified with the default regions
        Job singapore = oldJob("Data Engineer", "Singapore", true, "", null, null);
        Job berlin = oldJob("Data Engineer", "Berlin, Germany", true, "", null, null);
        Job pune = oldJob("Data Engineer", "Pune", false, "", null, null);
        backfill.classifyStoredJobs();
        assertThat(reload(singapore).getRegion()).isNull();
        assertThat(reload(berlin).getRegion()).isEqualTo("europe");

        // Act: the admin's regions are now Asia Pacific and Japan
        Regions.use(Regions.parse("Asia Pacific = Singapore, Sydney\nJapan = Tokyo"));
        int moved = backfill.updateRegions();

        // Assert
        assertThat(moved).isGreaterThanOrEqualTo(2);
        assertThat(reload(singapore).getRegion()).isEqualTo("asia-pacific");
        assertThat(reload(berlin).getRegion()).isNull();
        assertThat(reload(pune).getRegion()).isNull();
    }

    @Test
    void aStartUpClassifiesWhatIsLeftAndNotesTheRegionsItUsed() {
        Job left = oldJob("Graduate Analyst", "Dubai", true, "", null, null);

        backfill.onStartup();

        Job classified = reload(left);
        assertThat(classified.getRegion()).isEqualTo("middle-east");
        assertThat(classified.getExpMinYears()).isZero();
        assertThat(classified.getExpMaxYears()).isEqualTo(1);
        assertThat(kinds.countWithoutKind()).isZero();
        assertThat(settings.get(JobKindBackfill.REGIONS_USED)).contains(Regions.fingerprint());
    }
}
