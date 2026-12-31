package com.jobhunter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.jobhunter.TestProps;
import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.source.RawJob;

/**
 * Seeing a stored job again must not lose what the first, fuller sighting knew (its place, its description).
 * Every user's score is computed from the stored job, so what is stored decides the score.
 */
class IngestRescoreTest {

    private static final String URL = "https://jobs.example.com/externaljobs/JobDetail/Java-Developer/12345";
    private static final String DESCRIPTION = "Java, Spring Boot, microservices, REST API and SQL. 2-4 years of experience.";
    private static final String PUNE = "Pune, Maharashtra, India";

    private final MatchService matcher = new MatchService(TestProps.load());

    private static RawJob sighting(String location) {
        return RawJob.of("avature").detail("Example").title("Java Developer").company("Example Systems")
                .location(location).url(URL).description(DESCRIPTION).build();
    }

    /** The job as the first sighting (with the job page's place) stored it. */
    private static Job stored(String location) {
        Job j = new Job();
        j.setSource("avature");
        j.setUrl(URL);
        j.setTitle("Java Developer");
        j.setCompany("Example Systems");
        j.setLocation(location);
        j.setDescription(DESCRIPTION);
        return j;
    }

    private Job seeAgain(Job job, String listLocation) {
        JobRepository repo = mock(JobRepository.class);
        when(repo.findFirstByUrl(anyString())).thenReturn(Optional.of(job));
        when(repo.findByDedupeKey(anyString())).thenReturn(Optional.of(job));
        new IngestService(repo, matcher).ingest(List.of(sighting(listLocation)));
        return job;
    }

    private int scoreOf(Job job) {
        return matcher.evaluate(MatchService.asRawJob(job, false)).score();
    }

    @Test
    void aFeedsHtmlDescriptionIsStoredWithItsLinesAndScoresLikeTheOneLineText() {
        // Arrange: a new job whose feed sends HTML
        String html = "<p>Java developer</p><ul><li>Spring Boot, microservices</li><li>REST API and SQL</li></ul>"
                + "<p>2-4 years of experience.</p>";
        RawJob raw = RawJob.of("greenhouse").detail("Example").title("Java Developer").company("Example Systems")
                .location(PUNE).url(URL).description(html).build();
        JobRepository repo = mock(JobRepository.class);
        when(repo.findFirstByUrl(anyString())).thenReturn(Optional.empty());
        when(repo.findByDedupeKey(anyString())).thenReturn(Optional.empty());
        List<Job> saved = new java.util.ArrayList<>();
        when(repo.save(any(Job.class))).thenAnswer(a -> {
            saved.add(a.getArgument(0));
            return a.getArgument(0);
        });

        // Act
        new IngestService(repo, matcher).ingest(List.of(raw));

        // Assert: the job page gets its lines; the score is the one of the same words on one line
        assertThat(saved).hasSize(1);
        assertThat(saved.get(0).getDescription()).isEqualTo(
                "Java developer\n\n• Spring Boot, microservices\n• REST API and SQL\n\n2-4 years of experience.");
        Job oneLine = stored(PUNE);
        oneLine.setDescription(com.jobhunter.util.Text.strip(html));
        assertThat(scoreOf(saved.get(0))).isEqualTo(scoreOf(oneLine));
    }

    @Test
    void aListWithoutAPlaceKeepsTheStoredPlaceForTheScore() {
        int score = scoreOf(stored(PUNE));
        assertThat(matcher.evaluate(sighting(PUNE)).keep()).isTrue();

        for (String listPlace : new String[] {"", "3 Locations", "Multiple locations"}) {
            Job again = seeAgain(stored(PUNE), listPlace);
            assertThat(again.getLocation()).as("place kept after \"%s\"", listPlace).isEqualTo(PUNE);
            assertThat(scoreOf(again)).as("scored from the stored place after \"%s\"", listPlace).isEqualTo(score);
        }
    }

    @Test
    void aRealNewPlaceStillCounts() {
        // (a place outside India is not stored at all, so use one that is allowed but scores differently)
        int pune = matcher.evaluate(sighting(PUNE)).score();
        int remote = matcher.evaluate(sighting("Remote - Anywhere")).score();
        assertThat(remote).as("the two places must score differently for this test to mean anything").isNotEqualTo(pune);

        Job again = seeAgain(stored(PUNE), "Remote - Anywhere");

        assertThat(again.getLocation()).isEqualTo("Remote - Anywhere");
        assertThat(scoreOf(again)).isEqualTo(remote);
    }
}
