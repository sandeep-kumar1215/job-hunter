package com.jobhunter.source.ats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.jobhunter.model.Company;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.service.CompanyOnboarding;
import com.jobhunter.service.CompanyService;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/**
 * What a feed or a careers page may NOT make the readers do (fetch other hosts, store placeholders, spend the page
 * budget on foreign jobs), and garbage answers for every parser: odd input gives no jobs, never an exception.
 */
class FeedSafetyTest {

    /** HTML error pages, wrong content types, odd JSON and XML: what a broken or changed site sends. */
    private static final List<String> JUNK = List.of("", "   ", "<html><body><h1>502 Bad Gateway</h1></body></html>",
            "<!DOCTYPE html><title>Just a moment...</title>", "{\"error\":\"not found\"}", "[1,2,3]", "null", "<rss><channel>",
            "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///c:/windows/win.ini\">]><x>&e;</x>",
            "\u0000\u0001\u0002 <<<>>> &&& %%% \\x \\u12");

    // ---------------------------------------------------------------- links in pages and feeds

    @Test
    void freshteamFollowsOnlyItsOwnBoardLinks() {
        String html = "<html><body>"
                + job("/jobs/AAA/java-developer", "Pune, India")
                + job("https://127.0.0.1/?x=.freshteam.com/jobs/", "Pune, India")
                + job("http://localhost:8080/api/x?.freshteam.com/jobs/", "Pune, India")
                + job("https://evil.example.net/a.freshteam.com/jobs/1/java", "Pune, India")
                + job("http://acme.freshteam.com/jobs/BBB/plain-http", "Pune, India")
                + job("https://other.freshteam.com/jobs/CCC/java-developer", "Chennai, India")
                + "</body></html>";
        List<RawJob> jobs = FreshteamFeed.parseList(html, "https://acme.freshteam.com/jobs", "Acme").stream()
                .map(RawJob.Builder::build).toList();
        assertThat(jobs).extracting(RawJob::url).containsExactly("https://acme.freshteam.com/jobs/AAA/java-developer",
                "https://other.freshteam.com/jobs/CCC/java-developer");
    }

    private static String job(String href, String place) {
        return "<a href=\"" + href + "\" data-portal-location=\"" + place + "\"><div class=\"job-title\">Java Developer</div></a>";
    }

    @Test
    void jobviteFollowsOnlyJobviteJobLinks() {
        String html = "<table class=\"jv-job-list\"><tr><td class=\"jv-job-list-name\"><a href=\"/acme/job/o1\">Java Developer</a></td>"
                + "<td class=\"jv-job-list-location\">Pune, India</td></tr>"
                + "<tr><td class=\"jv-job-list-name\"><a href=\"http://127.0.0.1:8080/acme/job/o2\">Java Developer</a></td></tr>"
                + "<tr><td class=\"jv-job-list-name\"><a href=\"https://evil.example.net/acme/job/o3\">Java Developer</a></td></tr>"
                + "<tr><td class=\"jv-job-list-name\"><a href=\"//jobs.jobvite.com.evil.example.net/acme/job/o4\">Java Developer</a></td></tr>"
                + "</table>";
        assertThat(JobviteFeed.parseSearch(html, "Acme", "java")).extracting(b -> b.build().url())
                .containsExactly("https://jobs.jobvite.com/acme/job/o1");
    }

    // ---------------------------------------------------------------- SuccessFactors RSS

    /** careers.irissoftware.com's answer to a search without matches (2026-12-22). */
    private static final String SF_NO_JOBS = "<?xml version=\"1.0\" encoding=\"UTF-8\" ?><rss version='2.0' "
            + "xmlns:atom='http://www.w3.org/2005/Atom'><channel><atom:link href='https://careers.irissoftware.com/feeds/java/?locale=en_US' "
            + "rel='self' type='application/rss+xml' /><title>Iris Software - Custom Search java</title>"
            + "<link>https://careers.irissoftware.com/feeds/java/?locale=en_US</link><description>Custom RSS Feed for Iris Software</description>"
            + "<ttl>720</ttl><item><title>No jobs currently available - Check out our other opportunities.</title>"
            + "<description>Click above to see other opportunities available at Iris Software</description>"
            + "<link>https://careers.irissoftware.com</link><guid isPermaLink='false'>0</guid></item></channel></rss>";

    @Test
    void successFactorsPlaceholderItemIsNoJob() {
        assertThat(AtsFeeds.successFactorsItems(SF_NO_JOBS, "Iris Software", "java")).isEmpty();
        String real = "<rss><channel><item><title>Java Developer (Bengaluru, KA, IN, 560016)</title>"
                + "<link>https://careers.ey.com/ey/job/Bengaluru-Java-Developer-KA-560016/1459854033/?feedId=null&amp;utm_source=J2WRSS</link>"
                + "<pubDate>Tue, 22 Dec 2026 2:01:00 GMT</pubDate><description>&lt;p&gt;Build APIs&lt;/p&gt;</description></item>"
                + "<item><title>No jobs found</title><link>https://careers.ey.com/ey/job/x/1/</link></item>"
                + "<item><title>Careers home</title><link>https://careers.ey.com/</link></item>"
                + "<item><title>Data Engineer</title><link>https://jobs.example.com/careers/1403977100/</link></item></channel></rss>";
        List<RawJob> jobs = AtsFeeds.successFactorsItems(real, "EY", "java");
        assertThat(jobs).extracting(RawJob::title).containsExactly("Java Developer", "Data Engineer");
        RawJob j = jobs.get(0);
        assertThat(j.location()).isEqualTo("Bengaluru, KA, IN, 560016");
        assertThat(j.company()).isEqualTo("EY");
        assertThat(j.source()).isEqualTo("successfactors");
        assertThat(j.postedAt()).isEqualTo(Instant.parse("2026-12-22T02:01:00Z"));
        assertThat(j.searchTerm()).isEqualTo("java");
        for (String junk : JUNK) assertThat(AtsFeeds.successFactorsItems(junk, "A", "x")).isEmpty();
        assertThat(AtsFeeds.successFactorsItems(null, "A", "x")).isEmpty();
    }

    @Test
    void aSuccessFactorsLinkToALocalAddressIsNotAFeed() {
        assertThat(AtsDetector.detect("<link rel=\"alternate\" href=\"http://127.0.0.1/services/rss/job/?locale=en_US\">")).isEmpty();
        assertThat(AtsDetector.detect("https://localhost/services/rss/job/?locale=en_US")).isEmpty();
        assertThat(AtsDetector.detect("https://10.1.2.3/services/rss/job/")).isEmpty();
        assertThat(AtsDetector.detect("https://careers.ey.com/services/rss/job/?locale=en_US"))
                .contains(new AtsDetector.Detected("successfactors", Map.of("host", "careers.ey.com")));
        // a relative feed link still means this very (public) host
        assertThat(AtsDetector.detectPage("https://jobs.example.com/search/", "<a href=\"/services/rss/job/?q=java\">RSS</a>"))
                .contains(new AtsDetector.Detected("successfactors", Map.of("host", "jobs.example.com")));
    }

    // ---------------------------------------------------------------- dates and the page budget

    @Test
    void absurdDatesAreNoDatesInsteadOfErrors() {
        assertThat(FeedSupport.date("99999999999999999999 days ago")).isNull();
        assertThat(FeedSupport.date("9999999999999 weeks ago")).isNull();
        assertThat(FeedSupport.date("Posted 3 Days Ago")).isNotNull();
        for (String junk : JUNK) FeedSupport.date(junk);       // never throws
    }

    @Test
    void aForeignPlaceInTheListTakesNoPage() {
        FeedContext cx = AtsFixtures.context(u -> false, 2);
        assertThat(cx.wantDetail("https://a.example.com/1", "Java Developer", "San Jose, California")).isFalse();
        assertThat(cx.wantDetail("https://a.example.com/2", "Java Developer", "Cambodia-Phnom Penh")).isFalse();
        assertThat(cx.detailsLeft()).isTrue();                  // no page used up for them
        assertThat(cx.wantDetail("https://a.example.com/3", "Java Developer", "3 Locations")).isTrue();
        assertThat(cx.wantDetail("https://a.example.com/4", "Java Developer", "India-Karnataka-Bangalore")).isTrue();
        assertThat(cx.detailsLeft()).isFalse();
        // a list without a place leaves the decision to the page
        assertThat(AtsFixtures.context(u -> false, 1).wantDetail("https://a.example.com/5", "Java Developer", "")).isTrue();
    }

    // ---------------------------------------------------------------- onboarding messages

    @Test
    void darwinboxIsKeptAsALinkWithoutAClaimOfBotProtection() {
        CompanyRepository repo = mock(CompanyRepository.class);
        when(repo.findByName(any())).thenReturn(Optional.empty());
        when(repo.save(any(Company.class))).thenAnswer(a -> a.getArgument(0));
        CompanyOnboarding onboarding = new CompanyOnboarding(repo, mock(AtsFeeds.class), mock(CompanyService.class));

        CompanyOnboarding.Result r = onboarding.add("Darwinbox", "https://dbx.darwinbox.in/ms/candidatev2/main/careers/allJobs");

        assertThat(r.atsType()).isEqualTo("darwinbox");
        assertThat(r.feedWorks()).isFalse();
        // its careers API answered the app's plain requests on 2026-12-22 (no Cloudflare challenge), so say only what is true
        assertThat(r.message()).doesNotContain("Cloudflare").contains("no documented public job feed").endsWith("Saved as a careers link.");
    }

    // ---------------------------------------------------------------- garbage for every parser

    @Test
    void htmlAndXmlParsersGiveNothingForGarbage() {
        for (String junk : JUNK) {
            assertThat(PersonioFeed.parse(junk, "acme.jobs.personio.de", "A")).isEmpty();
            assertThat(TeamtailorFeed.parse(junk, "A")).isEmpty();
            assertThat(JazzHrFeed.parse(junk, "A")).isEmpty();
            assertThat(JobviteFeed.parseSearch(junk, "A", "x")).isEmpty();
            assertThat(JobviteFeed.parseJobPage(junk).location()).isEmpty();
            assertThat(FreshteamFeed.parseList(junk, "https://acme.freshteam.com/jobs", "A")).isEmpty();
            assertThat(FreshteamFeed.isBoard(junk)).isFalse();
            assertThat(ZohoRecruitFeed.jobsFromPage(junk)).isEmpty();
            assertThat(ZohoRecruitFeed.recordFromJobPage(junk).isMissingNode()).isTrue();
            assertThat(TaleoFeed.descriptionFromDetail(junk)).isEmpty();
            assertThat(TaleoFeed.portalFromPage(junk)).isEmpty();
            assertThat(JobPostingLd.read(junk)).isEmpty();
            assertThat(AtsDetector.detectPage("https://jobs.example.com/", junk)).isEmpty();
        }
        assertThat(PersonioFeed.parse(null, "h", "A")).isEmpty();
        assertThat(TeamtailorFeed.parse(null, "A")).isEmpty();
        assertThat(JazzHrFeed.parse(null, "A")).isEmpty();
        assertThat(ZohoRecruitFeed.recordFromJobPage(null).isMissingNode()).isTrue();
        assertThat(AtsDetector.detectPage(null, null)).isEmpty();
    }

    @Test
    void halfFilledXmlRecordsAreSkippedOrReadAsFarAsTheyGo() {
        // Personio: no name; nested odd offices; Teamtailor: link but no title, places without a name;
        // JazzHR: status words in odd case, ids that are not creation times
        assertThat(PersonioFeed.parse("<workzag-jobs><position><id>1</id></position><position><id>2</id><name>Java Developer</name>"
                + "<additionalOffices><office><x>Pune</x></office></additionalOffices><createdAt>yesterday-ish</createdAt>"
                + "<yearsOfExperience>lots</yearsOfExperience></position></workzag-jobs>", "acme.jobs.personio.de", "A"))
                .singleElement().satisfies(j -> {
                    assertThat(j.url()).isEqualTo("https://acme.jobs.personio.de/job/2");
                    assertThat(j.location()).isEqualTo("Pune");
                    assertThat(j.description()).doesNotContain("Experience:");
                });
        assertThat(TeamtailorFeed.parse("<rss><channel><item><link>https://x.teamtailor.com/jobs/1</link></item>"
                + "<item><title>Java</title><link>https://x.teamtailor.com/jobs/2</link><tt:locations><tt:location/></tt:locations>"
                + "<pubDate>not a date</pubDate></item></channel></rss>", "A"))
                .singleElement().satisfies(j -> {
                    assertThat(j.location()).isEmpty();
                    assertThat(j.postedAt()).isNull();
                });
        assertThat(JazzHrFeed.parse("<jobs><job><title>Java</title><status>OPEN</status><url>https://a.applytojob.com/apply/1</url>"
                + "<id>job_99999999999999_X</id></job></jobs>", "A")).singleElement().satisfies(j -> assertThat(j.postedAt()).isNull());
    }

    @Test
    void taleoNumbersTooBigForALongAreIgnored() {
        // Jackson 3 refuses to narrow 99999999999999999999999 to a long (JsonNodeException): such a field is unknown
        String big = "99999999999999999999999";
        JsonNode n = Json.parse("{\"pagingData\":{\"totalCount\":" + big + "},\"requisitionList\":[{\"contestNo\":\"1\","
                + "\"column\":[\"Java Developer\",\"[\\\"India-Pune\\\"]\"],\"linkedColumn\":" + big + ","
                + "\"locationsColumns\":[" + big + ",1]}],\"facetResults\":[{\"id\":\"LOCATION\",\"facetValueResults\":"
                + "[{\"id\":\"7\",\"text\":\"India\",\"quantity\":" + big + "}]}]}");
        RawJob j = TaleoFeed.parseSearch(n, new TaleoFeed.Section("a.taleo.net", "ext", "1"), "A", "java").get(0);
        assertThat(j.title()).isEqualTo("Java Developer");       // the title column is unknown: the first one
        assertThat(j.location()).isEqualTo("India-Pune");
        assertThat(TaleoFeed.indiaFacet(n)).isEqualTo("7");
    }

    @Test
    void jsonParsersGiveNothingForOddShapes() {
        PhenomFeed.Site site = PhenomFeed.site(Json.parse("{\"host\":\"careers.example.com\",\"refNum\":\"EX1\"}"));
        List<String> odd = List.of("{}", "[]", "\"text\"", "42", "{\"data\":\"x\"}", "{\"data\":[1,null,\"x\",[],{}]}",
                "{\"requisitionList\":{\"a\":1},\"facetResults\":\"x\"}", "{\"requisitionList\":[null,1,{\"column\":{},\"contestNo\":[]},"
                        + "{\"column\":[[1],{\"a\":1}],\"contestNo\":\"1\",\"linkedColumn\":\"x\",\"locationsColumns\":[\"9\",-1,99]}]}");
        for (String s : odd) {
            JsonNode n = Json.parse(s);
            assertThat(PinpointFeed.parse(n, "A")).isEmpty();
            assertThat(TaleoFeed.parseSearch(n, new TaleoFeed.Section("a.taleo.net", "ext", "1"), "A", "x")).isEmpty();
            assertThat(TaleoFeed.indiaFacet(n)).isNull();
            // Phenom: a missing "refineSearch" is a changed API (this company's error); odd jobs inside it are skipped
            JsonNode wrapped = Json.parse("{\"refineSearch\":{\"status\":200,\"data\":{\"jobs\":" + (s.startsWith("[") ? s : "[" + s + "]") + "}}}");
            assertThat(PhenomFeed.parseSearch(wrapped, site, "A", "x")).isEmpty();
            assertThatThrownBy(() -> PhenomFeed.parseSearch(n, site, "A", "x")).isInstanceOf(IllegalStateException.class);
        }
        assertThat(TaleoFeed.locations("[\"India-Pune\",")).containsExactly("[\"India-Pune\",");
        assertThat(TaleoFeed.locations(null)).isEmpty();
        // Phenom jobs with odd field types keep what they have
        JsonNode r = Json.parse("{\"refineSearch\":{\"status\":\"200\",\"data\":{\"jobs\":[{\"jobId\":7,\"title\":\"Java Developer\","
                + "\"multi_location\":[{\"a\":1},null,\"Pune, India\"],\"postedDate\":\"soon\",\"RemoteType\":[]}]}}}");
        RawJob j = PhenomFeed.parseSearch(r, site, "A", "java").get(0).build();
        assertThat(j.url()).isEqualTo("https://careers.example.com/global/en/job/7/Java-Developer");
        assertThat(j.location()).isEqualTo("Pune, India");
        assertThat(j.postedAt()).isNull();
        assertThat(j.remote()).isFalse();
        // Zoho: an object instead of the job list, a list of odd values, a record without a title
        assertThat(ZohoRecruitFeed.jobsFromPage("<input id=\"jobs\" value=\"{&#34;a&#34;:1}\">")).isEmpty();
        List<JsonNode> zoho = ZohoRecruitFeed.jobsFromPage("<input id=\"jobs\" value=\"[1,null,&#34;x&#34;,{&#34;id&#34;:&#34;5&#34;}]\">");
        assertThat(zoho).hasSize(4);
        for (JsonNode z : zoho) ZohoRecruitFeed.toJob(z, "https://acme.zohorecruit.com/jobs/Careers", "A").build();
        // JSON-LD: broken blocks, a JobPosting without fields, odd places
        JobPostingLd.Posting p = JobPostingLd.read("<script type=\"application/ld+json\">{broken</script>"
                + "<script type=\"application/ld+json\">{\"@type\":[\"JobPosting\"],\"jobLocation\":\"Pune\",\"datePosted\":[]}</script>")
                .orElseThrow();
        assertThat(p.title()).isEmpty();
        assertThat(p.location()).isEmpty();
        assertThat(p.posted()).isNull();
        String deep = "[".repeat(5000) + "]".repeat(5000);
        assertThat(JobPostingLd.read("<script type=\"application/ld+json\">" + deep + "</script>")).isEmpty();
    }
}
