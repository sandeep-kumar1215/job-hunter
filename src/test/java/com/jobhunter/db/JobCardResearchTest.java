package com.jobhunter.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.Company;
import com.jobhunter.model.Job;
import com.jobhunter.model.ProfileSetting.JobType;
import com.jobhunter.model.Skill;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.repo.SkillRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.service.CompanyService;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/**
 * What the job cards show of the admin's company research (web.ApiController.view): the "Java fit" only to a user
 * with a Java-related skill, and the pay estimate never on an internship.
 */
class JobCardResearchTest extends AdminTestSupport {

    @Autowired JobRepository jobs;
    @Autowired CompanyRepository companies;
    @Autowired CompanyService companyService;
    @Autowired SkillRepository skills;

    private final List<Job> madeJobs = new ArrayList<>();
    private Company researched;

    @AfterEach
    void removeTheTestData() {
        jobs.deleteAll(madeJobs);
        if (researched != null) companies.delete(researched);
        companyService.reindex();
    }

    private AppUser userWithSkill(String username, String skill) {
        AppUser user = visitor(DbTestData.uniqueWord(username));
        Skill s = new Skill();
        s.setUserId(user.getId());
        s.setName(skill);
        s.setKeyName(skill.toLowerCase());
        s.setWeight(10);
        s.setCore(true);
        skills.save(s);
        return user;
    }

    private Job job(String title, String company, JobType type) {
        Job j = DbTestData.job(title, company, "greenhouse", 0);
        j.setJobType(type);
        Job saved = jobs.save(j);
        madeJobs.add(saved);
        return saved;
    }

    /** The cards of the user's search for this word, by title. */
    private List<JsonNode> cards(AppUser user, String word) throws Exception {
        String body = mvc.perform(get("/api/jobs").param("q", word).param("status", "ALL").param("mode", "all")
                .param("days", "0").with(as(user))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<JsonNode> items = new ArrayList<>();
        for (JsonNode item : Json.parse(body).path("items")) items.add(item);
        return items;
    }

    private static JsonNode card(List<JsonNode> cards, String title) {
        return cards.stream().filter(c -> c.path("title").asString().equals(title)).findFirst().orElseThrow();
    }

    /** Not sent, or sent as null. */
    private static boolean absent(JsonNode value) {
        return value.isMissingNode() || value.isNull();
    }

    @Test
    void theJavaFitGoesOnlyToJavaPeopleAndThePayEstimateNeverToAnInternship() throws Exception {
        // Arrange: a company of the research with its Java fit and SDE pay; a full-time job and an internship there
        String w = DbTestData.uniqueWord("ixora");
        Company c = new Company();
        c.setName(w + " Systems");
        c.setJavaFit("High");
        c.setSdeMinLpa(12.0);
        c.setSdeMaxLpa(20.0);
        researched = companies.save(c);
        companyService.reindex();
        Job fullTime = job(w + " Backend Developer", c.getName(), JobType.FULL_TIME);
        Job internship = job(w + " Software Intern", c.getName(), JobType.INTERNSHIP);
        AppUser javaPerson = userWithSkill("card-java", "Spring Boot");
        AppUser webPerson = userWithSkill("card-web", "JavaScript");

        // Act
        List<JsonNode> forJava = cards(javaPerson, w);
        List<JsonNode> forWeb = cards(webPerson, w);

        // Assert
        assertThat(card(forJava, fullTime.getTitle()).path("javaFit").asString()).isEqualTo("High");
        assertThat(card(forJava, fullTime.getTitle()).path("companyPay").asString()).contains("12").contains("20");
        assertThat(absent(card(forJava, internship.getTitle()).path("companyPay"))).isTrue();
        assertThat(absent(card(forWeb, fullTime.getTitle()).path("javaFit"))).isTrue();     // JavaScript is not Java
        assertThat(card(forWeb, fullTime.getTitle()).path("companyPay").asString()).contains("12");
    }
}
