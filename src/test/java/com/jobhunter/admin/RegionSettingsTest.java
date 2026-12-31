package com.jobhunter.admin;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.hamcrest.Matchers.startsWith;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.jobhunter.security.AppUser;
import com.jobhunter.service.Regions;
import com.jobhunter.service.SettingsStore;
import com.jobhunter.util.Json;

/**
 * Admin → Settings → Regions (RegionSettingsService): the defaults are Europe, USA, Middle East and Japan; the Jobs
 * page's switch lists India first, then Remote, the regions in the admin's order, then All (GET /api/site/regions);
 * a saved list applies at once, also to ?where= of the Jobs list; every box is checked and the message names the
 * line; only the admin may read or change the box, and only with the CSRF token. The defaults come back after every test.
 */
class RegionSettingsTest extends AdminTestSupport {

    private static final String ADMIN_API = "/api/admin/regions";
    private static final String SWITCH_API = "/api/site/regions";

    @Autowired RegionSettingsService regionSettings;
    @Autowired SettingsStore store;

    @AfterEach
    void defaultsAgain() {
        regionSettings.changeRegions(null);
    }

    private ResultActions save(AppUser who, String regions) throws Exception {
        return mvc.perform(put(ADMIN_API).with(as(who)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(Json.write(Map.of("regions", regions))));
    }

    @Test
    void theSwitchListsIndiaRemoteTheDefaultRegionsAndAllInThatOrder() throws Exception {
        mvc.perform(get(SWITCH_API).with(as(visitor("regions-switch-visitor"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(7))
                .andExpect(jsonPath("$[0].key").value("india")).andExpect(jsonPath("$[0].label").value("India"))
                .andExpect(jsonPath("$[1].key").value("remote")).andExpect(jsonPath("$[1].label").value("Remote"))
                .andExpect(jsonPath("$[2].key").value("europe")).andExpect(jsonPath("$[2].label").value("Europe"))
                .andExpect(jsonPath("$[3].key").value("usa")).andExpect(jsonPath("$[3].label").value("USA"))
                .andExpect(jsonPath("$[4].key").value("middle-east")).andExpect(jsonPath("$[4].label").value("Middle East"))
                .andExpect(jsonPath("$[5].key").value("japan")).andExpect(jsonPath("$[5].label").value("Japan"))
                .andExpect(jsonPath("$[6].key").value("all")).andExpect(jsonPath("$[6].label").value("All"));
        mvc.perform(get(SWITCH_API).with(as(admin))).andExpect(status().isOk());
    }

    @Test
    void theSwitchNeedsASignIn() throws Exception {
        mvc.perform(get(SWITCH_API)).andExpect(status().isUnauthorized());
    }

    @Test
    void onlyTheAdminReadsAndChangesTheRegionsAndOnlyWithTheCsrfToken() throws Exception {
        AppUser visitor = visitor("regions-visitor");

        mvc.perform(get(ADMIN_API).with(as(visitor))).andExpect(status().isForbidden());
        save(visitor, "Japan = Tokyo").andExpect(status().isForbidden());
        mvc.perform(put(ADMIN_API).with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                        .content(Json.write(Map.of("regions", "Japan = Tokyo"))))
                .andExpect(status().isForbidden());                         // no CSRF token

        assertThat(Regions.keys()).containsExactly("europe", "usa", "middle-east", "japan");
        assertThat(store.get(RegionSettingsService.REGIONS)).isEmpty();
    }

    @Test
    void theAdminsCardShowsTheDefaultsAndTheLimits() throws Exception {
        mvc.perform(get(ADMIN_API).with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.regions").value(Regions.DEFAULT_LINES))
                .andExpect(jsonPath("$.defaultRegions").value(Regions.DEFAULT_LINES))
                .andExpect(jsonPath("$.list[2].key").value("middle-east"))
                .andExpect(jsonPath("$.list[2].places[1]").value("UAE"))
                .andExpect(jsonPath("$.switchOptions[0].key").value("india"))
                .andExpect(jsonPath("$.limits.regions").value(Regions.MAX_REGIONS));
    }

    @Test
    void theAdminsRegionsApplyAtOnceInHisOrder() throws Exception {
        // Act
        save(admin, "Japan = Tokyo, Osaka\n  Asia  Pacific = Singapore, Sydney \nEurope = London, Berlin")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.regions").value("Japan = Tokyo, Osaka\nAsia Pacific = Singapore, Sydney\nEurope = London, Berlin"));

        // Assert: the switch, the classifier and the Jobs list's ?where= use them
        mvc.perform(get(SWITCH_API).with(as(admin)))
                .andExpect(jsonPath("$.length()").value(6))
                .andExpect(jsonPath("$[2].key").value("japan"))
                .andExpect(jsonPath("$[3].key").value("asia-pacific"))
                .andExpect(jsonPath("$[3].label").value("Asia Pacific"))
                .andExpect(jsonPath("$[4].key").value("europe"))
                .andExpect(jsonPath("$[5].key").value("all"));
        assertThat(Regions.regionOf("Singapore", true)).isEqualTo("asia-pacific");
        assertThat(Regions.regionOf("New York", true)).isNull();
        AppUser visitor = visitor("regions-where-visitor");
        mvc.perform(get("/api/jobs").param("where", "asia-pacific").with(as(visitor)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.where").value("asia-pacific"));
        mvc.perform(get("/api/jobs").param("where", "usa").with(as(visitor)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("where must be india, remote, international, all or a region: "
                        + "japan, asia-pacific, europe"));
        assertThat(store.get(RegionSettingsService.REGIONS)).isPresent();
    }

    @Test
    void anEmptyBoxOrTheDefaultListSavesNothing() throws Exception {
        save(admin, "Japan = Tokyo").andExpect(status().isOk());

        save(admin, " \n ").andExpect(status().isOk()).andExpect(jsonPath("$.regions").value(Regions.DEFAULT_LINES));
        assertThat(store.get(RegionSettingsService.REGIONS)).isEmpty();
        save(admin, Regions.DEFAULT_LINES).andExpect(status().isOk());
        assertThat(store.get(RegionSettingsService.REGIONS)).isEmpty();
        assertThat(Regions.keys()).containsExactly("europe", "usa", "middle-east", "japan");
    }

    @Test
    void aWrongBoxIsRefusedNamingTheLineAndChangesNothing() throws Exception {
        save(admin, "Europe = London\nIndia = Mumbai").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(startsWith("Regions · Line 2: \"India\" is a list of the Jobs page")));
        save(admin, "Europe = London, Dubai\nGulf = Dubai").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Regions · Line 2: \"Dubai\" is in Europe already: a place belongs to one region"));
        save(admin, "Remote = Anywhere").andExpect(status().isBadRequest());
        save(admin, "Europe = <b>London</b>").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(startsWith("Regions · Line 1:")));
        save(admin, "Europe = " + "x".repeat(41)).andExpect(status().isBadRequest());
        StringBuilder thirteen = new StringBuilder();
        for (int i = 1; i <= 13; i++) thirteen.append("Region").append((char) ('A' + i)).append(" = Place").append(i).append('\n');
        save(admin, thirteen.toString()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Regions · At most 12 regions, one per line"));

        assertThat(Regions.keys()).containsExactly("europe", "usa", "middle-east", "japan");
        assertThat(store.get(RegionSettingsService.REGIONS)).isEmpty();
    }

    @Test
    void theAdminChoosesTheRegionsWhoseEveryJobIsKeptByTheirNames() throws Exception {
        try {
            mvc.perform(get(ADMIN_API).with(as(admin))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.keepEveryJob").value("Middle East, Japan"))
                    .andExpect(jsonPath("$.defaultKeepEveryJob").value("Middle East, Japan"));
            mvc.perform(put(ADMIN_API + "/keep-every-job").with(as(admin)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content(Json.write(Map.of("regions", "japan, Europe"))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.keepEveryJob").value("Europe, Japan"));
            assertThat(Regions.keepsEveryJob("europe")).isTrue();
            assertThat(Regions.keepsEveryJob("middle-east")).isFalse();
            mvc.perform(put(ADMIN_API + "/keep-every-job").with(as(admin)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content(Json.write(Map.of("regions", "Atlantis"))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("\"Atlantis\" is not one of the regions")));
            mvc.perform(put(ADMIN_API + "/keep-every-job").with(as(visitor("keep-every-visitor"))).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content(Json.write(Map.of("regions", "Japan"))))
                    .andExpect(status().isForbidden());
        } finally {
            regionSettings.changeKeepEveryJob("Middle East, Japan");
        }
    }
}
