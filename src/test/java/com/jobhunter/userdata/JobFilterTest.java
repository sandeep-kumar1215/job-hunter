package com.jobhunter.userdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.junit.jupiter.api.Test;

/** How the Jobs page's filters are read (no database needed). */
class JobFilterTest {

    @Test
    void anyTimeIsStillARealDateBecausePostgresCannotTellTheTypeOfANullDate() {
        // Arrange + Act: "Any time" (0), no days at all, and "Last 7 days"
        JobFilter anyTime = JobFilter.of("ALL", 0, false, null, null, 0, null, null, "score");
        JobFilter noDays = JobFilter.of("ALL", 0, false, null, null, null, null, null, "score");
        JobFilter lastWeek = JobFilter.of("ALL", 0, false, null, null, 7, null, null, "score");

        // Assert: the query always gets a real date; the anyTime flag says whether it counts
        assertThat(anyTime.since()).isNotNull();
        assertThat(anyTime.anyTime()).isTrue();
        assertThat(noDays.since()).isNotNull();
        assertThat(noDays.anyTime()).isTrue();
        assertThat(lastWeek.anyTime()).isFalse();
        Instant weekAgo = Instant.now().minus(7, ChronoUnit.DAYS);
        assertThat(lastWeek.since()).isBetween(weekAgo.minus(1, ChronoUnit.MINUTES), weekAgo.plus(1, ChronoUnit.MINUTES));
    }

    @Test
    void theUsersOwnListsDropTheSkillScoreAndDateFiltersButKeepTheSearch() {
        // Arrange + Act: the page's default filters ("Match my skills", 40 points, last 7 days) and a search
        JobFilter saved = JobFilter.of("SAVED", 40, true, null, null, 7, "Java", null, "score");
        JobFilter interview = JobFilter.of("INTERVIEW", 40, true, null, null, 7, null, null, "score");
        JobFilter newJobs = JobFilter.of("NEW", 40, true, null, null, 7, null, null, "score");

        // Assert: Saved and the stages show everything the user put there; New is for finding jobs, so it filters
        assertThat(saved.relevantOnly()).isFalse();
        assertThat(saved.minScore()).isZero();
        assertThat(saved.anyTime()).isTrue();
        assertThat(saved.search()).extracting(SearchWords.Term::typed).containsExactly("java");
        assertThat(interview.relevantOnly()).isFalse();
        assertThat(interview.anyTime()).isTrue();
        assertThat(newJobs.relevantOnly()).isTrue();
        assertThat(newJobs.minScore()).isEqualTo(40);
        assertThat(newJobs.anyTime()).isFalse();
    }
}
