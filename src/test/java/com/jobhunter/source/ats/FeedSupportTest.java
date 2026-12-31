package com.jobhunter.source.ats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.jobhunter.util.Http;

class FeedSupportTest {

    @Test
    void feedDatesTheSharedParserMisses() {
        // Taleo RSS: zone name; SuccessFactors RSS: unpadded hour; Phenom: offset without a colon
        assertThat(FeedSupport.date("Mon, 21 Dec 2026 07:19:11 EST")).isEqualTo(Instant.parse("2026-12-21T12:19:11Z"));
        assertThat(FeedSupport.date("Tue, 22 Dec 2026 2:01:00 GMT")).isEqualTo(Instant.parse("2026-12-22T02:01:00Z"));
        assertThat(FeedSupport.date("2026-11-28T00:00:00.000+0000")).isEqualTo(Instant.parse("2026-11-28T00:00:00Z"));
        assertThat(FeedSupport.date("2026-12-08T11:59:37.067+0000")).isEqualTo(Instant.parse("2026-12-08T11:59:37.067Z"));
        // Avature job pages and Taleo detail fields write the day out (taken as the start of the day in India)
        assertThat(FeedSupport.date("Friday, October 2, 2026")).isEqualTo(Instant.parse("2026-10-01T18:30:00Z"));
        assertThat(FeedSupport.date("21-Dec-2026")).isEqualTo(Instant.parse("2026-12-20T18:30:00Z"));
        // what the shared parser already reads still works, and nonsense stays null
        assertThat(FeedSupport.date("Fri, 18 Dec 2026 10:07:01 +0100")).isEqualTo(Instant.parse("2026-12-18T09:07:01Z"));
        assertThat(FeedSupport.date("2026-08-27 08:57:07 UTC")).isEqualTo(Instant.parse("2026-08-27T08:57:07Z"));
        assertThat(FeedSupport.date("not a date")).isNull();
        assertThat(FeedSupport.date("")).isNull();
    }

    @Test
    void percentDecodingLeavesStrayPercentSignsAlone() {
        assertThat(FeedSupport.percentDecode("%3Cp style=%22line-height%5C:115%;%22%3EHi%3C/p%3E"))
                .isEqualTo("<p style=\"line-height\\:115%;\">Hi</p>");
        assertThat(FeedSupport.percentDecode("caf%C3%A9 100%")).isEqualTo("café 100%");
        assertThat(FeedSupport.percentDecode("plain")).isEqualTo("plain");
    }

    @Test
    void javascriptStringEscapes() {
        assertThat(FeedSupport.jsUnescape("[{\\x22a\\x22:\\x22x\\\\\\x22y\\x22,\\x22b\\x22:\\x22<\\/p> \\-1 \\u00e9\\x22}]"))
                .isEqualTo("[{\"a\":\"x\\\"y\",\"b\":\"</p> -1 é\"}]");
    }

    @Test
    void onlyPublicHostNamesAreAccepted() {
        assertThat(FeedSupport.host("https://careers.abb/global/en/")).isEqualTo("careers.abb");
        assertThat(FeedSupport.host("Jobs.Lenovo.com")).isEqualTo("jobs.lenovo.com");
        assertThat(FeedSupport.host("http://localhost:8080/widgets")).isEmpty();
        assertThat(FeedSupport.host("https://127.0.0.1/widgets")).isEmpty();
        assertThat(FeedSupport.host("intranet.local")).isEmpty();
        assertThat(FeedSupport.host("nodots")).isEmpty();
        assertThat(FeedSupport.token("snapsheet")).isEqualTo("snapsheet");
        assertThat(FeedSupport.token("../admin")).isEmpty();
        assertThat(FeedSupport.token("a/b")).isEmpty();
    }

    @Test
    void slugsAndPlaces() {
        assertThat(FeedSupport.slug("Software Engineer – Java & Network Management or Networking from 4+ Years"))
                .isEqualTo("Software-Engineer-Java-Network-Management-or-Networking-from-4-Years");
        assertThat(FeedSupport.unslug("software-engineering-lead-java")).isEqualTo("Software Engineering Lead Java");
        assertThat(FeedSupport.join(", ", "Pune", "", null, "pune", "India")).isEqualTo("Pune, India");
    }

    @Test
    void aLaterSearchFailureKeepsWhatTheEarlierWordsFound() throws Exception {
        FeedContext cx = AtsFixtures.context(u -> false, 0);
        List<String> asked = new ArrayList<>();
        Map<String, String> found = FeedSupport.<String>searchEach(cx, List.of("java", "spring", "kafka"), s -> s, term -> {
            asked.add(term);
            if (term.equals("spring")) throw new IOException("Timed out after 45 s");
            return List.of("https://a.example.com/" + term, "https://a.example.com/shared");
        });
        assertThat(found).containsOnlyKeys("https://a.example.com/java", "https://a.example.com/shared");
        assertThat(asked).containsExactly("java", "spring");          // no more requests after the failure
        // an answer the reader does not understand (a changed API) after earlier finds: also kept
        assertThat(FeedSupport.<String>searchEach(cx, List.of("java", "spring"), s -> s, term -> {
            if (term.equals("spring")) throw new IllegalStateException("Phenom search answered status 500");
            return List.of("https://a.example.com/" + term);
        })).containsOnlyKeys("https://a.example.com/java");
        // the same link found by two words is kept once, with the first word's find
        assertThat(FeedSupport.<String>searchEach(cx, List.of("java", "spring"), s -> s.substring(0, s.indexOf('#')),
                term -> List.of("https://a.example.com/1#" + term))).containsExactly(Map.entry("https://a.example.com/1", "https://a.example.com/1#java"));
    }

    @Test
    void aSearchFailureBeforeAnyFindIsTheCompanysError() {
        FeedContext cx = AtsFixtures.context(u -> false, 0);
        assertThatThrownBy(() -> FeedSupport.<String>searchEach(cx, List.of("java", "spring"), s -> s, term -> {
            throw new Http.HttpStatusException(429, "https://a.example.com/widgets");
        })).isInstanceOf(Http.HttpStatusException.class);
        // the first word found nothing, the second failed: nothing to keep, so the failure is reported
        assertThatThrownBy(() -> FeedSupport.<String>searchEach(cx, List.of("java", "spring"), s -> s, term -> {
            if (term.equals("spring")) throw new IOException("Timed out");
            return List.of();
        })).isInstanceOf(IOException.class).hasMessage("Timed out");
    }

    @Test
    void jobPostingDataInAPage() {
        JobPostingLd.Posting p = JobPostingLd.read(AtsFixtures.read("phenom-job.html")).orElseThrow();
        assertThat(p.title()).isEqualTo("Cloud Engineer");
        assertThat(p.description()).contains("Who We Are");
        assertThat(p.location()).isEqualTo("Bangalore, India / Hyderabad, Telangāna, India");
        assertThat(p.posted()).isEqualTo(Instant.parse("2026-12-17T18:30:00Z"));
        // a broken block before the real one, a list, and an @graph wrapper
        String html = "<script type=\"application/ld+json\">{broken</script>"
                + "<script type=\"application/ld+json\">{\"@graph\":[{\"@type\":\"Organization\"},{\"@type\":[\"JobPosting\"],"
                + "\"title\":\"Java Developer\",\"jobLocationType\":\"TELECOMMUTE\",\"jobLocation\":{\"address\":"
                + "{\"addressLocality\":\"Pune\",\"addressCountry\":{\"name\":\"India\"}}}}]}</script>";
        JobPostingLd.Posting g = JobPostingLd.read(html).orElseThrow();
        assertThat(g.title()).isEqualTo("Java Developer");
        assertThat(g.location()).isEqualTo("Pune, India");
        assertThat(g.remote()).isTrue();
        assertThat(JobPostingLd.read("<html><body>no data</body></html>")).isEmpty();
    }
}
