package com.jobhunter.savedsearch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.jobhunter.userdata.JobFilter;

/**
 * The filters of a saved search: cleaned up into the Jobs page's address form, turned back into a /jobs address the
 * browser reads correctly, and into the Jobs page's own filter for counting new jobs.
 */
class SavedSearchFiltersTest {

    @Test
    void defaultValuesAreStoredAsAny() {
        SavedSearchFilters filters = SavedSearchFilters.of(" java ", "India", "any", "any", " ", List.of(" ", ""));

        assertThat(filters).isEqualTo(new SavedSearchFilters("java", null, null, null, null, List.of()));
    }

    @Test
    void theAddressKeepsAPlusSignAsAPlusSign() {
        SavedSearchFilters filters = SavedSearchFilters.of("c++ developer", "remote", null, "full-time", null, null);

        assertThat(filters.type()).isEqualTo("full_time");
        assertThat(filters.jobsLink()).isEqualTo("/jobs?q=c%2B%2B+developer&where=remote&type=full_time&sort=new");
        assertThat(filters.summary()).isEqualTo("“c++ developer” · Remote · Full-time");
    }

    @Test
    void eachCompanyIsKeptOnceAndMoreThanTwentyAreRefused() {
        SavedSearchFilters two = SavedSearchFilters.of(null, null, null, null, null, List.of("Acme", "acme", "Globex"));
        assertThat(two.companies()).containsExactly("Acme", "Globex");
        assertThat(two.summary()).isEqualTo("India · 2 companies");

        List<String> many = new java.util.ArrayList<>();
        for (int i = 0; i <= JobFilter.MAX_COMPANIES; i++) many.add("Company " + i);
        assertThatThrownBy(() -> SavedSearchFilters.of(null, null, null, null, null, many))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("company: at most 20 names");
    }

    @Test
    void aSearchCountsEveryJobWithItsWordsWhateverTheSkills() {
        SavedSearchFilters search = SavedSearchFilters.of("java", null, "intern", null, "Pune", null);
        SavedSearchFilters noWords = SavedSearchFilters.of(null, null, "intern", null, null, null);

        JobFilter searchFilter = search.jobFilter(true);
        assertThat(searchFilter.relevantOnly()).isFalse();
        assertThat(searchFilter.anyTime()).isTrue();
        assertThat(searchFilter.minScore()).isZero();
        assertThat(searchFilter.activeOnly()).isTrue();
        assertThat(searchFilter.experience()).isEqualTo(JobFilter.Experience.INTERNSHIP);
        assertThat(searchFilter.anyLocation()).isFalse();
        assertThat(noWords.jobFilter(true).relevantOnly()).isTrue();         // as the Jobs page with "Match my skills"
        assertThat(noWords.jobFilter(false).relevantOnly()).isFalse();
    }

    @Test
    void theSameFiltersInAnotherCaseAreTheSameSearch() {
        SavedSearchFilters one = SavedSearchFilters.of("Java", "REMOTE", null, null, "pune", List.of("Acme"));
        SavedSearchFilters other = SavedSearchFilters.of("java", "remote", null, null, "Pune", List.of("ACME"));

        assertThat(one.sameAs(other)).isTrue();
        assertThat(one.sameAs(SavedSearchFilters.of("java", null, null, null, "Pune", List.of("Acme")))).isFalse();
    }
}
