package com.jobhunter.matching;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.model.Job;
import com.jobhunter.model.Skill;
import com.jobhunter.repo.SkillRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserDetails;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;
import com.jobhunter.service.IngestService;
import com.jobhunter.source.RawJob;
import com.jobhunter.userdata.JobMatchRepository;

/**
 * GET / PUT /api/profile/preferences: every user reads and saves his own "What jobs do you want?"; the admin may name
 * another user with ?userId=; bad input gets a message; saving re-scores the user's jobs in the background.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:matching-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class PreferencesApiTest {

    private static final String URL = "/api/profile/preferences";
    /** How long the background re-score may take in a test. */
    private static final long WAIT_MS = 20_000;
    private static final AtomicInteger NEXT = new AtomicInteger();

    @Autowired WebApplicationContext context;
    @Autowired AppUserRepository userRepo;
    @Autowired SkillRepository skills;
    @Autowired IngestService ingest;
    @Autowired JobMatchRepository matches;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    /** A new enabled account saved straight in the database; every name is new, so tests never collide. */
    private AppUser account(UserRole role, String name) {
        AppUser u = new AppUser();
        u.setUsername(name + "-" + NEXT.incrementAndGet() + "-" + System.nanoTime() % 100000);
        u.setDisplayName(name);
        u.setRole(role);
        u.setCreatedAt(Instant.now());
        return userRepo.save(u);
    }

    private static RequestPostProcessor as(AppUser u) {
        return user(new AppUserDetails(u));
    }

    private ResultActions save(AppUser who, String json, String userIdParam) throws Exception {
        var request = put(URL).with(as(who)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json);
        if (userIdParam != null) request.param("userId", userIdParam);
        return mvc.perform(request);
    }

    @Test
    void aVisitorSavesHisPreferencesAndReadsThemBack() throws Exception {
        AppUser asha = account(UserRole.VISITOR, "asha");

        save(asha, """
                {"targetRoles": "Data Analyst,  data analyst , Business Analyst", "experienceLevel": "fresher",
                 "education": "B.Tech CSE", "avoidWords": "night shift", "jobTypes": ["FULL_TIME", "internship"]}""", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.targetRoles").value("Data Analyst, Business Analyst"))
                .andExpect(jsonPath("$.experienceLevel").value("FRESHER"))
                .andExpect(jsonPath("$.minExperience").value(0))
                .andExpect(jsonPath("$.maxExperience").value(1))
                .andExpect(jsonPath("$.rescoring").value(true));

        mvc.perform(get(URL).with(as(asha)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.targetRoles").value("Data Analyst, Business Analyst"))
                .andExpect(jsonPath("$.education").value("B.Tech CSE"))
                .andExpect(jsonPath("$.avoidWords").value("night shift"))
                .andExpect(jsonPath("$.jobTypes[0]").value("FULL_TIME"))
                .andExpect(jsonPath("$.jobTypes[1]").value("INTERNSHIP"))
                .andExpect(jsonPath("$.levels[0].name").value("INTERNSHIP"))
                .andExpect(jsonPath("$.rescoring").value(false));
    }

    @Test
    void aNewUserHasNoPreferencesAndFullTimeJobs() throws Exception {
        mvc.perform(get(URL).with(as(account(UserRole.VISITOR, "newbie"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.targetRoles").value(""))
                .andExpect(jsonPath("$.experienceLevel").value(""))
                .andExpect(jsonPath("$.jobTypes[0]").value("FULL_TIME"))
                .andExpect(jsonPath("$.defaultAvoidWords[0]").isNotEmpty());
    }

    @Test
    void aSeniorSeesTheDefaultWordsOfHisLevelWithoutTheSeniorPosts() throws Exception {
        AppUser senior = account(UserRole.VISITOR, "senior");

        save(senior, "{\"experienceLevel\": \"SENIOR\"}", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultAvoidWords").value(hasItem("sales")))
                .andExpect(jsonPath("$.defaultAvoidWords").value(not(hasItem("lead"))))
                .andExpect(jsonPath("$.defaultAvoidWords").value(not(hasItem("intern"))));
    }

    @Test
    void badPreferencesAreRefusedWithAMessage() throws Exception {
        AppUser bilal = account(UserRole.VISITOR, "bilal");

        save(bilal, "{\"experienceLevel\": \"GURU\"}", null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("Unknown experience level")));
        save(bilal, "{\"jobTypes\": []}", null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("at least one job type")));
        save(bilal, "{\"targetRoles\": \"a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11\"}", null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("Up to 10 target roles")));
    }

    @Test
    void controlCharactersAndItemsWithoutLettersAreCleanedAway() throws Exception {
        AppUser chandu = account(UserRole.VISITOR, "chandu");

        // JSON's \u0000 is a NUL byte, which PostgreSQL refuses in a text column; "+" and "!!" would match parts of words
        save(chandu, "{\"targetRoles\": \"Data\\u0000Analyst, +, !!, Café Manager\", \"education\": \"B.Tech\\u0007 CSE\"}", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.targetRoles").value("Data Analyst, Café Manager"))
                .andExpect(jsonPath("$.education").value("B.Tech CSE"));
    }

    @Test
    void aHugeListIsRefusedBeforeItIsRead() throws Exception {
        AppUser dev = account(UserRole.VISITOR, "dev");

        save(dev, "{\"avoidWords\": \"" + "a, ".repeat(5000) + "\"}", null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("Up to 15 words to avoid")));
    }

    @Test
    void theAdminAskingForAUserNobodyHasGetsNotFound() throws Exception {
        mvc.perform(get(URL).param("userId", "987654321").with(as(account(UserRole.ADMIN, "admin"))))
                .andExpect(status().isNotFound());
    }

    @Test
    void aVisitorsUserIdParameterIsIgnoredSoHeOnlyEverTouchesHisOwn() throws Exception {
        AppUser asha = account(UserRole.VISITOR, "asha");
        AppUser bilal = account(UserRole.VISITOR, "bilal");
        save(asha, "{\"targetRoles\": \"Teacher\"}", null).andExpect(status().isOk());

        mvc.perform(get(URL).param("userId", asha.getId().toString()).with(as(bilal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.targetRoles").value(""));
        save(bilal, "{\"targetRoles\": \"Chef\"}", asha.getId().toString()).andExpect(status().isOk());

        mvc.perform(get(URL).with(as(asha))).andExpect(jsonPath("$.targetRoles").value("Teacher"));
        mvc.perform(get(URL).with(as(bilal))).andExpect(jsonPath("$.targetRoles").value("Chef"));
    }

    @Test
    void theAdminMayReadAndSetAnotherUsersPreferences() throws Exception {
        AppUser admin = account(UserRole.ADMIN, "admin");
        AppUser asha = account(UserRole.VISITOR, "asha");
        save(asha, "{\"targetRoles\": \"Teacher\"}", null).andExpect(status().isOk());

        mvc.perform(get(URL).param("userId", asha.getId().toString()).with(as(admin)))
                .andExpect(jsonPath("$.targetRoles").value("Teacher"));
        save(admin, "{\"targetRoles\": \"School Teacher\"}", asha.getId().toString()).andExpect(status().isOk());
        save(admin, "{\"targetRoles\": \"Pilot\"}", "987654321").andExpect(status().isNotFound());

        mvc.perform(get(URL).with(as(asha))).andExpect(jsonPath("$.targetRoles").value("School Teacher"));
    }

    @Test
    void savingPreferencesRescoresHisJobsInTheBackground() throws Exception {
        AppUser analyst = account(UserRole.VISITOR, "analyst");
        for (String name : List.of("SQL", "Excel")) {
            Skill s = new Skill();
            s.setUserId(analyst.getId());
            s.setName(name);
            s.setKeyName(name.toLowerCase());
            s.setWeight(10);
            s.setCore(true);
            skills.save(s);
        }
        Job job = ingestDataAnalystJob();
        int before = scoreOf(analyst, job);

        save(analyst, "{\"targetRoles\": \"Data Analyst\"}", null).andExpect(status().isOk());   // answers at once

        long deadline = System.currentTimeMillis() + WAIT_MS;
        while (scoreOf(analyst, job) == before && System.currentTimeMillis() < deadline) Thread.sleep(100);
        assertThat(scoreOf(analyst, job)).isGreaterThan(before);
    }

    /** A new data analyst job, through the same door as every source: it is scored for every enabled user. */
    private Job ingestDataAnalystJob() {
        String url = "https://boards.example.com/acme/jobs/" + System.nanoTime();
        RawJob raw = RawJob.of("greenhouse").company("Acme").title("Data Analyst").location("Pune, India").url(url)
                .description("SQL and Excel reports for the sales team. 0-2 years of experience.").build();
        IngestService.Result result = ingest.ingest(List.of(raw));
        assertThat(result.added()).isEqualTo(1);
        return result.addedJobs().get(0);
    }

    private int scoreOf(AppUser user, Job job) {
        return matches.findByUserIdAndJobId(user.getId(), job.getId()).orElseThrow().getScore();
    }
}
