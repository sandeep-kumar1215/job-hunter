package com.jobhunter.db;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.admin.SiteSettingsService;
import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;

/**
 * The Location filter of the Jobs page with the admin's own city list (Admin → Settings → Cities): the other names
 * he types find the city's jobs (Bangalore and Bengalooru find Bengaluru), and a city he adds works like the others.
 * The list goes back to the default after every test.
 */
class AdminCitiesLocationFilterTest extends AdminTestSupport {

    @Autowired JobRepository jobs;
    @Autowired SiteSettingsService siteSettings;

    @AfterEach
    void defaultCitiesAgain() {
        siteSettings.changeCities(null);
    }

    private ResultActions jobsIn(AppUser user, String word, String location) throws Exception {
        return mvc.perform(get("/api/jobs").param("q", word).param("mode", "all").param("days", "0").param("where", "all")
                .param("location", location).with(as(user)));
    }

    private static Job at(String word, String location) {
        Job job = DbTestData.job(word + " Java Developer", "Citico", "greenhouse", 0);
        job.setLocation(location);
        return job;
    }

    @Test
    void theAdminsOtherNamesFindTheCitysJobsAndANewCityWorks() throws Exception {
        // Arrange: the admin's list, and one job per place
        siteSettings.changeCities("Bengaluru = Bangalore, Bengalooru\nMysuru = Mysore");
        AppUser user = visitor(DbTestData.uniqueWord("cities"));
        String word = DbTestData.uniqueWord("oryx");
        jobs.saveAll(List.of(at(word, "Bangalore, Karnataka"), at(word, "Bengaluru"), at(word, "Bengalooru (Hybrid)"),
                at(word, "Mysore, Karnataka"), at(word, "Mysuru"), at(word, "Pune, India")));

        // Act + Assert: every name of Bengaluru finds its three jobs; Mysore is the new city Mysuru
        jobsIn(user, word, "Bangalore").andExpect(status().isOk())
                .andExpect(jsonPath("$.location").value("Bengaluru"))
                .andExpect(jsonPath("$.locationNames.length()").value(3))
                .andExpect(jsonPath("$.total").value(3));
        jobsIn(user, word, "bengalooru").andExpect(jsonPath("$.total").value(3));
        jobsIn(user, word, "mysore").andExpect(jsonPath("$.location").value("Mysuru"))
                .andExpect(jsonPath("$.total").value(2));
        jobsIn(user, word, "Pune").andExpect(jsonPath("$.total").value(1));        // not in his list: as typed
    }

    @Test
    void withTheDefaultListBengalooruIsSearchedAsTyped() throws Exception {
        // Arrange
        AppUser user = visitor(DbTestData.uniqueWord("cities"));
        String word = DbTestData.uniqueWord("oryx");
        jobs.saveAll(List.of(at(word, "Bangalore"), at(word, "Bengaluru"), at(word, "Bengalooru")));

        // Act + Assert: today's list knows Bangalore, not Bengalooru
        jobsIn(user, word, "Bangalore").andExpect(jsonPath("$.total").value(2));
        jobsIn(user, word, "Bengalooru").andExpect(jsonPath("$.location").value("bengalooru"))
                .andExpect(jsonPath("$.total").value(1));
    }
}
