package com.jobhunter.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.service.ClosedJobService;
import com.jobhunter.service.JobTypeClassifier;
import com.jobhunter.userdata.JobFilter;
import com.jobhunter.userdata.JobMatch;
import com.jobhunter.userdata.JobMatchRepository;
import com.jobhunter.userdata.JobRow;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/**
 * The Jobs page's search box (userdata.SearchWords in repo.JobPageQueryImpl): every word must be found, each in the
 * title, company, place, description or matched skills, with its synonyms, singular and city names; short words as
 * whole words; title matches first. And a search shows every open job that has the words (no skill, score or date
 * filter) while the user's own choices (place switch, Location, company, source) still apply.
 * Every job's title holds the test's own word, so a search with it finds only that test's jobs.
 */
class JobsSearchTest extends AdminTestSupport {

    private static final int PAGE_SIZE = 50;

    @Autowired JobRepository jobs;
    @Autowired JobMatchRepository matches;

    private static Job job(String word, String title, String description) {
        Job j = DbTestData.job(word + " " + title, "Acme", "greenhouse", 0);
        j.setDescription(description);
        j.setJobType(JobTypeClassifier.typeOf(j.getTitle(), description));     // as every stored job is classified
        return j;
    }

    private void score(AppUser user, Job job, int score, boolean relevant, String skills) {
        JobMatch m = new JobMatch(user.getId(), job.getId());
        m.setScore(score);
        m.setRelevant(relevant);
        m.setMatchedSkills(skills);
        matches.save(m);
    }

    /** The titles of the user's first page for this search, in the page's order (every place, any list). */
    private List<String> titlesFor(AppUser user, String q, String sort) {
        JobFilter filter = JobFilter.of("ALL", 0, false, null, null, null, q, null, sort, "all");
        List<String> titles = new ArrayList<>();
        for (JobRow row : jobs.pageForUser(user.getId(), filter, PageRequest.of(0, PAGE_SIZE)).getContent()) {
            titles.add(row.job().getTitle());
        }
        return titles;
    }

    private List<String> titlesFor(AppUser user, String q) {
        return titlesFor(user, q, "score");
    }

    /** GET /api/jobs as the page sends it, for this user. */
    private JsonNode jobsApi(AppUser user, MockHttpServletRequestBuilder request) throws Exception {
        String body = mvc.perform(request.with(as(user))).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        return Json.parse(body);
    }

    private static List<String> titlesOf(JsonNode page) {
        List<String> titles = new ArrayList<>();
        for (JsonNode item : page.path("items")) titles.add(item.path("title").asString());
        return titles;
    }

    // ------------------------------------------------------------------ the words

    @Test
    void javaInternshipFindsAJavaDeveloperInternAndInternshipsThatMentionJavaFirstTheTitleMatches() {
        // Arrange: the reproduced case: "java internship" found nothing although titles say "Intern"
        AppUser asha = visitor(DbTestData.uniqueWord("search-asha"));
        String w = DbTestData.uniqueWord("zinnia");
        Job intern = job(w, "Java Developer Intern", "Learn Spring Boot with us.");
        Job inDescription = job(w, "Software Engineer", "A six-month internship for students. Java and SQL.");
        Job trainee = job(w, "Graduate Trainee - Java", "Freshers welcome.");
        Job javaOnly = job(w, "Java Developer", "Java, Spring Boot and SQL. 3+ years.");
        Job internOnly = job(w, "Marketing Intern", "Social media and content.");
        jobs.saveAll(List.of(intern, inDescription, trainee, javaOnly, internOnly));

        // Act
        List<String> found = titlesFor(asha, w + " java internship");

        // Assert: java AND (intern | internship | trainee | apprentice), in any text; the titles with both first
        assertThat(found).containsExactlyInAnyOrder(intern.getTitle(), inDescription.getTitle(), trainee.getTitle());
        assertThat(found.subList(0, 2)).containsExactlyInAnyOrder(intern.getTitle(), trainee.getTitle());
        assertThat(found.get(2)).isEqualTo(inDescription.getTitle());
    }

    @Test
    void theStockOfASearchCountsTheOpenJobsWithItsWordsAsThePageFindsThem() {
        // Arrange: two open Java internships and a closed one
        String w = DbTestData.uniqueWord("stock");
        Job intern = job(w, "Java Developer Intern", "Spring Boot.");
        Job trainee = job(w, "Java Trainee", "Freshers welcome.");
        Job closed = job(w, "Java Intern (closed)", "Filled.");
        closed.close(Instant.now(), ClosedJobService.NOT_SEEN);
        jobs.saveAll(List.of(intern, trainee, closed));

        // Act + Assert: the search backlog's measure of what the catalogue already has
        assertThat(jobs.countOpenForSearch(w + " java internship")).isEqualTo(2);
        assertThat(jobs.countOpenForSearch(w + " trainee")).isEqualTo(2);              // trainee also finds the intern
        assertThat(jobs.countOpenForSearch(w + " java; spring")).isEqualTo(1);
        assertThat(jobs.countOpenForSearch(" ; ")).isZero();
    }

    @Test
    void everyWordMustBeFoundAndSignsBetweenWordsDoNotCount() {
        // Arrange
        AppUser asha = visitor(DbTestData.uniqueWord("search-signs"));
        String w = DbTestData.uniqueWord("yarrow");
        Job backend = job(w, "Backend Developer", "Elixir and Phoenix.");
        Job frontend = job(w, "Frontend Developer", "React and TypeScript.");
        jobs.saveAll(List.of(backend, frontend));

        // Act + Assert
        assertThat(titlesFor(asha, w + " elixir developer")).containsExactly(backend.getTitle());
        assertThat(titlesFor(asha, w + "; elixir, developer!!")).containsExactly(backend.getTitle());
        assertThat(titlesFor(asha, w + " a elixir developer")).containsExactly(backend.getTitle());   // "a" is no word
        assertThat(titlesFor(asha, w + " elixir rust")).isEmpty();
        assertThat(titlesFor(asha, w + " developers")).containsExactlyInAnyOrder(backend.getTitle(), frontend.getTitle());
    }

    @Test
    void theSynonymsFindTheOtherNamesOfAWordAndAShortNameOnlyAsAWholeWord() {
        // Arrange
        AppUser asha = visitor(DbTestData.uniqueWord("search-synonyms"));
        String w = DbTestData.uniqueWord("xenia");
        Job ml = job(w, "ML Engineer (Computer Vision)", "PyTorch.");
        Job machineLearning = job(w, "Machine Learning Engineer", "Models in production.");
        Job html = job(w, "HTML Developer", "HTML, CSS and XML.");
        Job graduate = job(w, "Graduate Engineer Trainee", "For the 2026 batch.");
        Job sde = job(w, "Software Development Engineer", "Backend services.");
        jobs.saveAll(List.of(ml, machineLearning, html, graduate, sde));

        // Act + Assert: ml finds machine learning and the word ML, never the ml inside html or xml
        assertThat(titlesFor(asha, w + " ml")).containsExactlyInAnyOrder(ml.getTitle(), machineLearning.getTitle());
        assertThat(titlesFor(asha, w + " machine learning")).containsExactlyInAnyOrder(ml.getTitle(), machineLearning.getTitle());
        assertThat(titlesFor(asha, w + " fresher")).containsExactly(graduate.getTitle());
        assertThat(titlesFor(asha, w + " sde")).containsExactly(sde.getTitle());
    }

    @Test
    void aShortWordMustStandAloneAndIsNotLookedForInTheDescription() {
        // Arrange
        AppUser asha = visitor(DbTestData.uniqueWord("search-short"));
        String w = DbTestData.uniqueWord("wisteria");
        Job hr = job(w, "HR Executive", "Hiring and payroll.");
        Job hrAdmin = job(w, "Executive - HR/Admin", "Office work.");
        Job sales = job(w, "Sales Executive", "Go through the leads, three calls an hour (hr).");
        Job ai = job(w, "AI/ML Engineer", "Models.");
        Job maintenance = job(w, "Maintenance Engineer", "Keep the plant running.");
        jobs.saveAll(List.of(hr, hrAdmin, sales, ai, maintenance));

        // Act + Assert
        assertThat(titlesFor(asha, w + " hr executive")).containsExactlyInAnyOrder(hr.getTitle(), hrAdmin.getTitle());
        assertThat(titlesFor(asha, w + " ai")).containsExactly(ai.getTitle());
    }

    @Test
    void internshipNeverFindsInternalInternationalOrInternetButFindsInternsAndInternships() {
        // Arrange: the reproduced case: "internship" listed every job that says internal, international or internet
        AppUser asha = visitor(DbTestData.uniqueWord("search-internal"));
        String w = DbTestData.uniqueWord("tansy");
        Job internal = job(w, "Internal Tools Engineer", "Build our internal platform.");
        Job international = job(w, "International Sales Manager", "Work with international clients over the internet.");
        Job intern = job(w, "Software Intern", "Learn with us.");
        Job inDescription = job(w, "Graduate Engineer", "A paid internship.\nApply by Friday.");
        Job interns = job(w, "Campus Hiring", "We take 20 interns every year (intern)");
        Job onALine = job(w, "Backend Engineer", "Role:\nIntern\nPune");
        // The reported case: an experienced job that only mentions interns is no internship
        Job seniorMentor = job(w, "Senior Java Developer", "You will mentor our interns.");
        Job yearsMentor = job(w, "Java Developer", "5+ years of Java. You will mentor our interns.");
        yearsMentor.setExpMinYears(5);
        jobs.saveAll(List.of(internal, international, intern, inDescription, interns, onALine, seniorMentor, yearsMentor));

        // Act + Assert
        List<String> expected = List.of(intern.getTitle(), inDescription.getTitle(), interns.getTitle(), onALine.getTitle());
        assertThat(titlesFor(asha, w + " internship")).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(titlesFor(asha, w + " intern")).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(titlesFor(asha, w + " interns")).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(titlesFor(asha, w + " internal")).containsExactly(internal.getTitle());
    }

    @Test
    void javaNeverFindsJavascriptAndReactStillFindsReactJs() {
        // Arrange
        AppUser asha = visitor(DbTestData.uniqueWord("search-java"));
        String w = DbTestData.uniqueWord("sorrel");
        Job javascript = job(w, "JavaScript Developer", "JavaScript and TypeScript.");
        Job lines = job(w, "Backend Engineer", "Skills:\nJava\nSpring Boot");
        Job signs = job(w, "Engineer II", "C++/Java/Go, java-based services");
        Job reactDotJs = job(w, "Frontend Engineer", "We use React.js daily.");
        Job reactJs = job(w, "UI Engineer", "ReactJS, Redux");
        Job reactor = job(w, "Plant Engineer", "Nuclear reactor operations.");
        jobs.saveAll(List.of(javascript, lines, signs, reactDotJs, reactJs, reactor));

        // Act + Assert
        assertThat(titlesFor(asha, w + " java")).containsExactlyInAnyOrder(lines.getTitle(), signs.getTitle());
        assertThat(titlesFor(asha, w + " javascript")).containsExactly(javascript.getTitle());
        assertThat(titlesFor(asha, w + " react")).containsExactlyInAnyOrder(reactDotJs.getTitle(), reactJs.getTitle());
    }

    @Test
    void aWordOnlyInTheDescriptionOrTheMatchedSkillsIsFound() {
        // Arrange
        AppUser asha = visitor(DbTestData.uniqueWord("search-description"));
        String w = DbTestData.uniqueWord("verbena");
        Job kafka = job(w, "Backend Engineer", "Event streaming with Kafka and Java.");
        Job other = job(w, "Platform Engineer", "Terraform.");
        jobs.saveAll(List.of(kafka, other));
        score(asha, other, 50, true, "java, kubernetes");

        // Act + Assert
        assertThat(titlesFor(asha, w + " kafka")).containsExactly(kafka.getTitle());
        assertThat(titlesFor(asha, w + " kubernetes")).containsExactly(other.getTitle());
    }

    @Test
    void aCityFindsTheJobsInItByAnyOfItsNamesButNotTheOnesThatOnlyMentionIt() {
        // Arrange
        AppUser asha = visitor(DbTestData.uniqueWord("search-city"));
        String w = DbTestData.uniqueWord("urtica");
        Job bengaluru = job(w, "Java Developer", "Hybrid.");
        bengaluru.setLocation("Bengaluru, Karnataka");
        Job pune = job(w, "Java Developer II", "Our offices: Pune, Bangalore and Hyderabad.");
        jobs.saveAll(List.of(bengaluru, pune));

        // Act + Assert
        assertThat(titlesFor(asha, w + " java bangalore")).containsExactly(bengaluru.getTitle());
    }

    @Test
    void wildcardsInTheSearchAreLiteral() {
        // Arrange
        AppUser asha = visitor(DbTestData.uniqueWord("search-wild"));
        String w = DbTestData.uniqueWord("tansy");
        Job underscore = job(w, "snake_case Developer", "Scala.");
        Job lookalike = job(w, "snakeXcase Developer", "Scala.");
        jobs.saveAll(List.of(underscore, lookalike));

        // Act + Assert: "_" is the character itself, not "any one character"; a lone "%" is no word at all
        assertThat(titlesFor(asha, w + " snake_case")).containsExactly(underscore.getTitle());
        assertThat(titlesFor(asha, w + " %")).hasSize(2);
    }

    @Test
    void theTitleMatchesComeFirstThenTheScoreOrTheDate() {
        // Arrange: the description match has the better score and is newer
        AppUser asha = visitor(DbTestData.uniqueWord("search-order"));
        String w = DbTestData.uniqueWord("sorrel");
        Job inTitle = DbTestData.job(w + " Kotlin Developer", "Acme", "greenhouse", 5);
        Job inDescription = DbTestData.job(w + " Mobile Engineer", "Acme", "greenhouse", 0);
        inDescription.setDescription("Android apps in Kotlin.");
        jobs.saveAll(List.of(inTitle, inDescription));
        score(asha, inTitle, 10, true, "");
        score(asha, inDescription, 90, true, "");

        // Act + Assert
        assertThat(titlesFor(asha, w + " kotlin", "score")).containsExactly(inTitle.getTitle(), inDescription.getTitle());
        assertThat(titlesFor(asha, w + " kotlin", "new")).containsExactly(inTitle.getTitle(), inDescription.getTitle());
        // without a title match, the score decides
        assertThat(titlesFor(asha, w, "score")).containsExactly(inDescription.getTitle(), inTitle.getTitle());
    }

    // ------------------------------------------------------------------ a search shows every matching job

    @Test
    void aSearchShowsEveryOpenJobThatHasTheWordsWhateverTheSkillScoreAndDateFilters() throws Exception {
        // Arrange: Match my skills is on (a new visitor's default); one job fits his skills, one is old and unscored
        AppUser asha = visitor(DbTestData.uniqueWord("search-every"));
        String w = DbTestData.uniqueWord("rocket");
        Job fits = DbTestData.job(w + " Java Intern", "Acme", "greenhouse", 0);
        Job old = DbTestData.job(w + " Java Trainee", w + " Beta", "lever", 40);
        jobs.saveAll(List.of(fits, old));
        score(asha, fits, 80, true, "java");

        // Act: the page's default filters: minimum score 40, found within 7 days, no mode (his switch)
        JsonNode every = jobsApi(asha, get("/api/jobs").param("q", w + " java internship").param("minScore", "40")
                .param("days", "7"));
        JsonNode mine = jobsApi(asha, get("/api/jobs").param("q", w + " java internship").param("minScore", "40")
                .param("days", "7").param("mode", "skills"));
        JsonNode noSearch = jobsApi(asha, get("/api/jobs").param("minScore", "40").param("days", "7"));

        // Assert: every match, best score first; "mode=skills" narrows to his skills; without a search his switch applies
        assertThat(titlesOf(every)).containsExactly(fits.getTitle(), old.getTitle());
        assertThat(every.path("skillMode").asBoolean()).isFalse();
        assertThat(every.path("searchTerms").path(1).path("word").asString()).isEqualTo("java");
        assertThat(every.path("searchTerms").path(2).path("alsoFinds").toString()).contains("intern", "trainee");
        assertThat(titlesOf(mine)).containsExactly(fits.getTitle());
        assertThat(mine.path("skillMode").asBoolean()).isTrue();
        assertThat(noSearch.path("skillMode").asBoolean()).isTrue();
    }

    @Test
    void aSearchKeepsThePlaceSwitchTheLocationTheCompanyAndTheSource() throws Exception {
        // Arrange
        AppUser asha = visitor(DbTestData.uniqueWord("search-choices"));
        String w = DbTestData.uniqueWord("quince");
        Job pune = DbTestData.job(w + " QA Engineer", w + " Alpha", "greenhouse", 0);
        Job mumbai = DbTestData.job(w + " QA Engineer", w + " Beta", "lever", 0);
        mumbai.setLocation("Mumbai, India");
        Job berlin = DbTestData.job(w + " QA Engineer", w + " Gamma", "greenhouse", 0);
        berlin.setLocation("Berlin, Germany");
        berlin.setOverseas(true);
        jobs.saveAll(List.of(pune, mumbai, berlin));
        String q = w + " tester";       // qa = tester, testing, quality assurance

        // Act + Assert: India is the default place
        assertThat(jobsApi(asha, get("/api/jobs").param("q", q)).path("total").asInt()).isEqualTo(2);
        assertThat(jobsApi(asha, get("/api/jobs").param("q", q).param("where", "all")).path("total").asInt()).isEqualTo(3);
        assertThat(titlesOf(jobsApi(asha, get("/api/jobs").param("q", q).param("location", "Bombay"))))
                .containsExactly(mumbai.getTitle());
        assertThat(jobsApi(asha, get("/api/jobs").param("q", q).param("company", w + " alpha")).path("items").path(0)
                .path("company").asString()).isEqualTo(w + " Alpha");
        assertThat(jobsApi(asha, get("/api/jobs").param("q", q).param("source", "lever")).path("total").asInt()).isEqualTo(1);
    }

    @Test
    void aSearchThatNamesACompanyShowsItsJobsFirstAndLeavesTheDescriptionsOut() throws Exception {
        // Arrange: the reported case: searching a company listed every job whose posting mentions the name
        AppUser asha = visitor(DbTestData.uniqueWord("search-company"));
        String w = DbTestData.uniqueWord("medlar");
        Job atCompany = DbTestData.job("Software Engineer", w + " Tech", "greenhouse", 3);
        Job inTitle = DbTestData.job(w + " Tech Support Analyst", "Beta Services", "lever", 0);
        Job mentions = DbTestData.job("Consultant", "Gamma Consulting", "lever", 0);
        mentions.setDescription("You will work with " + w + " Tech and other clients.");
        jobs.saveAll(List.of(atCompany, inTitle, mentions));

        // Act
        JsonNode page = jobsApi(asha, get("/api/jobs").param("q", w + " tech"));
        JsonNode withDescriptions = jobsApi(asha, get("/api/jobs").param("q", w + " tech").param("desc", "1"));

        // Assert: the company first, a title with the words next; a posting that only mentions it on request
        assertThat(titlesOf(page)).containsExactly(atCompany.getTitle(), inTitle.getTitle());
        assertThat(page.path("companyNamed").asBoolean()).isTrue();
        assertThat(page.path("descriptions").asBoolean()).isFalse();
        assertThat(titlesOf(withDescriptions)).containsExactly(atCompany.getTitle(), inTitle.getTitle(), mentions.getTitle());
        assertThat(withDescriptions.path("descriptions").asBoolean()).isTrue();
    }

    @Test
    void aSearchThatNamesNoCompanyStillFindsAWordOfTheDescription() throws Exception {
        // Arrange: "kotlin" is a skill named in a description: no company has that name
        AppUser asha = visitor(DbTestData.uniqueWord("search-desc"));
        String w = DbTestData.uniqueWord("rowan");
        Job mobile = job(w, "Mobile Engineer", "Android with Kotlin and Compose.");
        jobs.save(mobile);

        // Act
        JsonNode page = jobsApi(asha, get("/api/jobs").param("q", w + " kotlin"));

        // Assert
        assertThat(titlesOf(page)).containsExactly(mobile.getTitle());
        assertThat(page.path("companyNamed").asBoolean()).isFalse();
        assertThat(page.path("descriptions").asBoolean()).isTrue();
    }
}
