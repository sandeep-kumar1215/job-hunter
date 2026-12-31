package com.jobhunter.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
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
import com.jobhunter.service.ClosedJobService;
import com.jobhunter.userdata.JobFilter;
import com.jobhunter.userdata.JobMatch;
import com.jobhunter.userdata.JobMatchRepository;
import com.jobhunter.userdata.JobRow;
import com.jobhunter.userdata.UserJob;
import com.jobhunter.userdata.UserJobRepository;
import com.jobhunter.userdata.UserJobService;

/**
 * The India / Remote / International / All switch of the Jobs page (JobFilter.Where in repo.JobPageQueryImpl), how
 * "Match my skills" treats jobs abroad there, closed postings, which leave every list but the user's own ones, and the
 * CSV download (UserJobService.allRows), which has every place.
 */
class JobsPlaceSwitchTest extends AdminTestSupport {

    @Autowired JobRepository jobs;
    @Autowired JobMatchRepository matches;
    @Autowired UserJobRepository userJobs;
    @Autowired UserJobService userJobService;

    /** One test's jobs: every title holds the test's own word, so a search for it finds only these. */
    private record Catalogue(AppUser user, String word, Job pune, Job unknownPlace, Job remoteIndia, Job remoteUs,
                             Job berlin, Job closedPune) {}

    /**
     * For one visitor: a job in Pune (70, relevant), one of unknown place (40, relevant), a remote job open to India
     * (65, relevant), a remote job for the US only (60, names his skill "java"), an office job in Berlin (50, names
     * none of his skills) and a closed job in Pune (80, relevant). Jobs abroad are never relevant (MatchService).
     */
    private Catalogue catalogue() {
        AppUser user = visitor(DbTestData.uniqueWord("where"));
        String word = DbTestData.uniqueWord("okapi");
        Job pune = place(DbTestData.job(word + " Java Developer", "Alpha", "greenhouse", 0), "Pune, India", false, false);
        Job unknownPlace = place(DbTestData.job(word + " Backend Developer", "Beta", "lever", 1), "", false, null);
        Job remoteIndia = place(DbTestData.job(word + " Platform Engineer", "Gamma", "himalayas", 2), "Remote (India)", true, false);
        Job remoteUs = place(DbTestData.job(word + " Java Engineer", "Delta", "remotive", 3), "Remote (US only)", true, true);
        Job berlin = place(DbTestData.job(word + " Sales Engineer", "Epsilon", "arbeitnow", 4), "Berlin", false, true);
        Job closedPune = place(DbTestData.job(word + " Spring Developer", "Zeta", "greenhouse", 5), "Pune, India", false, false);
        closedPune.close(Instant.now(), ClosedJobService.NOT_SEEN);
        jobs.saveAll(List.of(pune, unknownPlace, remoteIndia, remoteUs, berlin, closedPune));
        score(user, pune, 70, true, "java");
        score(user, unknownPlace, 40, true, "java");
        score(user, remoteIndia, 65, true, "java");
        score(user, remoteUs, 60, false, "java");
        score(user, berlin, 50, false, "");
        score(user, closedPune, 80, true, "java, spring");
        return new Catalogue(user, word, pune, unknownPlace, remoteIndia, remoteUs, berlin, closedPune);
    }

    private static Job place(Job job, String location, boolean remote, Boolean overseas) {
        job.setLocation(location);
        job.setRemote(remote);
        job.setOverseas(overseas);
        return job;
    }

    private void score(AppUser user, Job job, int score, boolean relevant, String skills) {
        JobMatch m = new JobMatch(user.getId(), job.getId());
        m.setScore(score);
        m.setRelevant(relevant);
        m.setMatchedSkills(skills);
        matches.save(m);
    }

    private void keep(AppUser user, Job job, boolean saved, JobStatus stage) {
        UserJob u = new UserJob(user.getId(), job.getId());
        u.setSaved(saved);
        u.setStatus(stage);
        userJobs.save(u);
    }

    /** The job ids of the user's first page: best score first, only this test's jobs (the search word). */
    private List<Long> ids(Catalogue c, String status, boolean matchMySkills, String where) {
        JobFilter filter = JobFilter.of(status, 0, matchMySkills, null, null, null, c.word(), null, "score", where);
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
    void theDefaultListIsIndiaRemoteOpenToIndiaAndUnknownPlacesAsBefore() {
        // Arrange
        Catalogue c = catalogue();

        // Act + Assert: without the switch, and with "india"; no job abroad, no closed job
        List<Long> india = idsOf(c.pune(), c.remoteIndia(), c.unknownPlace());
        assertThat(ids(c, "ACTIVE", false, null)).isEqualTo(india);
        assertThat(ids(c, "ACTIVE", false, "india")).isEqualTo(india);
        // the old way of building the filter (no switch) gives the same list
        JobFilter old = JobFilter.of("ACTIVE", 0, false, null, null, null, c.word(), null, "score");
        assertThat(jobs.pageForUser(c.user().getId(), old, PageRequest.of(0, 30)).getContent())
                .extracting(row -> row.job().getId()).containsExactlyElementsOf(india);
    }

    @Test
    void remoteInternationalAndAllShowTheirPlaces() {
        // Arrange
        Catalogue c = catalogue();

        // Act + Assert
        assertThat(ids(c, "ACTIVE", false, "remote")).isEqualTo(idsOf(c.remoteIndia(), c.remoteUs()));
        assertThat(ids(c, "ACTIVE", false, "international")).isEqualTo(idsOf(c.remoteUs(), c.berlin()));
        assertThat(ids(c, "ACTIVE", false, "all"))
                .isEqualTo(idsOf(c.pune(), c.remoteIndia(), c.remoteUs(), c.berlin(), c.unknownPlace()));
    }

    @Test
    void matchMySkillsKeepsTheJobsAbroadThatNameOneOfHisSkills() {
        // Arrange
        Catalogue c = catalogue();

        // Act + Assert: India: the relevant jobs; abroad (never relevant) only with one of his skills (not Berlin)
        assertThat(ids(c, "ACTIVE", true, "india")).isEqualTo(idsOf(c.pune(), c.remoteIndia(), c.unknownPlace()));
        assertThat(ids(c, "ACTIVE", true, "international")).isEqualTo(idsOf(c.remoteUs()));
        assertThat(ids(c, "ACTIVE", true, "remote")).isEqualTo(idsOf(c.remoteIndia(), c.remoteUs()));
        assertThat(ids(c, "ACTIVE", true, "all")).isEqualTo(idsOf(c.pune(), c.remoteIndia(), c.remoteUs(), c.unknownPlace()));
    }

    @Test
    void aClosedJobLeavesTheNewAndAllListsButStaysInTheUsersOwnLists() {
        // Arrange
        Catalogue c = catalogue();
        List<Long> open = idsOf(c.pune(), c.remoteIndia(), c.remoteUs(), c.berlin(), c.unknownPlace());

        // Act + Assert: the closed job (80 points, relevant, untouched by him) is in none of the lists for finding jobs
        assertThat(ids(c, "NEW", false, "all")).isEqualTo(open);
        assertThat(ids(c, "ALL", false, "all")).isEqualTo(open);
        assertThat(ids(c, "ACTIVE", false, "all")).isEqualTo(open);
        assertThat(ids(c, "NEW", true, null)).isEqualTo(idsOf(c.pune(), c.remoteIndia(), c.unknownPlace()));

        // Arrange: he saved it; another job closed after he applied to it
        keep(c.user(), c.closedPune(), true, JobStatus.NEW);
        Job closedApplication = place(DbTestData.job(c.word() + " Kotlin Developer", "Eta", "greenhouse", 6), "Pune", false, false);
        closedApplication.close(Instant.now(), ClosedJobService.OFF_THE_BOARD);
        jobs.save(closedApplication);
        keep(c.user(), closedApplication, false, JobStatus.APPLIED);

        // Act + Assert: his own lists still show them
        assertThat(ids(c, "SAVED", false, null)).isEqualTo(idsOf(c.closedPune()));
        assertThat(ids(c, "APPLIED", false, null)).isEqualTo(idsOf(closedApplication));
        assertThat(ids(c, "ALL", false, "all")).isEqualTo(open);
    }

    @Test
    void theCsvDownloadHasEveryPlaceButNoClosedJob() {
        // Arrange
        Catalogue c = catalogue();

        // Act
        List<Long> downloaded = new ArrayList<>();
        for (JobRow row : userJobService.allRows(c.user().getId())) downloaded.add(row.job().getId());

        // Assert: India, unknown place, remote and abroad; not the closed posting
        assertThat(downloaded).containsAll(idsOf(c.pune(), c.unknownPlace(), c.remoteIndia(), c.remoteUs(), c.berlin()))
                .doesNotContain(c.closedPune().getId());
    }

    @Test
    void hisOwnListsShowJobsAbroadWhateverTheSwitchSays() {
        // Arrange: he saved the job in Berlin
        Catalogue c = catalogue();
        keep(c.user(), c.berlin(), true, JobStatus.NEW);

        // Act + Assert
        assertThat(ids(c, "SAVED", true, "india")).isEqualTo(idsOf(c.berlin()));
    }

    @Test
    void theJobsApiTakesTheSwitchAndTellsWhetherAJobIsAbroad() throws Exception {
        // Arrange
        Catalogue c = catalogue();

        // Act + Assert
        mvc.perform(get("/api/jobs").param("q", c.word()).param("mode", "all").param("days", "0")
                        .param("where", "international").with(as(c.user())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.where").value("international"))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].overseas").value(true))
                .andExpect(jsonPath("$.items[1].overseas").value(true));
        mvc.perform(get("/api/jobs").param("q", c.word()).param("mode", "all").param("days", "0").with(as(c.user())))
                .andExpect(jsonPath("$.where").value("india"))
                .andExpect(jsonPath("$.total").value(3));
        mvc.perform(get("/api/jobs").param("where", "moon").with(as(c.user())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("where must be india, remote, international, all or a region: europe, usa, middle-east, japan"));
    }
}
