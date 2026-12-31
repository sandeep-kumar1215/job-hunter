package com.jobhunter.source.ats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.jobhunter.TestProps;
import com.jobhunter.config.AppProperties;
import com.jobhunter.model.Company;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.service.CompanyOnboarding;
import com.jobhunter.service.CompanyService;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Json;
import com.jobhunter.util.RobotsTxt;

/**
 * The robots.txt guard for undocumented endpoints: which job systems it covers, the addresses it checks (the ones
 * the readers request), and what a refresh and "Add company" do when robots.txt disallows them. No network: robots.txt
 * answers come from a fake fetcher.
 */
class RobotsGuardTest {

    private static final Set<String> DOCUMENTED = Set.of("greenhouse", "lever", "ashby", "smartrecruiters", "workable",
            "recruitee", "breezy", "bamboohr", "personio", "teamtailor", "jazzhr", "pinpoint");

    private static final String EY_ROBOTS = "User-agent: *\nDisallow: /services/\n";
    private static final String EY_BLOCKED = "Not read: robots.txt of careers.ey.com disallows /services/rss/job/ (link only)";

    // ---------------------------------------------------------------- policy

    @Test
    void undocumentedEndpointsAreGuardedAndDocumentedApisAreNot() {
        assertThat(AtsFeeds.ROBOTS_GUARDED).containsExactlyInAnyOrder("workday", "phenom", "eightfold", "oracle", "radancy",
                "avature", "successfactors", "taleo", "zohorecruit", "freshteam", "jobvite", "keka", "amazon");
        for (String t : DOCUMENTED) {
            assertThat(AtsFeeds.robotsGuarded(t)).as(t).isFalse();
            assertThat(AtsFeeds.robotsProbes(t, Json.parse("{\"token\":\"acme\",\"host\":\"acme.example.com\"}"), null)).as(t).isEmpty();
        }
        // every system the app reads is decided one way or the other
        for (String t : AtsFeeds.SUPPORTED) assertThat(AtsFeeds.robotsGuarded(t) || DOCUMENTED.contains(t)).as(t).isTrue();
        for (String t : java.util.Arrays.asList(null, "", "none", "darwinbox", "icims", "successfactors?", "WORKDAY")) {
            assertThat(AtsFeeds.robotsGuarded(t)).as(String.valueOf(t)).isFalse();
        }
    }

    // ---------------------------------------------------------------- probe addresses

    private static List<String> probes(String type, String params) {
        return AtsFeeds.robotsProbes(type, Json.parse(params), null);
    }

    @Test
    void probesAreTheAddressesTheReadersRequest() {
        assertThat(probes("workday", "{\"tenant\":\"adobe\",\"dc\":\"wd5\",\"site\":\"external_experienced\"}")).containsExactly(
                "https://adobe.wd5.myworkdayjobs.com/wday/cxs/adobe/external_experienced/jobs",
                "https://adobe.wd5.myworkdayjobs.com/wday/cxs/adobe/external_experienced/job/x");
        assertThat(probes("phenom", "{\"host\":\"careers.cisco.com\",\"refNum\":\"CISCISGLOBAL\",\"locale\":\"en_global\",\"country\":\"global\"}"))
                .containsExactly("https://careers.cisco.com/widgets", "https://careers.cisco.com/global/en/job/1/x");
        assertThat(probes("eightfold", "{\"subdomain\":\"astrazeneca\",\"domain\":\"astrazeneca.com\"}")).containsExactly(
                "https://astrazeneca.eightfold.ai/api/apply/v2/jobs?domain=astrazeneca.com&query=developer&location=India&start=0&num=20");
        assertThat(probes("eightfold", "{\"subdomain\":\"apply.careers.microsoft.com\",\"domain\":\"microsoft.com\"}")).singleElement()
                .asString().startsWith("https://apply.careers.microsoft.com/api/apply/v2/jobs?");
        assertThat(probes("oracle", "{\"host\":\"eeho.fa.us2.oraclecloud.com\",\"site\":\"CX_1\"}")).containsExactly(
                "https://eeho.fa.us2.oraclecloud.com/hcmRestApi/resources/latest/recruitingCEJobRequisitions?onlyData=true"
                        + "&expand=requisitionList.secondaryLocations&finder=findReqs;siteNumber=CX_1,keyword=developer,"
                        + "sortBy=POSTING_DATES_DESC,limit=25");
        assertThat(probes("amazon", "{\"token\":\"amazon\"}")).containsExactly(
                "https://www.amazon.jobs/en/search.json?base_query=developer&loc_query=India&country=IND&result_limit=50&sort=recent");
        assertThat(probes("successfactors", "{\"host\":\"careers.ey.com\"}")).containsExactly(
                "https://careers.ey.com/services/rss/job/?locale=en_US&keywords=developer");
        assertThat(probes("successfactors", "{\"token\":\"https://careers.ey.com/search/\"}")).containsExactly(
                "https://careers.ey.com/services/rss/job/?locale=en_US&keywords=developer");
        assertThat(probes("keka", "{\"tenant\":\"jupiter\"}")).containsExactly("https://jupiter.keka.com/careers/api/jobs/default/active");
        assertThat(probes("keka", "{\"token\":\"jupiter.keka.com\"}")).containsExactly("https://jupiter.keka.com/careers/api/jobs/default/active");
        assertThat(probes("taleo", "{\"host\":\"fao.taleo.net\",\"section\":\"fao_external\"}")).containsExactly(
                "https://fao.taleo.net/careersection/fao_external/jobsearch.ftl?lang=en",
                "https://fao.taleo.net/careersection/rest/jobboard/searchjobs?lang=en&portal=1",
                "https://fao.taleo.net/careersection/fao_external/jobdetail.ftl?job=1&lang=en");
        assertThat(probes("taleo", "{\"host\":\"fao.taleo.net\",\"section\":\"fao_external\",\"portal\":\"101430233\"}")).containsExactly(
                "https://fao.taleo.net/careersection/rest/jobboard/searchjobs?lang=en&portal=101430233",
                "https://fao.taleo.net/careersection/fao_external/jobdetail.ftl?job=1&lang=en");
        assertThat(probes("zohorecruit", "{\"host\":\"careers.zohocorp.com\"}")).containsExactly(
                "https://careers.zohocorp.com/jobs/Careers", "https://careers.zohocorp.com/jobs/Careers/1/x");
        assertThat(probes("zohorecruit", "{\"token\":\"zenatta\",\"portal\":\"Openings\"}")).containsExactly(
                "https://zenatta.zohorecruit.com/jobs/Openings", "https://zenatta.zohorecruit.com/jobs/Openings/1/x");
        assertThat(probes("freshteam", "{\"token\":\"acme\"}")).containsExactly(
                "https://acme.freshteam.com/jobs", "https://acme.freshteam.com/jobs/x/x");
        assertThat(probes("jobvite", "{\"token\":\"acme\"}")).containsExactly(
                "https://jobs.jobvite.com/acme/search?q=developer", "https://jobs.jobvite.com/acme/job/x");
        assertThat(probes("avature", "{\"host\":\"jobs.siemens.com\",\"locale\":\"en_US\",\"portal\":\"externaljobs\"}")).containsExactly(
                "https://jobs.siemens.com/en_US/externaljobs/SearchJobs/feed/?search=developer&jobRecordsPerPage=20",
                "https://jobs.siemens.com/en_US/externaljobs/JobDetail/x/1");
    }

    @Test
    void radancyJobPagesKeepTheLanguageTheCareersAddressShows() {
        assertThat(AtsFeeds.robotsProbes("radancy", Json.parse("{\"host\":\"jobs.intuit.com\"}"), "https://jobs.intuit.com/search-jobs/India"))
                .containsExactly("https://jobs.intuit.com/sitemap.xml", "https://jobs.intuit.com/job/x/x/1/1");
        assertThat(AtsFeeds.robotsProbes("radancy", Json.parse("{\"host\":\"careers.amgen.com\"}"), "https://careers.amgen.com/en"))
                .containsExactly("https://careers.amgen.com/sitemap.xml", "https://careers.amgen.com/en/job/x/x/1/1");
        assertThat(AtsFeeds.robotsProbes("radancy", Json.parse("{\"host\":\"careers.amgen.com\"}"), "https://careers.amgen.com/en-gb/search-jobs"))
                .contains("https://careers.amgen.com/en-gb/job/x/x/1/1");
        // the careers address of another site says nothing about this one
        assertThat(AtsFeeds.robotsProbes("radancy", Json.parse("{\"token\":\"careers.amgen.com\"}"), "https://www.amgen.com/en/careers"))
                .contains("https://careers.amgen.com/job/x/x/1/1");
    }

    @Test
    void missingOrUnsafeParametersGiveNoProbes() {
        for (String t : AtsFeeds.ROBOTS_GUARDED) {
            if (t.equals("amazon")) continue;                       // amazon.jobs needs no parameters
            assertThat(probes(t, "{}")).as(t).isEmpty();
        }
        // the readers refuse local hosts; so do the probes (Http would refuse them anyway)
        assertThat(probes("successfactors", "{\"host\":\"127.0.0.1\"}")).isEmpty();
        assertThat(probes("radancy", "{\"host\":\"localhost\"}")).isEmpty();
        assertThat(probes("taleo", "{\"host\":\"fao.taleo.net\",\"section\":\"../x\"}")).isEmpty();
        assertThat(AtsFeeds.robotsProbes("phenom", null, null)).isEmpty();
    }

    // ---------------------------------------------------------------- the check per company

    /** A RobotsTxt whose robots.txt files come from the map (404 for any other address). */
    private static RobotsTxt robots(Map<String, RobotsTxt.Fetch> answers, List<String> asked) {
        return new RobotsTxt(url -> {
            asked.add(url);
            return answers.getOrDefault(url, new RobotsTxt.Fetch(404, "", null));
        }, Clock.systemUTC());
    }

    private static Company company(String name, String type, String params, String careersUrl) {
        Company c = new Company();
        c.setName(name);
        c.setAtsType(type);
        c.setAtsParams(params);
        c.setCareersUrl(careersUrl);
        c.setEnabled(true);
        return c;
    }

    @Test
    void aDisallowedProbeStopsTheReadWithAPlainMessage() {
        List<String> asked = Collections.synchronizedList(new ArrayList<>());
        RobotsTxt robots = robots(Map.of(
                "https://careers.ey.com/robots.txt", new RobotsTxt.Fetch(200, EY_ROBOTS, null),
                "https://careers.cisco.com/robots.txt", new RobotsTxt.Fetch(200, "User-agent: *\nDisallow: /apply\nDisallow: /px-widgets\n", null),
                "https://careers.zohocorp.com/robots.txt", new RobotsTxt.Fetch(200, "User-agent: *\nDisallow: /jobs/Careers/\n", null),
                "https://jobs.jobvite.com/robots.txt", new RobotsTxt.Fetch(403, "", null)), asked);

        RobotsTxt.Verdict ey = AtsFeeds.robotsCheck(company("EY", "successfactors", "{\"host\":\"careers.ey.com\"}", null), robots);
        assertThat(ey.allowed()).isFalse();
        assertThat(ey.message()).isEqualTo(EY_BLOCKED);

        RobotsTxt.Verdict cisco = AtsFeeds.robotsCheck(company("Cisco", "phenom",
                "{\"host\":\"careers.cisco.com\",\"refNum\":\"CISCISGLOBAL\",\"locale\":\"en_global\",\"country\":\"global\"}", null), robots);
        assertThat(cisco.allowed()).isTrue();
        assertThat(cisco.message()).isNull();

        // the list page is allowed, its job pages are not: the job pages count too
        RobotsTxt.Verdict zoho = AtsFeeds.robotsCheck(company("Zoho", "zohorecruit", "{\"host\":\"careers.zohocorp.com\"}", null), robots);
        assertThat(zoho.allowed()).isFalse();
        assertThat(zoho.message()).isEqualTo("Not read: robots.txt of careers.zohocorp.com disallows /jobs/Careers/1/x (link only)");

        // robots.txt refused to the app: read, with a note
        RobotsTxt.Verdict jobvite = AtsFeeds.robotsCheck(company("Acme", "jobvite", "{\"token\":\"acme\"}", null), robots);
        assertThat(jobvite.allowed()).isTrue();
        assertThat(jobvite.note()).isEqualTo("robots.txt of jobs.jobvite.com answered HTTP 403, so its rules could not be checked");

        // no robots.txt (404): allowed; documented APIs and broken parameters: no request at all
        assertThat(AtsFeeds.robotsCheck(company("Acme", "freshteam", "{\"token\":\"acme\"}", null), robots).allowed()).isTrue();
        int before = asked.size();
        assertThat(AtsFeeds.robotsCheck(company("Airbnb", "greenhouse", "{\"token\":\"airbnb\"}", null), robots)).isSameAs(RobotsTxt.Verdict.ALLOWED);
        assertThat(AtsFeeds.robotsCheck(company("Odd", "successfactors", "{not json", null), robots).allowed()).isTrue();
        assertThat(AtsFeeds.robotsCheck(company("Empty", "keka", null, null), robots).allowed()).isTrue();
        assertThat(asked).hasSize(before);
        assertThat(asked).containsOnlyOnce("https://careers.ey.com/robots.txt");
    }

    @Test
    void aRefreshSkipsADisallowedCompanyAndKeepsItsJobSystem() throws Exception {
        RobotsTxt previous = RobotsTxt.useShared(robots(Map.of(
                "https://careers.ey.com/robots.txt", new RobotsTxt.Fetch(200, EY_ROBOTS, null),
                "https://jobs.jobvite.com/robots.txt", new RobotsTxt.Fetch(403, "", null)), new ArrayList<>()));
        try {
            Company ey = company("EY", "successfactors", "{\"host\":\"careers.ey.com\"}", "https://careers.ey.com/");
            ey.setId(7L);
            ey.setLastCount(12);
            Company eyFresh = company("EY", "successfactors", "{\"host\":\"careers.ey.com\"}", "https://careers.ey.com/");
            eyFresh.setId(7L);
            eyFresh.setLastCount(12);
            Company acme = company("Acme", "jobvite", "{\"token\":\"acme\"}", "https://jobs.jobvite.com/acme");
            acme.setId(8L);
            Company acmeFresh = company("Acme", "jobvite", "{\"token\":\"acme\"}", "https://jobs.jobvite.com/acme");
            acmeFresh.setId(8L);

            CompanyRepository repo = mock(CompanyRepository.class);
            when(repo.findByEnabledTrueOrderByNameAsc()).thenReturn(List.of(ey, acme));
            when(repo.findById(7L)).thenReturn(Optional.of(eyFresh));
            when(repo.findById(8L)).thenReturn(Optional.of(acmeFresh));
            AtsFeeds feeds = mock(AtsFeeds.class);
            RawJob job = FeedSupport.job("jobvite", "Acme").title("Java Developer").url("https://jobs.jobvite.com/acme/job/o1").build();
            when(feeds.fetch(any(Company.class), any(), any())).thenReturn(List.of(job));
            AppProperties props = TestProps.load();
            props.setPoliteDelayMs(0);

            List<RawJob> found = new CompanyFeedSource(repo, mock(JobRepository.class), feeds, props).fetch();

            assertThat(found).containsExactly(job);
            verify(feeds, never()).fetch(any(Company.class), any());
            verify(feeds).fetch(any(Company.class), any(), any());       // Acme only
            assertThat(eyFresh.getLastError()).isEqualTo(EY_BLOCKED);
            assertThat(eyFresh.getAtsType()).isEqualTo("successfactors"); // not changed: read again once robots.txt allows it
            assertThat(eyFresh.getAtsParams()).isEqualTo("{\"host\":\"careers.ey.com\"}");
            assertThat(eyFresh.isEnabled()).isTrue();
            assertThat(eyFresh.getLastCount()).isEqualTo(12);
            assertThat(eyFresh.getLastFetched()).isNotNull();
            assertThat(acmeFresh.getLastCount()).isEqualTo(1);
            assertThat(acmeFresh.getLastError()).isEqualTo("robots.txt of jobs.jobvite.com answered HTTP 403, so its rules could not be checked");
            verify(repo).save(eyFresh);
            verify(repo).save(acmeFresh);
        } finally {
            RobotsTxt.useShared(previous);
        }
    }

    @Test
    void addingADisallowedCompanySavesItAsALinkOnly() throws Exception {
        RobotsTxt previous = RobotsTxt.useShared(robots(Map.of(
                "https://careers.ey.com/robots.txt", new RobotsTxt.Fetch(200, EY_ROBOTS, null),
                "https://jobs.jobvite.com/robots.txt", new RobotsTxt.Fetch(401, "", null)), new ArrayList<>()));
        try {
            CompanyRepository repo = mock(CompanyRepository.class);
            when(repo.findByName(any())).thenReturn(Optional.empty());
            when(repo.save(any(Company.class))).thenAnswer(a -> a.getArgument(0));
            AtsFeeds feeds = mock(AtsFeeds.class);
            CompanyOnboarding onboarding = new CompanyOnboarding(repo, feeds, mock(CompanyService.class));

            CompanyOnboarding.Result r = onboarding.add("EY", "https://careers.ey.com/services/rss/job/?locale=en_US&keywords=java");
            assertThat(r.atsType()).isEqualTo("successfactors");
            assertThat(r.feedWorks()).isFalse();
            assertThat(r.jobsNow()).isZero();
            assertThat(r.message()).contains("robots.txt of careers.ey.com disallows /services/rss/job/")
                    .endsWith("Saved as a careers link only.");
            assertThat(r.company().getLastError()).isEqualTo(EY_BLOCKED);
            assertThat(r.company().getLastCount()).isNull();
            verify(feeds, never()).fetch(any(Company.class), any());
            verify(feeds, never()).fetch(any(Company.class), any(), any());

            // robots.txt refused to the app (401): the feed is tested and read, and the message says so
            CompanyOnboarding.Result j = onboarding.add("Acme", "https://jobs.jobvite.com/acme/jobs");
            assertThat(j.atsType()).isEqualTo("jobvite");
            assertThat(j.feedWorks()).isTrue();
            assertThat(j.message()).startsWith("Found its jobvite job feed")
                    .contains("Note: the robots.txt of jobs.jobvite.com answered HTTP 401, so its rules could not be checked.");
            assertThat(j.company().getLastError()).isEqualTo("robots.txt of jobs.jobvite.com answered HTTP 401, so its rules could not be checked");
        } finally {
            RobotsTxt.useShared(previous);
        }
    }

    @Test
    void theGuardedSitesRobotsShapesAreReadAsTheyMean() {
        RobotsTxt robots = robots(Map.of(
                // Eightfold: everything closed except the API the careers page itself uses
                "https://astrazeneca.eightfold.ai/robots.txt", new RobotsTxt.Fetch(200, "User-agent: *\nDisallow: /\nAllow: /api/\n", null),
                // Keka: everything closed except the careers pages and their API
                "https://jupiter.keka.com/robots.txt", new RobotsTxt.Fetch(200, "User-agent: *\nDisallow: /\nAllow: /careers/\n", null),
                "https://closed.keka.com/robots.txt", new RobotsTxt.Fetch(200,
                        "User-agent: *\nDisallow: /\nAllow: /careers/\nDisallow: /careers/api/\n", null),
                // a Phenom site that closes its widgets endpoint for every crawler, but not for this app's own name
                "https://careers.abb/robots.txt", new RobotsTxt.Fetch(200, "User-agent: *\nDisallow: /widgets\n", null),
                "https://careers.allianz.com/robots.txt", new RobotsTxt.Fetch(200,
                        "User-agent: *\nDisallow: /widgets\n\nUser-agent: JobHunterLocal\nAllow: /\n", null)), new ArrayList<>());

        assertThat(AtsFeeds.robotsCheck(company("AstraZeneca", "eightfold", "{\"subdomain\":\"astrazeneca\",\"domain\":\"astrazeneca.com\"}", null),
                robots).allowed()).isTrue();
        assertThat(AtsFeeds.robotsCheck(company("Jupiter", "keka", "{\"tenant\":\"jupiter\"}", null), robots).allowed()).isTrue();
        assertThat(AtsFeeds.robotsCheck(company("Closed", "keka", "{\"tenant\":\"closed\"}", null), robots).message())
                .isEqualTo("Not read: robots.txt of closed.keka.com disallows /careers/api/jobs/default/active (link only)");
        assertThat(AtsFeeds.robotsCheck(company("ABB", "phenom", "{\"host\":\"careers.abb\",\"refNum\":\"ABB1GLOBAL\"}", null), robots)
                .message()).isEqualTo("Not read: robots.txt of careers.abb disallows /widgets (link only)");
        assertThat(AtsFeeds.robotsCheck(company("Allianz", "phenom", "{\"host\":\"careers.allianz.com\",\"refNum\":\"AISAIPGB\"}", null),
                robots).allowed()).isTrue();
    }

    @Test
    void anAbsurdEightfoldDateIsNoDate() {
        assertThat(AtsFeeds.eightfoldPosted(Json.parse("{\"t_create\":1766400000}"))).isEqualTo(java.time.Instant.ofEpochSecond(1766400000L));
        assertThat(AtsFeeds.eightfoldPosted(Json.parse("{\"postedTs\":1766400000}"))).isEqualTo(java.time.Instant.ofEpochSecond(1766400000L));
        // Instant.ofEpochSecond threw a DateTimeException for these, which lost the company's whole read
        assertThat(AtsFeeds.eightfoldPosted(Json.parse("{\"t_create\":9223372036854775807}"))).isNull();
        assertThat(AtsFeeds.eightfoldPosted(Json.parse("{\"postedTs\":-9223372036854775808}"))).isNull();
        assertThat(AtsFeeds.eightfoldPosted(Json.parse("{\"t_create\":\"soon\"}"))).isNull();
        assertThat(AtsFeeds.eightfoldPosted(Json.parse("{}"))).isNull();
    }
}
