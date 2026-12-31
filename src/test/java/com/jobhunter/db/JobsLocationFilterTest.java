package com.jobhunter.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.userdata.JobFilter;
import com.jobhunter.userdata.JobRow;
import com.jobhunter.userdata.UserJob;
import com.jobhunter.userdata.UserJobRepository;

/**
 * The Location filter of the Jobs page (JobFilter.withLocation in repo.JobPageQueryImpl): a city is found by any of
 * its names, Delhi NCR by its towns, the user's own lists apply it too, and a "%" or "_" in it is a plain character.
 */
class JobsLocationFilterTest extends AdminTestSupport {

    @Autowired JobRepository jobs;
    @Autowired UserJobRepository userJobs;

    /** One test's jobs, one per place: every title holds the test's own word, so a search for it finds only these. */
    private record Catalogue(AppUser user, String word, Job bangalore, Job bengaluru, Job noida, Job gurgaon, Job pune,
                             Job percent) {}

    private Catalogue catalogue() {
        AppUser user = visitor(DbTestData.uniqueWord("loc"));
        String word = DbTestData.uniqueWord("ibex");
        Job bangalore = at(word, "Bangalore, Karnataka", 0);
        Job bengaluru = at(word, "Bengaluru", 1);
        Job noida = at(word, "Sector 62, Noida, Uttar Pradesh", 2);
        Job gurgaon = at(word, "Gurgaon, Haryana", 3);
        Job pune = at(word, "Pune, India", 4);
        Job percent = at(word, "Office_100%", 5);
        jobs.saveAll(List.of(bangalore, bengaluru, noida, gurgaon, pune, percent));
        return new Catalogue(user, word, bangalore, bengaluru, noida, gurgaon, pune, percent);
    }

    private static Job at(String word, String location, int daysAgo) {
        Job job = DbTestData.job(word + " Java Developer", "Locco", "greenhouse", daysAgo);
        job.setLocation(location);
        return job;
    }

    /** The ids of the jobs the filter finds among this test's jobs (newest first). */
    private List<Long> ids(Catalogue c, String status, String location) {
        JobFilter filter = JobFilter.of(status, 0, false, null, null, null, c.word(), null, "new", "all").withLocation(location);
        List<Long> ids = new ArrayList<>();
        for (JobRow row : jobs.pageForUser(c.user().getId(), filter, PageRequest.of(0, 30)).getContent()) {
            ids.add(row.job().getId());
        }
        return ids;
    }

    private static List<Long> idsOf(Job... list) {
        List<Long> ids = new ArrayList<>();
        for (Job j : list) ids.add(j.getId());
        return ids;
    }

    @Test
    void bangaloreAndBengaluruFindTheSameJobs() {
        // Arrange
        Catalogue c = catalogue();

        // Act + Assert
        assertThat(ids(c, "ACTIVE", "Bangalore")).isEqualTo(idsOf(c.bangalore(), c.bengaluru()));
        assertThat(ids(c, "ACTIVE", "bengaluru")).isEqualTo(idsOf(c.bangalore(), c.bengaluru()));
        assertThat(ids(c, "ACTIVE", "Pune")).isEqualTo(idsOf(c.pune()));
    }

    @Test
    void delhiNcrFindsNoidaAndGurgaonAndGurugramFindsOnlyGurgaon() {
        // Arrange
        Catalogue c = catalogue();

        // Act + Assert
        assertThat(ids(c, "ACTIVE", "Delhi NCR")).isEqualTo(idsOf(c.noida(), c.gurgaon()));
        assertThat(ids(c, "ACTIVE", "Gurugram")).isEqualTo(idsOf(c.gurgaon()));
    }

    @Test
    void noLocationMeansEveryPlaceAndAnotherCityIsSearchedAsTyped() {
        // Arrange
        Catalogue c = catalogue();

        // Act + Assert
        assertThat(ids(c, "ACTIVE", null)).hasSize(6);
        assertThat(ids(c, "ACTIVE", "  ")).hasSize(6);
        assertThat(ids(c, "ACTIVE", "karnataka")).isEqualTo(idsOf(c.bangalore()));
        assertThat(ids(c, "ACTIVE", "Mysuru")).isEmpty();
    }

    @Test
    void likeWildcardsInTheLocationArePlainCharacters() {
        // Arrange
        Catalogue c = catalogue();

        // Act + Assert: "%" and "_" would match every place as wildcards; escaped they find only the place holding them
        assertThat(ids(c, "ACTIVE", "%")).isEqualTo(idsOf(c.percent()));
        assertThat(ids(c, "ACTIVE", "_")).isEqualTo(idsOf(c.percent()));
        assertThat(ids(c, "ACTIVE", "' or 1=1 --")).isEmpty();
    }

    @Test
    void theUsersOwnListsApplyTheLocationToo() {
        // Arrange: he saved the jobs in Pune and Bengaluru
        Catalogue c = catalogue();
        for (Job saved : List.of(c.pune(), c.bengaluru())) {
            UserJob u = new UserJob(c.user().getId(), saved.getId());
            u.setSaved(true);
            u.setStatus(JobStatus.NEW);
            userJobs.save(u);
        }

        // Act + Assert
        assertThat(ids(c, "SAVED", null)).isEqualTo(idsOf(c.bengaluru(), c.pune()));
        assertThat(ids(c, "SAVED", "Bangalore")).isEqualTo(idsOf(c.bengaluru()));
    }

    @Test
    void theJobsApiTakesTheLocationAndSaysWhichCityItUnderstood() throws Exception {
        // Arrange
        Catalogue c = catalogue();

        // Act + Assert: ?location=bangalore -> the city Bengaluru with both its names, and its two jobs
        mvc.perform(get("/api/jobs").param("q", c.word()).param("mode", "all").param("days", "0").param("where", "all")
                        .param("location", "bangalore").with(as(c.user())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.location").value("Bengaluru"))
                .andExpect(jsonPath("$.locationNames[0]").value("bengaluru"))
                .andExpect(jsonPath("$.locationNames[1]").value("bangalore"))
                .andExpect(jsonPath("$.total").value(2));
        // without a location: every place, and an empty answer for the filter
        mvc.perform(get("/api/jobs").param("q", c.word()).param("mode", "all").param("days", "0").param("where", "all")
                        .with(as(c.user())))
                .andExpect(jsonPath("$.location").value(""))
                .andExpect(jsonPath("$.locationNames.length()").value(0))
                .andExpect(jsonPath("$.total").value(6));
    }
}
