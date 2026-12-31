package com.jobhunter.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.model.ProfileSetting.JobType;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.userdata.JobFilter;
import com.jobhunter.userdata.JobMatchRepository;
import com.jobhunter.userdata.JobRow;
import com.jobhunter.userdata.UserJob;
import com.jobhunter.userdata.UserJobRepository;

/**
 * The Jobs list's region lists (?where=europe, JobFilter.Where.REGION), its Experience filter (?exp=intern, 0-1, 1-3,
 * 3-5, 5-7) and its Type filter (?type=internship, full_time, contract, part_time), in repo.JobPageQueryImpl, and the
 * kind of every job in the JSON (region, expMinYears, expMaxYears, jobType).
 */
class JobsRegionAndKindFiltersTest extends AdminTestSupport {

    @Autowired JobRepository jobs;
    @Autowired UserJobRepository userJobs;
    @Autowired JobMatchRepository matches;
    @Autowired PlatformTransactionManager txManager;
    /** The jobs this test made: removed afterwards, so the tests that count jobs in the shared database never see them. */
    private final List<Long> made = new ArrayList<>();

    @AfterEach
    void removeTheJobsOfThisTest() {
        if (made.isEmpty()) return;
        new TransactionTemplate(txManager).executeWithoutResult(status -> {
            matches.deleteForJobs(made);
            userJobs.deleteForJobs(made);
            jobs.deleteAllByIdInBatch(made);
        });
        made.clear();
    }

    /** One test's jobs: every title holds the test's own word, so a search for it finds only these. */
    private record Catalogue(AppUser user, String word, Job puneJava, Job puneFresher, Job tokyoIntern, Job dubaiGraduate,
                             Job berlinSenior, Job usContract, Job torontoJob) {}

    /**
     * Seven jobs, newest first in this order: in Pune (2-4 years; a part-time job for freshers), an internship in
     * Tokyo, a graduate job in Dubai (0-1), a senior job in Berlin (5+), a remote contract for the US (years not said)
     * and a job in Toronto (abroad, in none of the regions; 1-3).
     */
    private Catalogue catalogue() {
        AppUser user = visitor(DbTestData.uniqueWord("kinds"));
        String word = DbTestData.uniqueWord("kudu");
        Job puneJava = kind(place(DbTestData.job(word + " Java Developer", "A", "greenhouse", 0), "Pune", false, false, null),
                2, 4, JobType.FULL_TIME);
        Job puneFresher = kind(place(DbTestData.job(word + " Support Associate", "B", "lever", 1), "Pune", false, false, null),
                0, 1, JobType.PART_TIME);
        Job tokyoIntern = kind(place(DbTestData.job(word + " Software Engineering Intern", "C", "greenhouse", 2),
                "Tokyo, Japan", false, true, "japan"), 0, 0, JobType.INTERNSHIP);
        Job dubaiGraduate = kind(place(DbTestData.job(word + " Graduate Analyst", "D", "lever", 3),
                "Dubai, United Arab Emirates", false, true, "middle-east"), 0, 1, JobType.FULL_TIME);
        Job berlinSenior = kind(place(DbTestData.job(word + " Senior Backend Engineer", "E", "ashby", 4),
                "Berlin, Germany (Hybrid)", false, true, "europe"), 5, null, JobType.FULL_TIME);
        Job usContract = kind(place(DbTestData.job(word + " Contract Java Developer", "F", "remotive", 5),
                "Remote US", true, true, "usa"), null, null, JobType.CONTRACT);
        Job torontoJob = kind(place(DbTestData.job(word + " Data Engineer", "G", "greenhouse", 6),
                "Toronto, Canada", false, true, null), 1, 3, JobType.FULL_TIME);
        for (Job saved : jobs.saveAll(List.of(puneJava, puneFresher, tokyoIntern, dubaiGraduate, berlinSenior, usContract,
                torontoJob))) {
            made.add(saved.getId());
        }
        return new Catalogue(user, word, puneJava, puneFresher, tokyoIntern, dubaiGraduate, berlinSenior, usContract, torontoJob);
    }

    private static Job place(Job job, String location, boolean remote, Boolean overseas, String region) {
        job.setLocation(location);
        job.setRemote(remote);
        job.setOverseas(overseas);
        job.setRegion(region);
        return job;
    }

    private static Job kind(Job job, Integer min, Integer max, JobType type) {
        job.setExpMinYears(min);
        job.setExpMaxYears(max);
        job.setJobType(type);
        return job;
    }

    /** The job ids of the user's list, newest first, only this test's jobs (the search word). */
    private List<Long> ids(Catalogue c, String status, String where, String exp, String type) {
        JobFilter filter = JobFilter.of(status, 0, false, null, null, null, c.word(), null, "new", where)
                .withExperience(exp).withJobType(type);
        List<Long> ids = new ArrayList<>();
        for (JobRow row : jobs.pageForUser(c.user().getId(), filter, PageRequest.of(0, 30)).getContent()) {
            ids.add(row.job().getId());
        }
        return ids;
    }

    private List<Long> ids(Catalogue c, String where, String exp, String type) {
        return ids(c, "ACTIVE", where, exp, type);
    }

    private static List<Long> idsOf(Job... list) {
        List<Long> ids = new ArrayList<>();
        for (Job j : list) ids.add(j.getId());
        return ids;
    }

    @Test
    void eachRegionListsItsOwnJobsAndInternationalEveryJobAbroad() {
        Catalogue c = catalogue();

        assertThat(ids(c, "japan", null, null)).isEqualTo(idsOf(c.tokyoIntern()));
        assertThat(ids(c, "middle-east", null, null)).isEqualTo(idsOf(c.dubaiGraduate()));
        assertThat(ids(c, "Europe", null, null)).isEqualTo(idsOf(c.berlinSenior()));         // in any case
        assertThat(ids(c, "usa", null, null)).isEqualTo(idsOf(c.usContract()));
        assertThat(ids(c, "international", null, null)).isEqualTo(idsOf(c.tokyoIntern(), c.dubaiGraduate(),
                c.berlinSenior(), c.usContract(), c.torontoJob()));
        assertThat(ids(c, "india", null, null)).isEqualTo(idsOf(c.puneJava(), c.puneFresher()));
        assertThat(ids(c, "remote", null, null)).isEqualTo(idsOf(c.usContract()));
        assertThat(ids(c, "all", null, null)).hasSize(7);
    }

    @Test
    void theExperienceFilterKeepsTheJobsWhoseYearsOverlapItsBand() {
        Catalogue c = catalogue();

        assertThat(ids(c, "all", "intern", null)).isEqualTo(idsOf(c.tokyoIntern()));
        // internships have their own choice, and ask for no years: Fresher (0-1) has them too, no other band. A job
        // that does not say its years (usContract) is in EVERY band, so a student never misses it, and comes after
        // the jobs that clearly fit the band
        assertThat(ids(c, "all", "0-1", null)).isEqualTo(idsOf(c.puneFresher(), c.tokyoIntern(), c.dubaiGraduate(),
                c.usContract()));
        assertThat(ids(c, "all", "1-3", null)).isEqualTo(idsOf(c.puneJava(), c.puneFresher(), c.dubaiGraduate(), c.torontoJob(), c.usContract()));
        assertThat(ids(c, "all", "3-5", null)).isEqualTo(idsOf(c.puneJava(), c.torontoJob(), c.usContract()));   // 5+ is too many for 3-5
        assertThat(ids(c, "all", "5-7", null)).isEqualTo(idsOf(c.berlinSenior(), c.usContract()));
        assertThat(ids(c, "all", "any", null)).hasSize(7);
        assertThat(ids(c, "all", null, null)).hasSize(7);
    }

    @Test
    void theTypeFilterKeepsOneTypeOfJob() {
        Catalogue c = catalogue();

        assertThat(ids(c, "all", null, "internship")).isEqualTo(idsOf(c.tokyoIntern()));
        assertThat(ids(c, "all", null, "contract")).isEqualTo(idsOf(c.usContract()));
        assertThat(ids(c, "all", null, "PART-TIME")).isEqualTo(idsOf(c.puneFresher()));
        assertThat(ids(c, "all", null, "full_time")).isEqualTo(idsOf(c.puneJava(), c.dubaiGraduate(), c.berlinSenior(),
                c.torontoJob()));
        assertThat(ids(c, "all", null, "any")).hasSize(7);
    }

    @Test
    void theFiltersCombine() {
        Catalogue c = catalogue();

        assertThat(ids(c, "all", "0-1", "full_time")).isEqualTo(idsOf(c.dubaiGraduate()));
        assertThat(ids(c, "all", "0-1", "internship")).isEqualTo(idsOf(c.tokyoIntern()));     // Fresher + Internship
        assertThat(ids(c, "all", "1-3", "internship")).isEmpty();
        assertThat(ids(c, "middle-east", "0-1", null)).isEqualTo(idsOf(c.dubaiGraduate()));
        assertThat(ids(c, "india", "0-1", null)).isEqualTo(idsOf(c.puneFresher()));
        assertThat(ids(c, "japan", "5-7", null)).isEmpty();
    }

    @Test
    void theUsersOwnListsShowEveryPlaceButKeepTheExperienceAndTypeFilters() {
        // Arrange: he saved the internship in Tokyo and the job in Pune
        Catalogue c = catalogue();
        for (Job saved : List.of(c.tokyoIntern(), c.puneJava())) {
            UserJob u = new UserJob(c.user().getId(), saved.getId());
            u.setSaved(true);
            userJobs.save(u);
        }

        // Act + Assert
        assertThat(ids(c, JobStatus.SAVED.name(), "europe", null, null)).isEqualTo(idsOf(c.puneJava(), c.tokyoIntern()));
        assertThat(ids(c, JobStatus.SAVED.name(), "europe", null, "internship")).isEqualTo(idsOf(c.tokyoIntern()));
    }

    @Test
    void wrongValuesAreRefusedWithWhatToSend() {
        JobFilter any = JobFilter.of("ACTIVE", 0, false, null, null, null, null, null, "score", null);

        assertThatThrownBy(() -> any.withExperience("2-3")).hasMessage("exp must be intern, 0-1, 1-3, 3-5, 5-7 or any");
        assertThatThrownBy(() -> any.withJobType("gig")).hasMessage("type must be internship, full_time, contract, part_time or any");
        assertThatThrownBy(() -> JobFilter.of("ACTIVE", 0, false, null, null, null, null, null, "score", "region"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theJobsApiTakesTheFiltersAndShowsEveryJobsKind() throws Exception {
        Catalogue c = catalogue();

        mvc.perform(get("/api/jobs").param("q", c.word()).param("mode", "all").param("days", "0")
                        .param("where", "japan").param("exp", "intern").param("type", "internship").with(as(c.user())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.where").value("japan"))
                .andExpect(jsonPath("$.exp").value("intern"))
                .andExpect(jsonPath("$.type").value("internship"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].region").value("japan"))
                .andExpect(jsonPath("$.items[0].expMinYears").value(0))
                .andExpect(jsonPath("$.items[0].expMaxYears").value(0))
                .andExpect(jsonPath("$.items[0].jobType").value("INTERNSHIP"));
        mvc.perform(get("/api/jobs").param("q", c.word()).param("mode", "all").param("days", "0").with(as(c.user())))
                .andExpect(jsonPath("$.where").value("india"))
                .andExpect(jsonPath("$.exp").value("any"))
                .andExpect(jsonPath("$.type").value("any"))
                .andExpect(jsonPath("$.total").value(2));
        mvc.perform(get("/api/jobs").param("q", c.word()).param("mode", "all").param("days", "0").param("where", "europe")
                        .with(as(c.user())))
                .andExpect(jsonPath("$.items[0].region").value("europe"))
                .andExpect(jsonPath("$.items[0].expMinYears").value(5))
                .andExpect(jsonPath("$.items[0].expMaxYears").doesNotExist());
        mvc.perform(get("/api/jobs").param("exp", "senior").with(as(c.user())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("exp must be intern, 0-1, 1-3, 3-5, 5-7 or any"));
        mvc.perform(get("/api/jobs").param("type", "gig").with(as(c.user())))
                .andExpect(status().isBadRequest());
    }
}
