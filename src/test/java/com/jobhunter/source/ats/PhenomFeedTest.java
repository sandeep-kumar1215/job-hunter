package com.jobhunter.source.ats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

class PhenomFeedTest {

    private final PhenomFeed.Site cisco = PhenomFeed.site(Json.parse(
            "{\"host\":\"careers.cisco.com\",\"refNum\":\"CISCISGLOBAL\",\"locale\":\"en_global\",\"country\":\"global\"}"));

    @Test
    void searchAnswerBecomesJobsWithPublicLinks() {
        List<RawJob> jobs = PhenomFeed.parseSearch(Json.parse(AtsFixtures.read("phenom-search.json")), cisco, "Cisco", "java")
                .stream().map(RawJob.Builder::build).toList();
        assertThat(jobs).hasSize(3);
        RawJob first = jobs.get(0);
        assertThat(first.title()).isEqualTo("Senior Escalation Engineering (ThousandEyes)");
        // every place of a multi-location job, India included
        assertThat(first.location()).isEqualTo("Mexico City, Ciudad de Mexico, Mexico / Bangalore, India / Pune, India");
        assertThat(first.url()).isEqualTo("https://careers.cisco.com/global/en/job/2025421/Senior-Escalation-Engineering-ThousandEyes");
        assertThat(first.postedAt()).isEqualTo(Instant.parse("2026-12-10T00:00:00Z"));
        assertThat(first.remote()).isTrue();
        assertThat(first.company()).isEqualTo("Cisco");
        assertThat(first.searchTerm()).isEqualTo("java");
        assertThat(jobs.get(1).location()).isEqualTo("Bangalore, India / Hyderabad, Telangāna, India");
        assertThat(jobs.get(1).description()).startsWith("Become part of our team as a Cloud Engineer");
        assertThat(jobs.get(1).remote()).isFalse();
    }

    @Test
    void searchBodyFiltersIndiaAndTheWordOnTheServer() {
        JsonNode body = Json.parse(PhenomFeed.searchBody(cisco, "java developer", 0));
        assertThat(Json.str(body, "refNum")).isEqualTo("CISCISGLOBAL");
        assertThat(Json.str(body, "keywords")).isEqualTo("java developer");
        assertThat(Json.str(body, "ddoKey")).isEqualTo("refineSearch");
        assertThat(Json.str(body, "lang")).isEqualTo("en_global");
        assertThat(Json.list(body, "selected_fields", "country").get(0).asString("")).isEqualTo("India");
        assertThat(Json.num(body, "size")).isEqualTo(25L);
    }

    @Test
    void siteDefaultsAndOtherLocales() {
        PhenomFeed.Site s = PhenomFeed.site(Json.parse("{\"host\":\"https://careers.abb/global/en/\",\"refNum\":\"ABB1GLOBAL\"}"));
        assertThat(s.host()).isEqualTo("careers.abb");
        assertThat(s.base()).isEqualTo("https://careers.abb/global/en/");
        PhenomFeed.Site us = PhenomFeed.site(Json.parse("{\"host\":\"careers.example.com\",\"refNum\":\"EX1US\",\"locale\":\"en_us\",\"country\":\"us\"}"));
        assertThat(us.base()).isEqualTo("https://careers.example.com/us/en/");
        // a value that is not a locale falls back instead of ending up in the URL
        assertThat(PhenomFeed.site(Json.parse("{\"host\":\"a.example.com\",\"refNum\":\"X\",\"locale\":\"../x\"}")).locale()).isEqualTo("en_global");
    }

    @Test
    void aChangedApiFailsLoudlyForThatCompanyOnly() {
        assertThatThrownBy(() -> PhenomFeed.parseSearch(Json.parse("{\"refineSearch\":{\"status\":500}}"), cisco, "Cisco", "java"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("status 500");
        assertThatThrownBy(() -> PhenomFeed.parseSearch(Json.parse("{\"something\":\"else\"}"), cisco, "Cisco", "java"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(PhenomFeed.parseSearch(Json.parse("{\"refineSearch\":{\"status\":200,\"data\":{\"jobs\":[]}}}"), cisco, "Cisco", "x"))
                .isEmpty();
    }

    @Test
    void missingSettingsAreReportedAsIncomplete() {
        assertThatThrownBy(() -> PhenomFeed.read(AtsFixtures.context(u -> false, 0), Json.parse("{}"), List.of("java")))
                .isInstanceOf(IllegalStateException.class).hasMessage("feed parameters missing");
    }
}
