package com.jobhunter.matching;

import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.security.AppUser;
import com.jobhunter.util.Json;

/**
 * "Where I want to work" in the job preferences (GET / PUT /api/profile/preferences): India is always included and
 * comes first; the choices are the admin's regions in his order; a save keeps the regions he picked in that order
 * and refuses an unknown one; a save without regions keeps them.
 */
class WorkRegionsPreferencesTest extends AdminTestSupport {

    private static final String URL = "/api/profile/preferences";

    private ResultActions save(AppUser who, Map<String, Object> body) throws Exception {
        return mvc.perform(put(URL).with(as(who)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(Json.write(body)));
    }

    @Test
    void aNewUserWorksInIndiaAndSeesTheRegionsHeCanAdd() throws Exception {
        mvc.perform(get(URL).with(as(visitor("regions-prefs-new"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.regions.length()").value(1))
                .andExpect(jsonPath("$.regions[0]").value("india"))
                .andExpect(jsonPath("$.regionOptions.length()").value(5))
                .andExpect(jsonPath("$.regionOptions[0].key").value("india"))
                .andExpect(jsonPath("$.regionOptions[0].label").value("India"))
                .andExpect(jsonPath("$.regionOptions[1].key").value("europe"))
                .andExpect(jsonPath("$.regionOptions[3].label").value("Middle East"))
                .andExpect(jsonPath("$.regionOptions[4].key").value("japan"));
    }

    @Test
    void heSavesHisRegionsAndTheyComeBackInTheAdminsOrderWithIndiaFirst() throws Exception {
        AppUser student = visitor("regions-prefs-student");

        save(student, Map.of("regions", List.of("japan", " EUROPE ", "india", "japan")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.regions.length()").value(3))
                .andExpect(jsonPath("$.regions[0]").value("india"))
                .andExpect(jsonPath("$.regions[1]").value("europe"))
                .andExpect(jsonPath("$.regions[2]").value("japan"));

        // a save of the other preferences only keeps them
        save(student, Map.of("targetRoles", "Data Analyst"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.regions.length()").value(3));
        // and an empty list is India only again
        save(student, Map.of("regions", List.of()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.regions.length()").value(1));
    }

    @Test
    void anUnknownRegionIsRefusedWithTheChoices() throws Exception {
        save(visitor("regions-prefs-mars"), Map.of("regions", List.of("mars")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(startsWith("Unknown region \"mars\": pick from India, Europe, USA, "
                        + "Middle East, Japan")));
    }
}
