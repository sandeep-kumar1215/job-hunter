package com.jobhunter.source.ats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

class TaleoFeedTest {

    private final TaleoFeed.Section fao = new TaleoFeed.Section("fao.taleo.net", "fao_external", "8105120163");

    @Test
    void searchAnswerBecomesJobs() {
        List<RawJob> jobs = TaleoFeed.parseSearch(Json.parse(AtsFixtures.read("taleo-search.json")), fao, "FAO", "data");
        assertThat(jobs).hasSize(3);
        RawJob j = jobs.get(0);
        assertThat(j.title()).isEqualTo("Technical Adviser (Agrometeorology)");
        assertThat(j.location()).isEqualTo("Cambodia-Phnom Penh");
        assertThat(j.url()).isEqualTo("https://fao.taleo.net/careersection/fao_external/jobdetail.ftl?job=2602528&lang=en");
        assertThat(j.searchTerm()).isEqualTo("data");
        assertThat(j.source()).isEqualTo("taleo");
    }

    @Test
    void employerColumnsAreReadByTheIndexesTaleoGives() {
        String r = "{\"requisitionList\":[{\"contestNo\":\"25000ABC\",\"column\":[\"31/Dec/2026\",\"Java Developer\","
                + "\"[\\\"India-Karnataka-Bangalore\\\",\\\"India-Pune\\\"]\"],\"linkedColumn\":1,\"locationsColumns\":[2]}]}";
        RawJob j = TaleoFeed.parseSearch(Json.parse(r), fao, "Acme", "java").get(0);
        assertThat(j.title()).isEqualTo("Java Developer");
        assertThat(j.location()).isEqualTo("India-Karnataka-Bangalore / India-Pune");
        assertThat(TaleoFeed.locations("Geneva")).containsExactly("Geneva");
    }

    @Test
    void theIndiaFilterIsTheSectionsOwnFacetId() {
        String withIndia = "{\"pagingData\":{\"totalCount\":80},\"facetResults\":[{\"id\":\"LOCATION\",\"facetValueResults\":["
                + "{\"id\":\"111\",\"text\":\"Italy\",\"quantity\":\"40\"},{\"id\":\"222\",\"text\":\"India\",\"quantity\":\"12\"}]}]}";
        assertThat(TaleoFeed.indiaFacet(Json.parse(withIndia))).isEqualTo("222");
        // all results in India already: no second request needed
        String allIndia = withIndia.replace("\"totalCount\":80", "\"totalCount\":12");
        assertThat(TaleoFeed.indiaFacet(Json.parse(allIndia))).isNull();
        assertThat(TaleoFeed.indiaFacet(Json.parse(AtsFixtures.read("taleo-search.json")))).isNull();

        JsonNode body = Json.parse(TaleoFeed.searchBody("java", "222"));
        assertThat(Json.str(body, "fieldData", "fields", "KEYWORD")).isEqualTo("java");
        JsonNode filter = Json.list(body, "filterSelectionParam", "searchFilterSelections").get(0);
        assertThat(Json.str(filter, "id")).isEqualTo("LOCATION");
        assertThat(Json.list(filter, "selectedValues").get(0).asString("")).isEqualTo("222");
        assertThat(Json.list(Json.parse(TaleoFeed.searchBody("java", null)), "filterSelectionParam", "searchFilterSelections")).isEmpty();
    }

    @Test
    void portalNumberFromTheJobSearchPage() {
        assertThat(TaleoFeed.portalFromPage("<script>var s = { portalNo: '101430233', lang: 'en' };</script>")).isEqualTo("101430233");
        assertThat(TaleoFeed.portalFromPage("<a href=\"/careersection/feed/joblist.rss?lang=en&portal=8105120163&searchtype=3\">RSS</a>"))
                .isEqualTo("8105120163");
        assertThat(TaleoFeed.portalFromPage("<html>Page moved</html>")).isEmpty();
    }

    @Test
    void descriptionFromTheHiddenFieldsOfAJobPage() {
        String d = TaleoFeed.descriptionFromDetail(AtsFixtures.read("taleo-jobdetail.html"));
        assertThat(d).startsWith("<p class=\"MsoNormal\"").contains("IMPORTANT NOTICE REGARDING APPLICATION DEADLINE:")
                .contains("This post is a limited-term fixed-term post.").contains("line-height:115%;")
                .doesNotContain("%3C").doesNotContain("!*!");
        assertThat(TaleoFeed.descriptionFromDetail("<html><body>no fields</body></html>")).isEmpty();
    }

    @Test
    void missingSettingsAreReportedAsIncomplete() {
        assertThatThrownBy(() -> TaleoFeed.read(AtsFixtures.context(u -> false, 0), Json.parse("{\"host\":\"socgen.taleo.net\"}"), List.of("java")))
                .isInstanceOf(IllegalStateException.class).hasMessage("feed parameters missing");
    }
}
