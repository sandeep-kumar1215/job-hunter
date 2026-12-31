package com.jobhunter.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.service.SettingsStore;
import com.jobhunter.userdata.JobFilter;
import com.jobhunter.userdata.JobRow;
import com.jobhunter.userdata.SearchSynonyms;
import com.jobhunter.util.Json;

/**
 * Admin → Settings → Search synonyms (SearchSynonymsService): the defaults, a saved group that the Jobs page's search
 * uses at once, an emptied box that brings the defaults back, the checks that name the line, and that only the admin
 * may read or change them, only with the CSRF token. The defaults are back after every test.
 */
class SearchSynonymsTest extends AdminTestSupport {

    private static final String API = "/api/admin/search-synonyms";

    @Autowired SearchSynonymsService synonyms;
    @Autowired SettingsStore store;
    @Autowired JobRepository jobs;

    @AfterEach
    void defaultsAgain() {
        synonyms.change(null);
    }

    private ResultActions save(String text) throws Exception {
        return mvc.perform(put(API).with(as(admin)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(Json.write(Map.of("synonyms", text))));
    }

    /** The titles a search of the whole catalogue finds for the given text (every place, any list). */
    private List<String> titlesFound(String q) {
        JobFilter filter = JobFilter.of("ALL", 0, false, null, null, null, q, null, "score", "all");
        return jobs.pageForUser(admin.getId(), filter, PageRequest.of(0, 50)).getContent().stream()
                .map(JobRow::job).map(Job::getTitle).toList();
    }

    private Job saved(String title) {
        Job j = new Job();
        long n = System.nanoTime();
        j.setDedupeKey("synonyms-test|" + n);
        j.setSource("greenhouse");
        j.setCompany("Synco");
        j.setTitle(title);
        j.setLocation("Pune, India");
        j.setUrl("https://boards.example.com/synco/jobs/" + n);
        j.setFirstSeen(Instant.now());
        j.setLastSeen(Instant.now());
        return jobs.save(j);
    }

    @Test
    void theCardShowsTheDefaultGroupsAndTheLimits() throws Exception {
        mvc.perform(get(API).with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.synonyms").value(SearchSynonyms.DEFAULT_LINES))
                .andExpect(jsonPath("$.defaultSynonyms").value(SearchSynonyms.DEFAULT_LINES))
                .andExpect(jsonPath("$.groups").value(16))
                .andExpect(jsonPath("$.limits.listLength").value(SearchSynonymsService.MAX_LIST_LENGTH));
        assertThat(SearchSynonyms.DEFAULT_LINES).contains("intern = internship, interns, trainee, apprentice");
    }

    @Test
    void aSavedGroupIsUsedByTheSearchAtOnceAndAnEmptyBoxBringsBackTheDefaults() throws Exception {
        // Arrange
        String word = "synword" + System.nanoTime();
        Job android = saved(word + " Android Developer");

        // Act: a group of the admin's own
        save("Kotlin = android, jetpack compose\nintern = trainee")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.synonyms").value("Kotlin = android, jetpack compose\nintern = trainee"))
                .andExpect(jsonPath("$.groups").value(2));

        // Assert: the search uses it now, and the default groups are gone
        assertThat(titlesFound(word + " kotlin")).containsExactly(android.getTitle());
        assertThat(SearchSynonyms.namesFor("intern")).containsExactly("intern", "trainee");
        assertThat(store.get(SearchSynonymsService.SETTING)).isPresent();

        // Act + Assert: an emptied box is the default list again, and nothing stays saved
        save("").andExpect(status().isOk()).andExpect(jsonPath("$.synonyms").value(SearchSynonyms.DEFAULT_LINES));
        assertThat(titlesFound(word + " kotlin")).isEmpty();
        assertThat(SearchSynonyms.namesFor("intern")).contains("internship", "apprentice");
        assertThat(store.get(SearchSynonymsService.SETTING)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "intern = = trainee                    | Search synonyms · Line 1: use one = only",
            "qa = tester\\nc = c language          | Search synonyms · Line 2: \"c\" is never searched for",
            "jobs = vacancies                      | Search synonyms · Line 1: \"jobs\" is never searched for",
            "react = <script>                      | Search synonyms · Line 1: \"<script>\" has a sign that is not allowed",
            "qa = tester\\n\\nQA = testing         | Search synonyms · Line 3: QA is in the list twice",
            "ml = a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13 | Search synonyms · Line 1: at most 12 other names",
    })
    void aWrongLineIsRefusedWithItsNumberAndNothingIsSaved(String typed, String message) throws Exception {
        save(typed.replace("\\n", "\n"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(startsWith(message)));

        assertThat(store.get(SearchSynonymsService.SETTING)).isEmpty();
        assertThat(SearchSynonyms.namesFor("intern")).contains("internship");
    }

    @Test
    void aListLongerThanTheSettingHoldsIsRefused() throws Exception {
        StringBuilder many = new StringBuilder();
        for (int i = 1; i <= 60; i++) many.append("word").append(i).append(" = another name for it, yet another name\n");

        save(many.toString())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(startsWith(
                        "Search synonyms · the list is too long: at most 2000 characters in all, now ")));
    }

    @Test
    void aValueEditedByHandInTheDatabaseThatBreaksARuleIsNotUsed() {
        store.set(SearchSynonymsService.SETTING, "intern = = trainee");

        synonyms.useSavedSynonyms();                                    // as at start-up

        assertThat(SearchSynonyms.namesFor("intern")).contains("internship", "apprentice");
        store.set(SearchSynonymsService.SETTING, null);
    }

    @Test
    void onlyTheAdminMayReadOrChangeThemAndOnlyWithTheCsrfToken() throws Exception {
        AppUser visitor = visitor("synonyms-visitor");
        String body = Json.write(Map.of("synonyms", "java = coffee"));

        mvc.perform(get(API).with(as(visitor))).andExpect(status().isForbidden());
        mvc.perform(put(API).with(as(visitor)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(put(API).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());                       // nobody signed in
        mvc.perform(put(API).with(as(admin)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());                          // no CSRF token

        assertThat(SearchSynonyms.namesFor("java")).isEmpty();
        assertThat(store.get(SearchSynonymsService.SETTING)).isEmpty();
    }
}
