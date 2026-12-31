package com.jobhunter.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jobhunter.security.AppUser;
import com.jobhunter.service.SettingsStore;
import com.jobhunter.userdata.CityNames;
import com.jobhunter.util.Json;

import jakarta.servlet.RequestDispatcher;

/**
 * The parts of the site the admin words himself (Admin → Settings → Site texts, Suggestions for job seekers, Cities):
 * the defaults are today's texts and lists; what he saves shows on every page, the landing page, the sign-in pages'
 * API, the Jobs page's Location list and its filter; every box is checked and the message names the line; only the
 * admin may change them, and only with the CSRF token. Everything goes back to the defaults after every test.
 */
class SiteSettingsTest extends AdminTestSupport {

    private static final String ADMIN_API = "/api/admin/site-settings";
    private static final String PUBLIC_API = "/api/site/settings";

    @Autowired SiteSettingsService siteSettings;
    @Autowired SettingsStore store;

    @AfterEach
    void defaultsAgain() {
        siteSettings.changeTexts(null);
        siteSettings.changeSuggestions(null, null);
        siteSettings.changeCities(null);
    }

    private ResultActions save(String part, Map<String, String> body) throws Exception {
        return mvc.perform(put(ADMIN_API + "/" + part).with(as(admin)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(Json.write(body)));
    }

    private String pageAsHtml(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    // ------------------------------------------------------------------ the defaults

    @Test
    void theDefaultsAreTodaysTextsSuggestionsAndCities() throws Exception {
        mvc.perform(get(PUBLIC_API))                                          // nobody signed in
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.appName").value("Job Hunter"))
                .andExpect(jsonPath("$.tagline").value("jobs from the source · no AI"))
                .andExpect(jsonPath("$.headline").value("Find jobs straight from the source"))
                .andExpect(jsonPath("$.subline").value(startsWith("Job Hunter collects openings from company careers pages")))
                .andExpect(jsonPath("$.skills.length()").value(21))
                .andExpect(jsonPath("$.skills[0].name").value("Java"))
                .andExpect(jsonPath("$.skills[1].name").value("Spring Boot"))
                .andExpect(jsonPath("$.skills[1].aliases").value("springboot, spring-boot"))
                .andExpect(jsonPath("$.roles.length()").value(21))
                .andExpect(jsonPath("$.roles[0]").value("Software Engineer"))
                .andExpect(jsonPath("$.cities.length()").value(17))
                .andExpect(jsonPath("$.cities[0]").value("Bengaluru"))
                .andExpect(jsonPath("$.cities[5]").value("Delhi NCR"));

        String landing = pageAsHtml(get("/"));
        assertThat(landing).contains("<title>Find jobs straight from the source · Job Hunter</title>",
                "<h1>Find jobs straight from the source</h1>", "class=\"brand-name\">Job Hunter</span>",
                "class=\"brand-sub\">jobs from the source · no AI</span>", "Job Hunter collects openings");
        assertThat(pageAsHtml(get("/jobs").with(as(visitor("site-defaults-visitor")))))
                .contains("<option>Bengaluru</option>", "<option>Delhi NCR</option>",
                        "<option>Gurugram</option>", "<title>Jobs · Job Hunter</title>");
    }

    @Test
    void theDefaultCitiesFindACityByAnyOfItsNamesAsBefore() {
        assertThat(CityNames.namesFor("Bangalore")).containsExactly("bengaluru", "bangalore");
        assertThat(CityNames.label("Gurgaon")).isEqualTo("Gurugram");
        assertThat(CityNames.label("greater noida")).isEqualTo("Noida");
        assertThat(CityNames.label("new delhi")).isEqualTo("Delhi NCR");
        assertThat(CityNames.namesFor("Delhi NCR")).contains("delhi", "gurgaon", "noida", "ghaziabad", "faridabad");
    }

    // ------------------------------------------------------------------ site texts

    @Test
    void theAdminRenamesTheSiteAndEveryPageShowsIt() throws Exception {
        save("texts", Map.of("appName", "  Career   Desk ", "tagline", "jobs for everyone", "headline",
                "Your next job, from the source", "subline", ""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.texts.appName").value("Career Desk"))
                .andExpect(jsonPath("$.texts.subline").value(startsWith("Career Desk collects openings")))
                .andExpect(jsonPath("$.defaults.appName").value("Job Hunter"));

        assertThat(pageAsHtml(get("/"))).contains("<title>Your next job, from the source · Career Desk</title>",
                "<h1>Your next job, from the source</h1>", "class=\"brand-name\">Career Desk</span>",
                "class=\"brand-sub\">jobs for everyone</span>", "Career Desk collects openings",
                "Career Desk · jobs read from their own sources");
        assertThat(pageAsHtml(get("/home").with(as(visitor("site-texts-visitor")))))
                .contains("· Career Desk</title>", "class=\"brand-name\">Career Desk</span>");
        assertThat(pageAsHtml(get("/admin/settings").with(as(admin)))).contains("Settings · Career Desk</title>");
        String errorPage = mvc.perform(get("/error").requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        assertThat(errorPage).contains("class=\"brand-name\">Career Desk</span>");
        mvc.perform(get(PUBLIC_API))
                .andExpect(jsonPath("$.appName").value("Career Desk"))
                .andExpect(jsonPath("$.tagline").value("jobs for everyone"));
    }

    @Test
    void aSublineThatIsStillTheDefaultForTheOldNameNamesTheNewOne() {
        siteSettings.changeTexts(new SiteTexts("Career Desk", null, null, SiteTexts.defaultSubline("Job Hunter")));

        assertThat(siteSettings.texts().subline()).isEqualTo(SiteTexts.defaultSubline("Career Desk"));
        assertThat(store.get(SiteSettingsService.SUBLINE)).isEmpty();
    }

    @Test
    void anEmptyTextOrTheDefaultSavesNothing() {
        siteSettings.changeTexts(new SiteTexts(" ", "jobs from the source · no AI", null, null));

        assertThat(siteSettings.texts()).isEqualTo(SiteTexts.DEFAULTS);
        assertThat(store.get(SiteSettingsService.APP_NAME)).isEmpty();
        assertThat(store.get(SiteSettingsService.TAGLINE)).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"appName, 41, App name", "tagline, 81, Tagline", "headline, 101, Headline", "subline, 301, Sub-line"})
    void aTooLongTextIsRefusedAndNothingIsSaved(String field, int length, String label) throws Exception {
        Map<String, String> body = new HashMap<>(Map.of("tagline", "jobs for everyone"));
        body.put(field, "a".repeat(length));

        save("texts", body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(label + " is too long: at most " + (length - 1) + " characters"));

        assertThat(siteSettings.texts()).isEqualTo(SiteTexts.DEFAULTS);
    }

    // ------------------------------------------------------------------ suggestions for job seekers

    @Test
    void theSkillsAndRolesTheAdminTypesAreOfferedAndAnEmptyBoxBringsBackTheDefaults() throws Exception {
        save("suggestions", Map.of("skills", "HR = human resources, recruiter, HR\n\n  Blockchain = Solidity,  web3 \nMechanical",
                "roles", "HR Executive\r\nBlockchain Developer"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skills").value("HR = human resources, recruiter\nBlockchain = Solidity, web3\nMechanical"))
                .andExpect(jsonPath("$.defaultSkills").value(SiteSettingsService.DEFAULT_SKILLS));

        mvc.perform(get(PUBLIC_API))
                .andExpect(jsonPath("$.skills.length()").value(3))
                .andExpect(jsonPath("$.skills[0].name").value("HR"))
                .andExpect(jsonPath("$.skills[0].aliases").value("human resources, recruiter"))
                .andExpect(jsonPath("$.skills[1].aliases").value("Solidity, web3"))
                .andExpect(jsonPath("$.skills[2].aliases").value(""))
                .andExpect(jsonPath("$.roles.length()").value(2))
                .andExpect(jsonPath("$.roles[1]").value("Blockchain Developer"));

        save("suggestions", Map.of("skills", " ", "roles", "")).andExpect(status().isOk());
        mvc.perform(get(PUBLIC_API))
                .andExpect(jsonPath("$.skills.length()").value(21))
                .andExpect(jsonPath("$.roles.length()").value(21));
        assertThat(store.get(SiteSettingsService.SKILLS)).isEmpty();
    }

    @ParameterizedTest(name = "{0}: {2}")
    @CsvSource(delimiter = '|', value = {
            "skills | Java\\njava                     | Skills · Line 2: java is in the list twice",
            "skills | = springboot                   | Skills · Line 1: type the skill before =",
            "skills | Java = jvm = jdk               | Skills · Line 1: use one = only",
            "skills | Java, Spring                   | Skills · Line 1: \"Java, Spring\" has a sign that is not allowed",
            "skills | Java = a, b, c, d, e, f, g, h, i | Skills · Line 1: at most 8 other names",
            "roles  | Java\\nQA = Tester              | Target roles · Line 2: one role per line, without =",
            "cities | Pune\\nMysuru = Mysore, <b>     | Cities · Line 2: \"<b>\" has a sign that is not allowed",
            "cities | Pune = Poona\\n\\nPUNE         | Cities · Line 3: PUNE is in the list twice",
    })
    void aWrongLineIsRefusedWithTheBoxAndItsNumber(String box, String typed, String message) throws Exception {
        String part = box.equals("cities") ? "cities" : "suggestions";

        save(part, Map.of(box, typed.replace("\\n", "\n")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(startsWith(message)));

        mvc.perform(get(PUBLIC_API)).andExpect(jsonPath("$.skills.length()").value(21))
                .andExpect(jsonPath("$.cities.length()").value(17));
    }

    @Test
    void tooManyLinesOrATooLongNameAreRefused() throws Exception {
        save("cities", Map.of("cities", "City\n".repeat(1) + "Town ".repeat(13)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("is too long: at most 60 characters")));
        StringBuilder many = new StringBuilder();
        for (int i = 1; i <= 61; i++) many.append("Skill").append(i).append('\n');
        save("suggestions", Map.of("skills", many.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Skills · At most 60 skills, one per line"));
    }

    @Test
    void aListLongerThanTheSettingHoldsIsRefusedWithItsLength() throws Exception {
        StringBuilder cities = new StringBuilder();
        for (int i = 1; i <= 50; i++) cities.append("Town").append(i).append(" = Old Name Of The Town, Another Old Name\n");

        save("cities", Map.of("cities", cities.toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(startsWith(
                        "Cities · the list is too long: at most 2000 characters in all, now 2")));

        assertThat(CityNames.cities()).hasSize(17);
    }

    // ------------------------------------------------------------------ cities

    @Test
    void theCitiesTheAdminTypesDriveTheLocationListAndTheFilter() throws Exception {
        save("cities", Map.of("cities", "Bengaluru = Bangalore, Bengalooru\nMysuru = Mysore"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cities").value("Bengaluru = Bangalore, Bengalooru\nMysuru = Mysore"));

        assertThat(CityNames.namesFor("Bengalooru")).containsExactly("bengaluru", "bangalore", "bengalooru");
        assertThat(CityNames.label("mysore")).isEqualTo("Mysuru");
        assertThat(CityNames.namesFor("Pune")).containsExactly("pune");          // not in the list: searched as typed
        assertThat(pageAsHtml(get("/jobs").with(as(visitor("site-cities-visitor")))))
                .contains("<option>Bengaluru</option>", "<option>Mysuru</option>")
                .doesNotContain("<option>Hyderabad</option>");
        mvc.perform(get(PUBLIC_API)).andExpect(jsonPath("$.cities.length()").value(2));

        save("cities", Map.of("cities", "")).andExpect(status().isOk())
                .andExpect(jsonPath("$.cities").value(CityNames.DEFAULT_LINES));
        assertThat(CityNames.cities()).hasSize(17);
        assertThat(store.get(SiteSettingsService.CITIES)).isEmpty();
    }

    @Test
    void aValueEditedByHandInTheDatabaseThatBreaksARuleIsNotUsed() {
        store.set(SiteSettingsService.CITIES, "Pune = = Poona");
        store.set(SiteSettingsService.APP_NAME, "x".repeat(SiteTexts.MAX_APP_NAME + 1));

        siteSettings.useSavedCities();                                   // as at start-up: read everything again

        assertThat(CityNames.cities()).hasSize(17);
        assertThat(siteSettings.texts().appName()).isEqualTo("Job Hunter");
    }

    // ------------------------------------------------------------------ who may change them

    @Test
    void onlyTheAdminMayReadOrChangeThemAndOnlyWithTheCsrfToken() throws Exception {
        AppUser visitor = visitor("site-settings-visitor");
        String body = Json.write(Map.of("appName", "Hacked"));

        mvc.perform(get(ADMIN_API).with(as(visitor))).andExpect(status().isForbidden());
        for (String part : new String[] {"texts", "suggestions", "cities"}) {
            mvc.perform(put(ADMIN_API + "/" + part).with(as(visitor)).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        }
        mvc.perform(put(ADMIN_API + "/texts").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());                       // nobody signed in
        mvc.perform(put(ADMIN_API + "/texts").with(as(admin)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());                          // no CSRF token
        mvc.perform(get(ADMIN_API).with(as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.limits.appName").value(SiteTexts.MAX_APP_NAME));

        assertThat(siteSettings.texts().appName()).isEqualTo("Job Hunter");
    }
}
