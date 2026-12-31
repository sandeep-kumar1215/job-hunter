package com.jobhunter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jobhunter.TestProps;
import com.jobhunter.model.Job;
import com.jobhunter.model.ProfileSetting.JobType;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.source.RawJob;

/**
 * Which jobs abroad the shared catalogue keeps (IngestService.worthStoring) now that the admin's regions exist:
 * everything kept before, a job found by a search somebody asked for (the backlog) when its title has that search, and
 * in a region (Europe, USA, Middle East, Japan) also every internship and entry-level job, because students are the
 * main users. Stored jobs get their kind; a job that is stored already is never refused, so
 * a board that still lists it can never make it look closed (ClosedJobService reads the listed ids).
 */
class StoringJobsAbroadTest {

    private static final List<String> SEARCH_WORDS = List.of("java developer", "data analyst");

    private final MatchService matcher = new MatchService(TestProps.load());

    private static RawJob job(String title, String location) {
        return RawJob.of("greenhouse").company("Acme").title(title).location(location).description("")
                .url("https://boards.example.com/acme/jobs/" + Math.abs((title + location).hashCode())).build();
    }

    private boolean stored(String title, String location) {
        RawJob r = job(title, location);
        return IngestService.worthStoring(r, matcher.evaluate(r), SEARCH_WORDS);
    }

    /** An ingest over an empty catalogue that collects what it saves. */
    private record Catalogue(IngestService ingest, JobRepository repo, List<Job> saved) {}

    private Catalogue emptyCatalogue() {
        JobRepository repo = mock(JobRepository.class);
        List<Job> saved = new ArrayList<>();
        when(repo.save(any(Job.class))).thenAnswer(call -> {
            Job j = call.getArgument(0);
            if (j.getId() == null) j.setId((long) saved.size() + 1);
            saved.add(j);
            return j;
        });
        ProfileService profile = mock(ProfileService.class);
        when(profile.searchTerms()).thenReturn(SEARCH_WORDS);
        return new Catalogue(new IngestService(repo, matcher, null, null, profile), repo, saved);
    }

    @Test
    void inARegionInternshipsAndEntryLevelJobsAreKeptWhateverTheirTitle() {
        assertThat(stored("Software Engineering Intern", "Tokyo, Japan")).isTrue();
        assertThat(stored("Marketing Intern", "Doha, Qatar")).isTrue();
        assertThat(stored("Graduate Analyst", "Dubai, United Arab Emirates")).isTrue();
        assertThat(stored("Software Engineer, New Grad", "San Francisco, CA")).isTrue();
        assertThat(stored("Werkstudent Software Development", "Berlin, Germany")).isTrue();
    }

    @Test
    void otherJobsAbroadAreKeptOnlyAsBefore() {
        // as before: remote, or the title has every word of a search word
        assertThat(stored("Senior Java Developer", "Berlin")).isTrue();
        RawJob remote = RawJob.of("remotive").company("Acme").title("Account Executive").location("Remote (US only)")
                .url("https://boards.example.com/acme/jobs/9").remote(true).build();
        assertThat(IngestService.worthStoring(remote, matcher.evaluate(remote), SEARCH_WORDS)).isTrue();
        // a senior or unknown-level office job in a region with nobody's search words: left out, as before
        assertThat(stored("Senior Backend Engineer", "Berlin, Germany (Hybrid)")).isFalse();
        assertThat(stored("Sales Manager", "London, UK")).isFalse();
        // an internship abroad outside every region: left out, as before
        assertThat(stored("Software Engineering Intern", "Toronto, Canada")).isFalse();
    }

    @Test
    void aJobAbroadFoundByASearchSomebodyAskedForIsKeptWhenItsTitleHasThatSearch() {
        // the search backlog (or Find jobs) searched "python developer": no platform search word names Python
        RawJob found = RawJob.of("adzuna").company("Acme").title("Senior Python Developer").location("Berlin, Germany")
                .url("https://boards.example.com/acme/jobs/31").term("python developer").build();
        RawJob otherTitle = RawJob.of("adzuna").company("Acme").title("Sales Manager").location("Berlin, Germany")
                .url("https://boards.example.com/acme/jobs/32").term("python developer").build();
        RawJob noSearch = job("Senior Python Developer", "Berlin, Germany");

        assertThat(IngestService.worthStoring(found, matcher.evaluate(found), SEARCH_WORDS)).isTrue();
        assertThat(IngestService.worthStoring(otherTitle, matcher.evaluate(otherTitle), SEARCH_WORDS)).isFalse();
        assertThat(IngestService.worthStoring(noSearch, matcher.evaluate(noSearch), SEARCH_WORDS)).isFalse();
    }

    @Test
    void everyJobInIndiaIsStillKept() {
        assertThat(stored("Senior Backend Engineer", "Pune")).isTrue();
        assertThat(stored("Accountant", "")).isTrue();
        assertThat(stored("Sales Executive", "Mumbai")).isTrue();
    }

    @Test
    void aStoredJobGetsItsKind() {
        // Arrange
        Catalogue c = emptyCatalogue();

        // Act
        IngestService.Result result = c.ingest().ingest(List.of(job("Software Engineering Intern - Tokyo", "Tokyo, Japan"),
                job("SDE-1 (0-2 years)", "Bengaluru, India"), job("Java Developer", "Berlin, Germany")));

        // Assert
        assertThat(result.added()).isEqualTo(3);
        assertThat(c.saved()).extracting(Job::getRegion).containsExactly("japan", null, "europe");
        assertThat(c.saved()).extracting(Job::getJobType).containsExactly(JobType.INTERNSHIP, JobType.FULL_TIME, JobType.FULL_TIME);
        assertThat(c.saved()).extracting(Job::getExpMinYears).containsExactly(0, 0, null);
        assertThat(c.saved()).extracting(Job::getExpMaxYears).containsExactly(0, 2, null);
    }

    @Test
    void aJobTheRulesLeaveOutNowIsNeverRefusedWhenItIsStoredAlready() {
        // Arrange: a senior job in Berlin, stored when it still had a search word, and its board lists it again
        Catalogue c = emptyCatalogue();
        RawJob seenAgain = job("Senior Backend Engineer", "Berlin, Germany");
        Job stored = new Job();
        stored.setId(42L);
        stored.setSource("greenhouse");
        stored.setTitle("Senior Backend Engineer");
        stored.setLocation("Berlin, Germany");
        stored.setUrl(seenAgain.url());
        stored.setDescription("");
        stored.setOverseas(true);
        Instant longAgo = Instant.now().minus(10, ChronoUnit.DAYS);
        stored.setLastSeen(longAgo);
        stored.markMissing(longAgo);                      // one complete read had left it out
        when(c.repo().findByUrlIn(anyCollection())).thenReturn(List.of(stored));

        // Act
        IngestService.Result result = c.ingest().ingest(List.of(seenAgain));

        // Assert: listed (so ClosedJobService does not count it missing), seen now, no longer "may be closed"
        assertThat(result.added()).isZero();
        assertThat(result.listedJobIds()).containsExactly(42L);
        assertThat(stored.getLastSeen()).isAfter(longAgo);
        assertThat(stored.isStale()).isFalse();
        assertThat(stored.getJobType()).isEqualTo(JobType.FULL_TIME);    // and it got its kind on the way
        assertThat(stored.getRegion()).isEqualTo("europe");
    }

    @Test
    void jobsTheRulesKeepNeedNoExtraLookUp() {
        Catalogue c = emptyCatalogue();

        c.ingest().ingest(List.of(job("Java Developer", "Bengaluru"), job("Software Engineering Intern", "Tokyo, Japan")));

        verify(c.repo(), never()).findByUrlIn(anyCollection());
    }

    @Test
    void inTheRegionsWhoseEveryJobIsKeptAJobOfAnyTitleIsKeptElsewhereNot() {
        // Middle East and Japan by default: few jobs reach Job Hunter from there, so none of theirs is left out
        assertThat(stored("Backend Engineer", "Tokyo, Japan")).isTrue();
        assertThat(stored("Senior Data Scientist", "Japan")).isTrue();
        assertThat(stored("Product Manager", "Dubai, United Arab Emirates")).isTrue();
        assertThat(stored("Senior Backend Engineer", "Berlin, Germany")).isFalse();     // Europe: as before
        try {
            Regions.useKeepEveryJob(java.util.Set.of("europe"));
            assertThat(stored("Senior Backend Engineer", "Berlin, Germany")).isTrue();
            assertThat(stored("Backend Engineer", "Tokyo, Japan")).isFalse();
        } finally {
            Regions.useKeepEveryJob(null);
        }
    }
}
