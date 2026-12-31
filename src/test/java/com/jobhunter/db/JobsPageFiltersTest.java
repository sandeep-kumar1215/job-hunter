package com.jobhunter.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;
import com.jobhunter.userdata.JobFilter;
import com.jobhunter.userdata.JobMatch;
import com.jobhunter.userdata.JobMatchRepository;
import com.jobhunter.userdata.JobRow;
import com.jobhunter.userdata.SqlRecorder;
import com.jobhunter.userdata.UserJob;
import com.jobhunter.userdata.UserJobRepository;

/**
 * The Jobs page query is built from the filters in use (repo.JobPageQueryImpl): every filter must still keep exactly
 * the right jobs, the query must contain only the conditions of the filters in use, and the total is counted only when
 * the page itself cannot tell it.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:db-tests;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file=",
        "spring.jpa.properties.hibernate.session_factory.statement_inspector=com.jobhunter.userdata.SqlRecorder"
})
class JobsPageFiltersTest {

    private static final int PAGE_SIZE = 30;

    @Autowired AppUserRepository userRepo;
    @Autowired JobRepository jobs;
    @Autowired JobMatchRepository matches;
    @Autowired UserJobRepository userJobs;

    /** One test's jobs: every title contains the test's own word, so a search for it finds only these. */
    private record Catalogue(AppUser user, String word, String skillWord, Job strong, Job weak, Job saved, Job hidden,
                             Job ownApplication, Job othersApplication) {}

    /**
     * Six jobs, first seen 0, 10, 1, 2, 3 and 4 days ago. For the user: strong (80, relevant), weak (30, not relevant),
     * saved (55), hidden (70); an application job of his own and one of another user (never listed for him).
     */
    private Catalogue catalogue() {
        AppUser user = DbTestData.account(userRepo, UserRole.VISITOR, "filters");
        AppUser other = DbTestData.account(userRepo, UserRole.VISITOR, "other");
        String word = DbTestData.uniqueWord("zebra");
        String skillWord = DbTestData.uniqueWord("skill");
        Job strong = DbTestData.job(word + " Java Developer", "Alpha " + word, "greenhouse", 0);
        strong.setFoundBy("java developer");
        Job weak = DbTestData.job(word + " Support Engineer", "Beta", "lever", 10);
        Job saved = DbTestData.job(word + " Backend Engineer", "Gamma", "greenhouse", 1);
        Job hidden = DbTestData.job(word + " Platform Engineer", "Delta", "greenhouse", 2);
        Job ownApplication = DbTestData.job(word + " Application at Initech", "Initech", "email:application", 3);
        Job othersApplication = DbTestData.job(word + " Application at Acme", "Acme", "email:application", 4);
        jobs.saveAll(List.of(strong, weak, saved, hidden, ownApplication, othersApplication));
        score(user, strong, 80, true, "java, " + skillWord);
        score(user, weak, 30, false, null);
        score(user, saved, 55, true, "sql");
        score(user, hidden, 70, true, "java");
        flags(user, saved, true, false);
        flags(user, hidden, false, true);
        status(user, ownApplication, JobStatus.APPLIED);
        status(other, othersApplication, JobStatus.APPLIED);
        return new Catalogue(user, word, skillWord, strong, weak, saved, hidden, ownApplication, othersApplication);
    }

    private void score(AppUser user, Job job, int score, boolean relevant, String skills) {
        JobMatch m = new JobMatch(user.getId(), job.getId());
        m.setScore(score);
        m.setRelevant(relevant);
        m.setMatchedSkills(skills);
        matches.save(m);
    }

    private void status(AppUser user, Job job, JobStatus status) {
        UserJob u = new UserJob(user.getId(), job.getId());
        u.setStatus(status);
        userJobs.save(u);
    }

    /** The user saved and/or hid the job: flags of their own, the stage stays NEW. */
    private void flags(AppUser user, Job job, boolean saved, boolean hidden) {
        UserJob u = new UserJob(user.getId(), job.getId());
        u.setSaved(saved);
        u.setHidden(hidden);
        userJobs.save(u);
    }

    /** The job ids of the user's first page for these filters, in the page's order. */
    private List<Long> ids(Catalogue c, String status, int minScore, boolean relevantOnly, String source, String foundBy,
                           Integer days, String q, List<String> company, String sort) {
        JobFilter filter = JobFilter.of(status, minScore, relevantOnly, source, foundBy, days, q, company, sort);
        List<Long> ids = new ArrayList<>();
        for (JobRow row : jobs.pageForUser(c.user().getId(), filter, PageRequest.of(0, PAGE_SIZE)).getContent()) {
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
    void statusFiltersShowOnlyTheUsersOwnJobsInThatStatus() {
        // Arrange
        Catalogue c = catalogue();

        // Act + Assert: no search word, so the status condition alone picks them out of the whole catalogue
        assertThat(ids(c, "SAVED", 0, false, null, null, null, null, null, "score")).isEqualTo(idsOf(c.saved()));
        assertThat(ids(c, "HIDDEN", 0, false, null, null, null, null, null, "score")).isEqualTo(idsOf(c.hidden()));
        assertThat(ids(c, "APPLIED", 0, false, null, null, null, null, null, "score")).isEqualTo(idsOf(c.ownApplication()));
    }

    @Test
    void savedHiddenAndTheStageAreIndependentListsOfTheSameJob() {
        // Arrange: an application (found 5 days ago) that the user also saved and hid
        Catalogue c = catalogue();
        Job savedApplication = jobs.save(DbTestData.job(c.word() + " Kotlin Developer", "Epsilon", "greenhouse", 5));
        UserJob state = new UserJob(c.user().getId(), savedApplication.getId());
        state.setStatus(JobStatus.APPLIED);
        state.setSaved(true);
        state.setHidden(true);
        userJobs.save(state);

        // Act + Assert (newest first): it is in Saved, in Hidden and in Applied at once
        assertThat(ids(c, "SAVED", 0, false, null, null, null, null, null, "new")).isEqualTo(idsOf(c.saved(), savedApplication));
        assertThat(ids(c, "HIDDEN", 0, false, null, null, null, null, null, "new")).isEqualTo(idsOf(c.hidden(), savedApplication));
        assertThat(ids(c, "APPLIED", 0, false, null, null, null, null, null, "new"))
                .isEqualTo(idsOf(c.ownApplication(), savedApplication));
        // ... and hiding takes it out of the active list; New is what he has not applied to, saved or hidden
        assertThat(ids(c, "ACTIVE", 0, false, null, null, null, c.word(), null, "new"))
                .isEqualTo(idsOf(c.strong(), c.saved(), c.ownApplication(), c.weak()));
        assertThat(ids(c, "NEW", 0, false, null, null, null, c.word(), null, "new")).isEqualTo(idsOf(c.strong(), c.weak()));
    }

    @Test
    void theUsersOwnListsIgnoreTheSkillScoreAndDateFiltersButNotTheSearch() {
        // Arrange: he also saves the weak job (30 points, outside his skills, found 10 days ago)
        Catalogue c = catalogue();
        flags(c.user(), c.weak(), true, false);

        // Act + Assert: the page's default filters ("Match my skills", 40 points, last 7 days) keep it in Saved ...
        assertThat(ids(c, "SAVED", 40, true, null, null, 7, null, null, "score")).isEqualTo(idsOf(c.saved(), c.weak()));
        // ... while they still pick the jobs out of the list for finding jobs (no search: a search shows every match)
        assertThat(ids(c, "ACTIVE", 40, true, null, null, 7, null, null, "score")).isEqualTo(idsOf(c.strong(), c.saved()));
        // ... and the search text still narrows his own list
        assertThat(ids(c, "SAVED", 40, true, null, null, 7, "support engineer", null, "score")).isEqualTo(idsOf(c.weak()));
    }

    @Test
    void theDefaultViewHidesHiddenJobsAndKeepsRelevantOnesBestScoreFirst() {
        // Arrange
        Catalogue c = catalogue();

        // Act + Assert: the user has scores only for his catalogue, so "relevant" picks his jobs out of everybody's
        assertThat(ids(c, "ACTIVE", 0, true, null, null, null, null, null, "score")).isEqualTo(idsOf(c.strong(), c.saved()));
        assertThat(ids(c, "ACTIVE", 60, true, null, null, null, null, null, "score")).isEqualTo(idsOf(c.strong()));
    }

    @Test
    void aSearchListsEveryJobOfTheUserButNeverAnotherUsersApplicationJob() {
        // Arrange
        Catalogue c = catalogue();

        // Act + Assert: best score first (no score = 0)
        assertThat(ids(c, "ALL", 0, false, null, null, null, c.word(), null, "score"))
                .isEqualTo(idsOf(c.strong(), c.hidden(), c.saved(), c.weak(), c.ownApplication()));
        assertThat(ids(c, "ACTIVE", 0, false, null, null, null, c.word().toUpperCase(), null, "score"))
                .isEqualTo(idsOf(c.strong(), c.saved(), c.weak(), c.ownApplication()));
        // newest first
        assertThat(ids(c, "ALL", 0, false, null, null, null, c.word(), null, "new"))
                .isEqualTo(idsOf(c.strong(), c.saved(), c.hidden(), c.ownApplication(), c.weak()));
        // without a search, a minimum score drops the job that has no score (it counts as 0); the user's scores
        // exist only for this catalogue, so no search word is needed to pick it out
        assertThat(ids(c, "ALL", 10, false, null, null, null, null, null, "score"))
                .isEqualTo(idsOf(c.strong(), c.hidden(), c.saved(), c.weak()));
        // a search shows every job that has its words: the minimum score does not apply to it
        assertThat(ids(c, "ALL", 10, false, null, null, null, c.word(), null, "score"))
                .isEqualTo(idsOf(c.strong(), c.hidden(), c.saved(), c.weak(), c.ownApplication()));
    }

    @Test
    void theSearchAlsoLooksInTheUsersMatchedSkills() {
        // Arrange
        Catalogue c = catalogue();

        // Act + Assert: the skill word is in no title, company or location, only in strong's matched skills
        assertThat(ids(c, "ALL", 0, false, null, null, null, c.skillWord(), null, "score")).isEqualTo(idsOf(c.strong()));
    }

    @Test
    void anEscapedPercentSignInTheSearchIsAPlainCharacter() {
        // Arrange: a bare "%" would match both titles
        AppUser user = DbTestData.account(userRepo, UserRole.VISITOR, "percent");
        String word = DbTestData.uniqueWord("pct");
        Job literal = DbTestData.job(word + " 100% remote Java Developer", "Alpha", "greenhouse", 0);
        Job lookalike = DbTestData.job(word + " 1000 remote Java Developer", "Beta", "greenhouse", 0);
        jobs.saveAll(List.of(literal, lookalike));
        // the search words escape their own LIKE patterns (userdata.SearchWords, search.SearchText.escapeLike)
        JobFilter filter = JobFilter.of("ALL", 0, false, null, null, null, word + " 100%", null, "score");

        // Act
        List<JobRow> found = jobs.pageForUser(user.getId(), filter, PageRequest.of(0, PAGE_SIZE)).getContent();

        // Assert
        assertThat(found).extracting(row -> row.job().getId()).containsExactly(literal.getId());
    }

    @Test
    void sourceFoundByCompanyAndDateFiltersKeepOnlyTheirJobs() {
        // Arrange
        Catalogue c = catalogue();

        // Act + Assert
        assertThat(ids(c, "ALL", 0, false, "lever", null, null, c.word(), null, "score")).isEqualTo(idsOf(c.weak()));
        assertThat(ids(c, "ALL", 0, false, null, "Java Developer", null, c.word(), null, "score")).isEqualTo(idsOf(c.strong()));
        assertThat(ids(c, "ALL", 0, false, null, null, null, c.word(), List.of("ALPHA " + c.word(), "Nobody Ltd"), "score"))
                .isEqualTo(idsOf(c.strong()));
        // the date filter (without a search: a search shows every match); a minimum of 1 keeps the user's scored jobs
        assertThat(ids(c, "ALL", 1, false, null, null, 7, null, null, "score"))
                .isEqualTo(idsOf(c.strong(), c.hidden(), c.saved()));
    }

    @Test
    void theQueryContainsOnlyTheConditionsOfTheFiltersInUse() {
        // Arrange
        Catalogue c = catalogue();
        JobFilter defaultView = JobFilter.of("ACTIVE", 0, true, null, null, null, null, null, "score");
        JobFilter everyFilter = JobFilter.of("ACTIVE", 40, true, "greenhouse", "java developer", 7, null,
                List.of("Alpha " + c.word()), "new");
        JobFilter search = JobFilter.of("ACTIVE", 40, true, null, null, 7, c.word(), null, "new");

        // Act
        String defaultWhere = whereOf(rowQueryOf(c.user(), defaultView));
        String everyWhere = whereOf(rowQueryOf(c.user(), everyFilter));
        String searchWhere = whereOf(rowQueryOf(c.user(), search));

        // Assert: the default view's conditions have no parameter at all; every filter adds its own condition,
        // and the minimum score tests the plain column (an index can serve it)
        assertThat(defaultWhere).doesNotContain("?").doesNotContain("like").doesNotContain("first_seen")
                .doesNotContain("found_by");
        assertThat(everyWhere).contains("first_seen").contains("found_by").contains("source=?")
                .contains(" in (").contains("score>=?").doesNotContain("coalesce(").doesNotContain("like");
        // a search looks for its words and leaves the minimum score and the date out
        assertThat(searchWhere).contains("like").doesNotContain("first_seen").doesNotContain("score>=?");
    }

    @Test
    void thePlainScoreColumnIsSortedOnlyWhenEveryRowHasAScore() {
        // Arrange
        Catalogue c = catalogue();
        JobFilter relevantOnly = JobFilter.of("ACTIVE", 0, true, null, null, null, null, null, "score");
        JobFilter everything = JobFilter.of("ALL", 0, false, null, null, null, c.word(), null, "score");

        // Act
        String relevantOrder = orderOf(rowQueryOf(c.user(), relevantOnly));
        String everythingOrder = orderOf(rowQueryOf(c.user(), everything));

        // Assert: the (user, score) index can give the first order; a job without a score row needs the second
        assertThat(relevantOrder).doesNotContain("coalesce");
        assertThat(everythingOrder).contains("coalesce");
    }

    /** The row query the page sends (the one with "order by"). */
    private String rowQueryOf(AppUser user, JobFilter filter) {
        SqlRecorder.start();
        jobs.pageForUser(user.getId(), filter, PageRequest.of(0, PAGE_SIZE));
        List<String> statements = SqlRecorder.stop();
        return statements.stream().filter(sql -> sql.contains(" from job ") && sql.contains(" order by "))
                .findFirst().orElseThrow();
    }

    private static String whereOf(String rowQuery) {
        return rowQuery.substring(rowQuery.indexOf(" where "), rowQuery.indexOf(" order by "));
    }

    private static String orderOf(String rowQuery) {
        return rowQuery.substring(rowQuery.indexOf(" order by "));
    }

    @Test
    void theTotalIsCountedOnlyWhenThePageCannotTellIt() {
        // Arrange: the search finds 5 jobs
        Catalogue c = catalogue();
        JobFilter search = JobFilter.of("ALL", 0, false, null, null, null, c.word(), null, "score");

        // Act + Assert: a full first page of 2 needs the count; a page with room to spare or the last page does not
        assertThat(countQueriesFor(c.user(), search, PageRequest.of(0, 2))).isEqualTo(1);
        assertThat(countQueriesFor(c.user(), search, PageRequest.of(0, PAGE_SIZE))).isZero();
        assertThat(countQueriesFor(c.user(), search, PageRequest.of(2, 2))).isZero();
        Page<JobRow> full = jobs.pageForUser(c.user().getId(), search, PageRequest.of(0, 2));
        Page<JobRow> last = jobs.pageForUser(c.user().getId(), search, PageRequest.of(2, 2));
        Page<JobRow> roomy = jobs.pageForUser(c.user().getId(), search, PageRequest.of(0, PAGE_SIZE));
        assertThat(List.of(full.getTotalElements(), last.getTotalElements(), roomy.getTotalElements())).containsOnly(5L);
        assertThat(full.getTotalPages()).isEqualTo(3);
        assertThat(last.getContent()).hasSize(1);
        assertThat(jobs.pageForUser(c.user().getId(), search, Pageable.unpaged()).getContent()).hasSize(5);
    }

    private long countQueriesFor(AppUser user, JobFilter filter, Pageable page) {
        SqlRecorder.start();
        jobs.pageForUser(user.getId(), filter, page);
        return SqlRecorder.stop().stream().filter(sql -> sql.contains("count(")).count();
    }
}
