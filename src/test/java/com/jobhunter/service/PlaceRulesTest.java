package com.jobhunter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jobhunter.TestProps;
import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.source.RawJob;

/**
 * Jobs abroad: where a job is (MatchService: abroad, not abroad, or unknown), which jobs the shared catalogue keeps
 * (IngestService.worthStoring), and that a job abroad is never relevant although it is scored like any other.
 */
class PlaceRulesTest {

    private static final List<String> SEARCH_WORDS = List.of("java developer", "data analyst");

    private final MatchService matcher = new MatchService(TestProps.load());

    private static RawJob job(String title, String location, boolean remote) {
        return RawJob.of("greenhouse").company("Acme").title(title).location(location).description("Java")
                .url("https://boards.example.com/acme/jobs/" + Math.abs((title + location).hashCode())).remote(remote).build();
    }

    private Boolean overseas(String location, boolean remote) {
        return matcher.evaluate(job("Java Developer", location, remote)).overseas();
    }

    private boolean stored(String title, String location, boolean remote) {
        RawJob r = job(title, location, remote);
        return IngestService.worthStoring(r, matcher.evaluate(r), SEARCH_WORDS);
    }

    @Test
    void jobsInIndiaAndRemoteJobsOpenToIndiaAreNotAbroad() {
        assertThat(overseas("Bengaluru", false)).isFalse();
        assertThat(overseas("Remote - India", true)).isFalse();
        assertThat(overseas("Remote (worldwide)", true)).isFalse();
        assertThat(overseas("Bengaluru / London", false)).isFalse();      // one of its places is in India
    }

    @Test
    void jobsOutsideIndiaAreAbroadRemoteOrNot() {
        assertThat(overseas("Remote (US only)", true)).isTrue();
        assertThat(overseas("Berlin", false)).isTrue();
        assertThat(overseas("London (hybrid)", false)).isTrue();
        assertThat(overseas("San Francisco, CA", false)).isTrue();
    }

    @Test
    void anUnknownPlaceIsNeitherAbroadNorInIndia() {
        assertThat(overseas("", false)).isNull();
        assertThat(overseas("3 Locations", false)).isNull();
        assertThat(overseas("Remote", true)).isNull();
    }

    @Test
    void aJobAbroadIsNeverRelevantButIsScoredLikeTheSameJobInIndiaWithoutTheIndiaPoints() {
        // Act
        MatchService.Match berlin = matcher.evaluate(job("Java Developer", "Berlin", false));
        MatchService.Match pune = matcher.evaluate(job("Java Developer", "Pune", false));

        // Assert
        assertThat(pune.keep()).isTrue();
        assertThat(berlin.keep()).isFalse();
        assertThat(berlin.score()).isEqualTo(pune.score() - 10);
    }

    @Test
    void theCatalogueKeepsEveryJobInIndiaAsBefore() {
        assertThat(stored("Sales Executive", "Mumbai", false)).isTrue();
        assertThat(stored("Java Developer", "Remote - India", true)).isTrue();
        assertThat(stored("Accountant", "", false)).isTrue();
        assertThat(stored("Marketing Manager", "Remote (worldwide)", true)).isTrue();
    }

    @Test
    void abroadItKeepsRemoteJobsAndJobsWhoseTitleHasTheSearchWords() {
        // a remote job abroad, whatever its title (remote boards, a company's remote posts)
        assertThat(stored("Account Executive", "Remote (US only)", true)).isTrue();
        // an office job abroad: only with every word of one search word, in any order
        assertThat(stored("Senior Developer (Java)", "Berlin", false)).isTrue();
        assertThat(stored("Data Analyst II", "London (hybrid)", false)).isTrue();
        assertThat(stored("Java Engineer", "London (hybrid)", false)).isFalse();
        assertThat(stored("Sales Manager", "Berlin", false)).isFalse();
    }

    @Test
    void ingestStoresJobsAbroadWithTheirFlagAndLeavesTheOthersOut() {
        // Arrange: a catalogue that is empty, and the platform's search words
        JobRepository repo = mock(JobRepository.class);
        List<Job> saved = new ArrayList<>();
        when(repo.save(any(Job.class))).thenAnswer(call -> {
            saved.add(call.getArgument(0));
            return call.getArgument(0);
        });
        ProfileService profile = mock(ProfileService.class);
        when(profile.searchTerms()).thenReturn(SEARCH_WORDS);
        IngestService ingest = new IngestService(repo, matcher, null, null, profile);

        // Act
        IngestService.Result result = ingest.ingest(List.of(
                job("Java Developer", "Bengaluru", false),
                job("Java Developer", "Remote (US only)", true),
                job("Java Developer", "Berlin", false),
                job("Sales Manager", "Berlin", false),
                job("Java Developer", "", false)));

        // Assert
        assertThat(result.added()).isEqualTo(4);
        assertThat(saved).extracting(Job::getLocation).containsExactly("Bengaluru", "Remote (US only)", "Berlin", "");
        assertThat(saved).extracting(Job::getOverseas).containsExactly(false, true, true, null);
        assertThat(saved).extracting(Job::isRemote).containsExactly(false, true, false, false);
    }

    @Test
    void withoutSearchWordsOnlyRemoteJobsAbroadAreKept() {
        RawJob office = job("Java Developer", "Berlin", false);
        RawJob remote = job("Java Developer", "Remote (Europe)", true);

        assertThat(IngestService.worthStoring(office, matcher.evaluate(office), List.of())).isFalse();
        assertThat(IngestService.worthStoring(remote, matcher.evaluate(remote), List.of())).isTrue();
    }
}
