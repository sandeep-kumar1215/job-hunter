package com.jobhunter.userdata;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The Location filter's city names (CityNames) and how JobFilter turns them into safe LIKE patterns. */
class CityNamesTest {

    private static JobFilter filterFor(String location) {
        return JobFilter.of("ALL", 0, false, null, null, null, null, null, "score", "all").withLocation(location);
    }

    @Test
    void aCityIsFoundByAnyOfItsNamesInAnyCase() {
        assertThat(CityNames.namesFor("Bengaluru")).containsExactly("bengaluru", "bangalore");
        assertThat(CityNames.namesFor("  BANGALORE ")).containsExactly("bengaluru", "bangalore");
        assertThat(CityNames.label("bangalore")).isEqualTo("Bengaluru");
        assertThat(CityNames.label("Bombay")).isEqualTo("Mumbai");
        assertThat(CityNames.namesFor("Trivandrum")).contains("thiruvananthapuram");
        assertThat(CityNames.namesFor("cochin")).contains("kochi");
    }

    @Test
    void delhiNcrCoversItsTownsButGurgaonAloneIsGurugram() {
        assertThat(CityNames.namesFor("Delhi NCR"))
                .contains("delhi", "new delhi", "noida", "greater noida", "gurugram", "gurgaon", "ghaziabad", "faridabad");
        assertThat(CityNames.label("Gurgaon")).isEqualTo("Gurugram");
        assertThat(CityNames.namesFor("Gurgaon")).containsExactly("gurugram", "gurgaon");
        assertThat(CityNames.label("new delhi")).isEqualTo("Delhi NCR");
    }

    @Test
    void anotherCityIsSearchedAsTypedAndNothingMeansAnyPlace() {
        assertThat(CityNames.namesFor("  Mysuru   City ")).containsExactly("mysuru city");
        assertThat(CityNames.label("Mysuru")).isEqualTo("mysuru");
        assertThat(CityNames.namesFor(null)).isEmpty();
        assertThat(CityNames.namesFor("   ")).isEmpty();
        assertThat(CityNames.label(null)).isEmpty();
        assertThat(CityNames.namesFor("x".repeat(500)).get(0)).hasSize(CityNames.MAX_TYPED_LENGTH);
    }

    @Test
    void everyCityOfTheJobsPageIsInTheList() {
        for (String city : new String[] {"Bengaluru", "Hyderabad", "Pune", "Chennai", "Mumbai", "Delhi NCR", "Kolkata",
                "Ahmedabad", "Kochi", "Thiruvananthapuram", "Coimbatore", "Jaipur", "Chandigarh", "Indore", "Bhubaneswar",
                "Noida", "Gurugram"}) {
            assertThat(CityNames.find(city)).as(city).isPresent();
            assertThat(CityNames.label(city)).isEqualTo(city);
        }
        assertThat(CityNames.cities()).hasSize(17);
    }

    @Test
    void theFilterEscapesLikeWildcardsAndControlCharacters() {
        assertThat(filterFor("50%_off\\").locations()).containsExactly("%50\\%\\_off\\\\%");
        assertThat(filterFor("pune\u0000\n").locations()).containsExactly("%pune%", "%pimpri%", "%chinchwad%");
        assertThat(filterFor(" ").anyLocation()).isTrue();
        assertThat(filterFor(null).locations()).isEmpty();
    }

    @Test
    void theUsersOwnListsKeepTheLocationLikeTheSearchText() {
        JobFilter saved = JobFilter.of("SAVED", 40, true, null, null, 7, "java", null, "score", "india").withLocation("Pune");

        assertThat(saved.locations()).containsExactly("%pune%", "%pimpri%", "%chinchwad%");
        assertThat(saved.search()).extracting(SearchWords.Term::typed).containsExactly("java");
        assertThat(saved.where()).isEqualTo(JobFilter.Where.ALL);        // the place switch still does not apply there
    }
}
