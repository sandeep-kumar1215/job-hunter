package com.jobhunter.userdata;

import static com.jobhunter.userdata.TestData.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.model.Job;
import com.jobhunter.model.Skill;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.repo.SkillRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;

/**
 * One visitor never reads or changes another visitor's job status, notes, applications, skills or profile, even when
 * he names the other's ids; the admin can read anybody's data ("view as").
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:userdata-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class UserDataIsolationTest {

    @Autowired WebApplicationContext context;
    @Autowired AppUserRepository userRepo;
    @Autowired JobRepository jobs;
    @Autowired SkillRepository skills;
    MockMvc mvc;
    AppUser admin;
    AppUser asha;
    AppUser bilal;
    Job job;
    /** A title no other test uses, so a search finds only this test's job. */
    String title;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        admin = TestData.account(userRepo, UserRole.ADMIN, "admin");
        asha = TestData.account(userRepo, UserRole.VISITOR, "asha");
        bilal = TestData.account(userRepo, UserRole.VISITOR, "bilal");
        title = "Isolation Developer " + System.nanoTime();
        job = jobs.save(TestData.job("Acme", title, "Pune, India", "Java and Spring Boot. 2-4 years of experience."));
    }

    private void bilalAppliesWithNotes() throws Exception {
        mvc.perform(patch("/api/jobs/" + job.getId()).with(as(bilal)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPLIED\",\"notes\":\"Referral from Priya\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPLIED"))
                .andExpect(jsonPath("$.notes").value("Referral from Priya"));
    }

    @Test
    void aVisitorsStatusAndNotesAreInvisibleToAnotherVisitor() throws Exception {
        bilalAppliesWithNotes();

        mvc.perform(get("/api/jobs").param("status", "ALL").param("mode", "all").param("q", title).with(as(asha)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].status").value("NEW"))
                .andExpect(jsonPath("$.items[0].notes").isEmpty());
        mvc.perform(get("/api/jobs").param("status", "ALL").param("mode", "all").param("q", title).with(as(bilal)))
                .andExpect(jsonPath("$.items[0].status").value("APPLIED"))
                .andExpect(jsonPath("$.items[0].notes").value("Referral from Priya"));
    }

    @Test
    void aVisitorSeesOnlyHisOwnApplicationsEvenWhenHeAsksForAnotherUsers() throws Exception {
        bilalAppliesWithNotes();

        mvc.perform(get("/api/applications").with(as(asha)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/applications").param("userId", String.valueOf(bilal.getId())).with(as(asha)))
                .andExpect(jsonPath("$.total").value(0));          // ?userId= is ignored for a visitor
        mvc.perform(get("/api/applications").with(as(bilal)))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].events[0].kind").value("APPLIED"));
    }

    @Test
    void theAdminCanViewAnotherUsersApplicationsAndJobs() throws Exception {
        bilalAppliesWithNotes();

        mvc.perform(get("/api/applications").param("userId", String.valueOf(bilal.getId())).with(as(admin)))
                .andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/jobs").param("status", "ALL").param("mode", "all").param("q", title)
                        .param("userId", String.valueOf(bilal.getId())).with(as(admin)))
                .andExpect(jsonPath("$.items[0].status").value("APPLIED"));
        mvc.perform(get("/api/applications").with(as(admin)))
                .andExpect(jsonPath("$.total").value(0));          // his own list is still his own
    }

    @Test
    void aNoteOnTheTimelineStaysWithItsAuthor() throws Exception {
        mvc.perform(post("/api/applications/" + job.getId() + "/events").with(as(asha)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"APPLIED\",\"text\":\"Applied on the site\"}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/applications").with(as(asha))).andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/applications").with(as(bilal))).andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void aVisitorCannotChangeOrDeleteAnotherVisitorsSkill() throws Exception {
        Skill golang = new Skill();
        golang.setUserId(bilal.getId());
        golang.setName("Golang");
        golang.setKeyName("golang");
        golang.setWeight(12);
        golang.setCreatedAt(Instant.now());
        Long id = skills.save(golang).getId();

        mvc.perform(patch("/api/skills/" + id).with(as(asha)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"weight\":1}"))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/skills/" + id).with(as(asha)).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/skills").param("userId", String.valueOf(bilal.getId())).with(as(asha)))
                .andExpect(jsonPath("$[*].name", not(hasItem("Golang"))));
        assertThat(skills.findById(id)).get().extracting(Skill::getWeight).isEqualTo(12);
    }

    @Test
    void aVisitorsSkillsAndProfileAreHisOwn() throws Exception {
        mvc.perform(post("/api/skills").with(as(bilal)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Kotlin\",\"weight\":12}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rescoring").value(true));
        mvc.perform(put("/api/profile").with(as(bilal)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"minExperience\":7,\"maxExperience\":9}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/skills").with(as(asha))).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/profile").with(as(asha))).andExpect(jsonPath("$.minExperience").value(0));
        mvc.perform(get("/api/skills").with(as(bilal))).andExpect(jsonPath("$[0].name").value("Kotlin"));
        mvc.perform(get("/api/profile").with(as(bilal))).andExpect(jsonPath("$.minExperience").value(7));
    }

    @Test
    void aJobThatDoesNotExistIsNotFound() throws Exception {
        mvc.perform(patch("/api/jobs/987654321").with(as(asha)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"SAVED\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/applications/987654321/events").with(as(asha)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"kind\":\"NOTE\",\"text\":\"x\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void aVisitorsStatusShowsHisOwnCountsAndNoSourceInternals() throws Exception {
        bilalAppliesWithNotes();

        mvc.perform(get("/api/status").with(as(bilal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.byStatus.APPLIED").value(1))
                .andExpect(jsonPath("$.current").doesNotExist())
                .andExpect(jsonPath("$.users").doesNotExist())
                .andExpect(jsonPath("$.sources[0].message").doesNotExist());
        mvc.perform(get("/api/status").with(as(asha)))
                .andExpect(jsonPath("$.byStatus.APPLIED").value(0));
        mvc.perform(get("/api/status").with(as(admin)))
                .andExpect(jsonPath("$.users").isNumber());
    }
}
