package com.jobhunter.savedsearch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.model.Job;
import com.jobhunter.model.ProfileSetting;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserDetails;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;
import com.jobhunter.util.Json;
import com.jobhunter.web.AdminDoesNotApplyException;

import tools.jackson.databind.JsonNode;

/**
 * Saved searches with in-app alerts: a job seeker saves the Jobs page's filters, renames and deletes them, and sees how
 * many open jobs arrived for each since he last looked; the count uses the Jobs page's own query (synonyms, Where,
 * Experience). Nobody sees another user's saved searches, and the admin, who does not look for jobs, cannot make any.
 * Every test uses its own made-up word, so jobs of the other tests never count.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:saved-searches-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class SavedSearchesTest {

    private static final String API = "/api/saved-searches";
    private static final AtomicInteger NEXT = new AtomicInteger();
    /** Hashed once (BCrypt is slow on purpose). */
    private static final String PASSWORD_HASH = new BCryptPasswordEncoder().encode("correct-horse-7");

    @Autowired WebApplicationContext context;
    @Autowired AppUserRepository users;
    @Autowired JobRepository jobs;
    @Autowired SavedSearchRepository savedSearches;
    MockMvc mvc;
    AppUser asha;
    AppUser bilal;
    AppUser admin;
    /** A made-up word only this test's jobs have ("zorbbcdhafe"). */
    String word;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        asha = account(UserRole.VISITOR, "asha");
        bilal = account(UserRole.VISITOR, "bilal");
        admin = account(UserRole.ADMIN, "admin");
        word = uniqueWord();
    }

    // ------------------------------------------------------------------ create, list, rename, delete

    @Test
    void aVisitorSavesASearchAndSeesItInHisList() throws Exception {
        // Act
        saveAs(asha, "{\"name\":\"Java in Pune\",\"q\":\"java developer\",\"where\":\"remote\",\"exp\":\"0-1\","
                + "\"type\":\"full_time\",\"loc\":\"Pune\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Java in Pune"))
                .andExpect(jsonPath("$.newCount").value(0));

        // Assert
        mvc.perform(get(API).with(as(asha)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.limit").value(SavedSearchService.MAX_PER_USER))
                .andExpect(jsonPath("$.items[0].q").value("java developer"))
                .andExpect(jsonPath("$.items[0].where").value("remote"))
                .andExpect(jsonPath("$.items[0].exp").value("0-1"))
                .andExpect(jsonPath("$.items[0].type").value("full_time"))
                .andExpect(jsonPath("$.items[0].loc").value("Pune"))
                .andExpect(jsonPath("$.items[0].notify").value(false))
                .andExpect(jsonPath("$.items[0].summary").value("“java developer” · Remote · Fresher (0–1 yr) · Full-time · Pune"))
                .andExpect(jsonPath("$.items[0].jobsLink")
                        .value("/jobs?q=java+developer&where=remote&loc=Pune&exp=0-1&type=full_time&sort=new"));
    }

    @Test
    void aSearchSavedWithoutANameIsNamedAfterItsWords() throws Exception {
        saveAs(asha, "{\"q\":\"  data analyst  \",\"notify\":true}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("data analyst"))
                .andExpect(jsonPath("$.notify").value(true));
    }

    @Test
    void aSearchWithoutWordsIsNamedAfterItsFiltersAndOpensEveryDateAndScore() throws Exception {
        saveAs(asha, "{\"exp\":\"intern\",\"company\":[\"Acme\"]}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("India · Internship · Acme"))
                .andExpect(jsonPath("$.jobsLink").value("/jobs?exp=intern&company=Acme&label=Acme&days=0&min=0&sort=new"));
    }

    @Test
    void aVisitorRenamesHisSavedSearch() throws Exception {
        long id = idOf(saveAs(asha, "{\"q\":\"java\"}"));

        mvc.perform(patch(API + "/" + id).with(as(asha)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Java jobs\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Java jobs"));

        assertThat(savedSearches.findById(id).orElseThrow().getName()).isEqualTo("Java jobs");
    }

    @Test
    void anEmptyOrTooLongNameIsRefused() throws Exception {
        long id = idOf(saveAs(asha, "{\"q\":\"java\"}"));

        rename(asha, id, "   ").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Give the saved search a name"));
        rename(asha, id, "x".repeat(SavedSearch.MAX_NAME + 1)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("The name must be at most 60 characters"));
    }

    @Test
    void aVisitorDeletesHisSavedSearch() throws Exception {
        long id = idOf(saveAs(asha, "{\"q\":\"java\"}"));

        mvc.perform(delete(API + "/" + id).with(as(asha)).with(csrf())).andExpect(status().isNoContent());

        assertThat(savedSearches.findById(id)).isEmpty();
        mvc.perform(get(API).with(as(asha))).andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    void aVisitorCanKeepAtMostTwentySavedSearches() throws Exception {
        for (int i = 0; i < SavedSearchService.MAX_PER_USER; i++) {
            saveAs(asha, "{\"q\":\"skill" + (char) ('a' + i) + "\"}").andExpect(status().isCreated());
        }

        saveAs(asha, "{\"q\":\"one more\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("at most 20 saved searches")));
        assertThat(savedSearches.countByUserId(asha.getId())).isEqualTo(SavedSearchService.MAX_PER_USER);
    }

    @Test
    void theSameFiltersCannotBeSavedTwice() throws Exception {
        saveAs(asha, "{\"name\":\"Mine\",\"q\":\"Java\",\"where\":\"remote\"}").andExpect(status().isCreated());

        saveAs(asha, "{\"q\":\"java\",\"where\":\"REMOTE\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("You saved this search already, as \"Mine\""));
    }

    // ------------------------------------------------------------------ the same rules as GET /api/jobs

    @Test
    void badFilterValuesAreRefusedWithTheMessagesOfTheJobsPage() throws Exception {
        assertSameRefusal("exp", "10-20");
        assertSameRefusal("type", "freelance");
        assertSameRefusal("where", "mars");
        assertThat(savedSearches.countByUserId(asha.getId())).isZero();
    }

    @Test
    void aSearchLongerThanTheSearchBoxAllowsIsRefused() throws Exception {
        saveAs(asha, "{\"q\":\"" + "a".repeat(SavedSearch.MAX_TEXT + 1) + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("q must be at most 100 characters"));
    }

    // ------------------------------------------------------------------ who may do what

    @Test
    void aVisitorNeverSeesOrChangesAnotherVisitorsSavedSearches() throws Exception {
        long ashas = idOf(saveAs(asha, "{\"name\":\"Asha's search\",\"q\":\"java\"}"));

        mvc.perform(get(API).with(as(bilal))).andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(get(API).param("userId", String.valueOf(asha.getId())).with(as(bilal)))
                .andExpect(jsonPath("$.items", hasSize(0)));            // ?userId= is for the admin only
        rename(bilal, ashas, "Taken").andExpect(status().isNotFound());
        mvc.perform(post(API + "/" + ashas + "/seen").with(as(bilal)).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(delete(API + "/" + ashas).with(as(bilal)).with(csrf())).andExpect(status().isNotFound());

        SavedSearch still = savedSearches.findById(ashas).orElseThrow();
        assertThat(still.getName()).isEqualTo("Asha's search");
        assertThat(still.getLastSeenAt()).isNull();
    }

    @Test
    void theAdminCannotSaveRenameOrDeleteSavedSearches() throws Exception {
        long ashas = idOf(saveAs(asha, "{\"q\":\"java\"}"));

        saveAs(admin, "{\"q\":\"java\"}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(AdminDoesNotApplyException.MESSAGE));
        rename(admin, ashas, "Admin's").andExpect(status().isForbidden());
        mvc.perform(post(API + "/" + ashas + "/seen").with(as(admin)).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(delete(API + "/" + ashas).with(as(admin)).with(csrf())).andExpect(status().isForbidden());

        assertThat(savedSearches.countByUserId(admin.getId())).isZero();
        assertThat(savedSearches.findById(ashas)).isPresent();
    }

    @Test
    void theAdminReadsAVisitorsSavedSearchesOnlyThroughViewAs() throws Exception {
        saveAs(asha, "{\"q\":\"java\"}");

        mvc.perform(get(API).with(as(admin))).andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(get(API).param("userId", String.valueOf(asha.getId())).with(as(admin)))
                .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    void nobodySignedInGetsNoSavedSearches() throws Exception {
        mvc.perform(get(API)).andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------------ "N new"

    @Test
    void onlyJobsFirstSeenAfterTheSearchWasSavedCountAsNew() throws Exception {
        long id = idOf(saveAs(asha, "{\"q\":\"" + word + "\"}"));
        Instant saved = backdate(id, 2);
        addJob(word + " Developer", saved.minus(1, ChronoUnit.HOURS));            // older than the search
        addJob(word + " Engineer", saved.plus(1, ChronoUnit.HOURS));
        addJob(word + " Analyst", saved.plus(90, ChronoUnit.MINUTES));
        addJob("Unrelated Engineer", saved.plus(1, ChronoUnit.HOURS));          // other words

        assertNewCount(asha, 2);
    }

    @Test
    void theNewCountFindsTheSynonymsOfTheSearchWords() throws Exception {
        long id = idOf(saveAs(asha, "{\"q\":\"" + word + " intern\"}"));
        Instant saved = backdate(id, 2);
        addJob(word + " Internship", saved.plus(1, ChronoUnit.HOURS));             // intern = internship
        addJob(word + " Trainee", saved.plus(1, ChronoUnit.HOURS));                // intern = trainee
        addJob(word + " Senior Manager", saved.plus(1, ChronoUnit.HOURS));         // no intern word

        assertNewCount(asha, 2);
    }

    @Test
    void theNewCountKeepsToTheWhereSwitch() throws Exception {
        long id = idOf(saveAs(asha, "{\"q\":\"" + word + "\",\"where\":\"remote\"}"));
        Instant saved = backdate(id, 2);
        Job remote = job(word + " Remote Developer", saved.plus(1, ChronoUnit.HOURS));
        remote.setRemote(true);
        jobs.save(remote);
        addJob(word + " Office Developer", saved.plus(1, ChronoUnit.HOURS));

        assertNewCount(asha, 1);
    }

    @Test
    void theNewCountKeepsToTheExperienceFilter() throws Exception {
        long id = idOf(saveAs(asha, "{\"q\":\"" + word + "\",\"exp\":\"3-5\"}"));
        Instant saved = backdate(id, 2);
        jobs.save(jobWithYears(word + " Lead", saved, 4, 6));
        jobs.save(jobWithYears(word + " Principal", saved, 10, null));
        Job internship = job(word + " Summer", saved.plus(1, ChronoUnit.HOURS));
        internship.setJobType(ProfileSetting.JobType.INTERNSHIP);
        jobs.save(internship);

        assertNewCount(asha, 1);
    }

    @Test
    void openingASavedSearchMarksItSeenAndItsNewCountStartsAgain() throws Exception {
        long id = idOf(saveAs(asha, "{\"q\":\"" + word + "\"}"));
        Instant saved = backdate(id, 2);
        addJob(word + " Developer", saved.plus(1, ChronoUnit.HOURS));
        assertNewCount(asha, 1);

        mvc.perform(post(API + "/" + id + "/seen").with(as(asha)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.newCount").value(0));

        assertNewCount(asha, 0);
        addJob(word + " Tester", Instant.now().plus(1, ChronoUnit.MINUTES));       // arrives after the look
        assertNewCount(asha, 1);
    }

    @Test
    void anotherVisitorsNewCountIsHisOwn() throws Exception {
        long ashas = idOf(saveAs(asha, "{\"q\":\"" + word + "\"}"));
        long bilals = idOf(saveAs(bilal, "{\"q\":\"" + word + "\"}"));
        Instant saved = backdate(ashas, 2);
        backdate(bilals, 2);
        addJob(word + " Developer", saved.plus(1, ChronoUnit.HOURS));

        mvc.perform(post(API + "/" + ashas + "/seen").with(as(asha)).with(csrf())).andExpect(status().isOk());

        assertNewCount(asha, 0);
        assertNewCount(bilal, 1);
    }

    // ------------------------------------------------------------------ the pages

    @Test
    void theJobsPageOffersSaveThisSearchToAVisitor() throws Exception {
        mvc.perform(get("/jobs").with(as(asha)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"saveSearchBtn\"")))
                .andExpect(content().string(containsString("id=\"saveSearchForm\"")))
                .andExpect(content().string(containsString("/js/parts/save-search.js")));
    }

    @Test
    void theAdminsJobListHasNoSaveThisSearch() throws Exception {
        mvc.perform(get("/admin/jobs").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("id=\"saveSearchBtn\""))))
                .andExpect(content().string(not(containsString("id=\"navSearches\""))));
    }

    @Test
    void theHomePageHasTheSavedSearchesCardAndTheMenuItsBadge() throws Exception {
        mvc.perform(get("/home").with(as(asha)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Your saved searches")))
                .andExpect(content().string(containsString("id=\"savedSearchList\"")))
                .andExpect(content().string(containsString("id=\"navSearches\"")))
                .andExpect(content().string(containsString("/css/saved-searches.css")));
    }

    // ------------------------------------------------------------------ helpers

    private void assertSameRefusal(String parameter, String value) throws Exception {
        MvcResult jobsPage = mvc.perform(get("/api/jobs").param(parameter, value).with(as(asha)))
                .andExpect(status().isBadRequest()).andReturn();
        String expected = Json.parse(jobsPage.getResponse().getContentAsString()).get("error").asString();

        saveAs(asha, "{\"" + parameter + "\":\"" + value + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(expected));
    }

    private void assertNewCount(AppUser who, long expected) throws Exception {
        mvc.perform(get(API).with(as(who)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].newCount").value(expected))
                .andExpect(jsonPath("$.totalNew").value(expected));
    }

    private ResultActions saveAs(AppUser who, String body) throws Exception {
        return mvc.perform(post(API).with(as(who)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions rename(AppUser who, long id, String name) throws Exception {
        return mvc.perform(patch(API + "/" + id).with(as(who)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(Json.write(Map.of("name", name))));
    }

    private long idOf(ResultActions saved) throws Exception {
        JsonNode body = Json.parse(saved.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        return body.get("id").asLong();
    }

    /** Moves the search's saving this many hours back, so jobs can arrive before and after it; returns that time. */
    private Instant backdate(long id, int hours) {
        SavedSearch saved = savedSearches.findById(id).orElseThrow();
        Instant earlier = Instant.now().truncatedTo(ChronoUnit.MILLIS).minus(hours, ChronoUnit.HOURS);
        saved.setCreatedAt(earlier);
        savedSearches.save(saved);
        return earlier;
    }

    private void addJob(String title, Instant firstSeen) {
        jobs.save(job(title, firstSeen));
    }

    private Job jobWithYears(String title, Instant saved, Integer minYears, Integer maxYears) {
        Job j = job(title, saved.plus(1, ChronoUnit.HOURS));
        j.setExpMinYears(minYears);
        j.setExpMaxYears(maxYears);
        j.setJobType(ProfileSetting.JobType.FULL_TIME);
        return j;
    }

    /** A job in Pune, India (the Where switch's default list), first seen at the given time. */
    private static Job job(String title, Instant firstSeen) {
        Job j = new Job();
        int n = NEXT.incrementAndGet();
        j.setDedupeKey("saved-search-test|" + title + "|" + n + "|" + System.nanoTime());
        j.setSource("greenhouse");
        j.setCompany("Acme " + n);
        j.setTitle(title);
        j.setLocation("Pune, India");
        j.setDescription("A job of the saved searches test.");
        j.setUrl("https://boards.example.com/acme/jobs/" + n);
        j.setFirstSeen(firstSeen);
        j.setLastSeen(firstSeen);
        return j;
    }

    private AppUser account(UserRole role, String name) {
        AppUser u = new AppUser();
        u.setUsername(name + "-" + NEXT.incrementAndGet() + "-" + System.nanoTime() % 100000);
        u.setDisplayName(name);
        u.setPasswordHash(PASSWORD_HASH);
        u.setRole(role);
        u.setCreatedAt(Instant.now());
        return users.save(u);
    }

    private static RequestPostProcessor as(AppUser u) {
        return user(new AppUserDetails(u));
    }

    /** "zorb" and the counter's digits as letters ("zorbbcd..."): a word no job of another test has. */
    private static String uniqueWord() {
        String digits = String.valueOf(NEXT.incrementAndGet() * 7919L + System.nanoTime() % 1_000_000);
        StringBuilder word = new StringBuilder("zorb");
        for (char digit : digits.toCharArray()) word.append((char) ('a' + (digit - '0')));
        return word.toString();
    }
}
