package com.jobhunter.source.ats;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/** The detector rules for the newer job systems, and the older systems they must not take over. */
class AtsDetectorRulesTest {

    private static AtsDetector.Detected detect(String text) {
        return AtsDetector.detect(text).orElseThrow(() -> new AssertionError("nothing detected in " + text));
    }

    private static void assertDetected(String text, String type, Map<String, String> params) {
        AtsDetector.Detected d = detect(text);
        assertThat(d.type()).as(text).isEqualTo(type);
        assertThat(d.params()).as(text).isEqualTo(params);
    }

    // ---------------------------------------------------------------- the newer systems, from their links

    @Test
    void taleoSectionsWithAndWithoutPortalNumber() {
        assertDetected("https://fao.taleo.net/careersection/fao_external/jobsearch.ftl?lang=en", "taleo",
                Map.of("host", "fao.taleo.net", "section", "fao_external"));
        assertDetected("https://fao.taleo.net/careersection/fao_external/jobsearch.ftl?lang=en&portal=8105120163", "taleo",
                Map.of("host", "fao.taleo.net", "section", "fao_external", "portal", "8105120163"));
        assertDetected("<script>var s = { portalNo: '101430233' };</script><a href=\"https://wipo.taleo.net/careersection/wp_2/jobsearch.ftl\">",
                "taleo", Map.of("host", "wipo.taleo.net", "section", "wp_2", "portal", "101430233"));
        // Taleo's own technical paths are not career sections
        assertThat(AtsDetector.detect("https://fao.taleo.net/careersection/rest/jobboard/searchjobs?lang=en")).isEmpty();
        assertThat(AtsDetector.detect("https://fao.taleo.net/careersection/theme/1/styles.css")).isEmpty();
    }

    @Test
    void zohoRecruitHostsAndPortals() {
        assertDetected("https://zenatta.zohorecruit.com/jobs/Careers", "zohorecruit",
                Map.of("host", "zenatta.zohorecruit.com", "portal", "Careers"));
        assertDetected("https://acme.zohorecruit.in/jobs/Careers/123/Java-Developer", "zohorecruit",
                Map.of("host", "acme.zohorecruit.in", "portal", "Careers"));
        // two-part country domains are kept whole (".com" alone would be another site)
        assertDetected("https://acme.zohorecruit.com.au/jobs/Careers", "zohorecruit",
                Map.of("host", "acme.zohorecruit.com.au", "portal", "Careers"));
        assertDetected("Apply at https://acme.zohorecruit.com.au today", "zohorecruit", Map.of("host", "acme.zohorecruit.com.au"));
        assertDetected("https://acme.zohorecruit.eu", "zohorecruit", Map.of("host", "acme.zohorecruit.eu"));
        // Zoho's own pages are not an employer's board
        assertThat(AtsDetector.detect("https://www.zohorecruit.com/career-site-builder")).isEmpty();
        assertThat(AtsDetector.detect("https://help.zohorecruit.com/portal/en/kb")).isEmpty();
        assertThat(AtsDetector.detect("https://careers.zohorecruit.com/jobs/Careers")).isEmpty();
    }

    @Test
    void freshteamJobviteAndPinpointBoards() {
        assertDetected("https://dextragroup.freshteam.com/jobs", "freshteam", Map.of("token", "dextragroup"));
        assertDetected("https://jobs.jobvite.com/nutanix/jobs", "jobvite", Map.of("token", "nutanix"));
        assertDetected("https://jobs.jobvite.com/nutanix/job/oFAVAfwu", "jobvite", Map.of("token", "nutanix"));
        assertDetected("https://workwithus.pinpointhq.com/en/postings/6fc547ee", "pinpoint", Map.of("token", "workwithus"));
        for (String vendorPage : new String[] {"https://support.freshteam.com/support/solutions", "https://assets.freshteam.com/x.js",
                "https://jobs.jobvite.com/careers/", "https://www.pinpointhq.com/", "https://developers.pinpointhq.com/docs/jobs-json-endpoint"}) {
            assertThat(AtsDetector.detect(vendorPage)).as(vendorPage).isEmpty();
        }
    }

    @Test
    void personioTeamtailorAndJazzHrBoards() {
        assertDetected("https://personio.jobs.personio.de/job/2919702", "personio", Map.of("host", "personio.jobs.personio.de"));
        assertDetected("https://acme.jobs.personio.com/", "personio", Map.of("host", "acme.jobs.personio.com"));
        assertDetected("https://career.teamtailor.com/jobs/8909987-senior-designer", "teamtailor", Map.of("host", "career.teamtailor.com"));
        assertDetected("https://acme.na.teamtailor.com/jobs", "teamtailor", Map.of("host", "acme.na.teamtailor.com"));
        assertDetected("https://snapsheet.applytojob.com/apply", "jazzhr", Map.of("token", "snapsheet"));
        assertDetected("https://app.jazz.co/feeds/export/jobs/snapsheet", "jazzhr", Map.of("token", "snapsheet"));
        for (String vendorPage : new String[] {"https://www.teamtailor.com/en/", "https://app.teamtailor.com/login",
                "https://support.teamtailor.com/en/articles/11171756", "https://www.applytojob.com/"}) {
            assertThat(AtsDetector.detect(vendorPage)).as(vendorPage).isEmpty();
        }
    }

    @Test
    void avaturePortalsOnTheirOwnAndOnEmployerDomains() {
        assertDetected("https://jobs.siemens.com/en_US/externaljobs/SearchJobs", "avature",
                Map.of("host", "jobs.siemens.com", "locale", "en_US", "portal", "externaljobs"));
        assertDetected("<link rel=\"alternate\" type=\"application/rss+xml\" href=\"https://jobs.lenovo.com/en_US/careers/SearchJobs/feed/?jobRecordsPerPage=10\">",
                "avature", Map.of("host", "jobs.lenovo.com", "locale", "en_US", "portal", "careers"));
        // job links, with and without the locale and the title slug
        assertDetected("https://jobs.lenovo.com/careers/JobDetail/AI-Developer/76792", "avature",
                Map.of("host", "jobs.lenovo.com", "portal", "careers"));
        assertDetected("https://jobs.lenovo.com/en_US/careers/JobDetail/85185", "avature",
                Map.of("host", "jobs.lenovo.com", "locale", "en_US", "portal", "careers"));
        assertDetected("https://acme.avature.net/careers/SearchJobs", "avature", Map.of("host", "acme.avature.net", "portal", "careers"));
        // what the reader makes of a job link without a locale
        AvatureFeed.Portal p = AvatureFeed.portal(com.jobhunter.util.Json.parse(com.jobhunter.util.Json.write(
                detect("https://jobs.lenovo.com/careers/JobDetail/AI-Developer/76792").params())));
        assertThat(p.feed("java")).isEqualTo("https://jobs.lenovo.com/en_US/careers/SearchJobs/feed/?search=java&jobRecordsPerPage=20");
        // local addresses are never a portal
        assertThat(AtsDetector.detect("https://localhost/en_US/careers/SearchJobs")).isEmpty();
        assertThat(AtsDetector.detect("https://127.0.0.1/careers/JobDetail/x/1")).isEmpty();
    }

    @Test
    void systemsWithoutAReadableFeedAreRecognisedButNotRead() {
        assertDetected("https://upgrad.darwinbox.in/ms/candidate/careers", "darwinbox", Map.of("host", "upgrad.darwinbox.in"));
        assertDetected("https://lighthouse.darwinbox.com/ms/candidatev2/main/careers/allJobs", "darwinbox",
                Map.of("host", "lighthouse.darwinbox.com"));
        assertDetected("https://careers-acme.icims.com/jobs/search?ss=1", "icims", Map.of("host", "careers-acme.icims.com"));
        assertDetected("https://ats.rippling.com/rippling/jobs", "rippling", Map.of("token", "rippling"));
        assertDetected("https://ats.rippling.com/en-GB/acme/jobs/84d388b6", "rippling", Map.of("token", "acme"));
        assertDetected("https://ats.rippling.com/api/v2/board/acme/jobs?page=0", "rippling", Map.of("token", "acme"));
        assertThat(AtsDetector.detect("https://www.darwinbox.com/ms/candidate/careers")).isEmpty();
        for (String type : new String[] {"darwinbox", "icims", "rippling"}) {
            assertThat(AtsFeeds.supports(type)).as(type).isFalse();
        }
    }

    @Test
    void everyNewReaderIsRegistered() {
        for (String type : new String[] {"phenom", "taleo", "zohorecruit", "freshteam", "jobvite", "personio", "teamtailor",
                "jazzhr", "pinpoint", "avature", "radancy"}) {
            assertThat(AtsFeeds.supports(type)).as(type).isTrue();
        }
        // a search word goes to the server only where the system takes one
        for (String type : new String[] {"phenom", "taleo", "jobvite", "avature"}) assertThat(AtsFeeds.searchCapable(type)).as(type).isTrue();
        for (String type : new String[] {"zohorecruit", "freshteam", "personio", "teamtailor", "jazzhr", "pinpoint", "radancy"}) {
            assertThat(AtsFeeds.searchCapable(type)).as(type).isFalse();
        }
        assertThat(AtsFeeds.supports(null)).isFalse();
        assertThat(AtsFeeds.supports("phenom?")).isFalse();      // marked incomplete after a failed read
    }

    // ---------------------------------------------------------------- careers pages

    @Test
    void phenomSitesWinOverTheApplyLinksInTheirPages() {
        AtsDetector.Detected d = AtsDetector.detectPage("https://careers.cisco.com/global/en/search-results",
                AtsFixtures.read("phenom-page.html")).orElseThrow();
        assertThat(d.type()).isEqualTo("phenom");      // the page also links Cisco's Workday apply pages
        assertThat(d.params()).isEqualTo(Map.of("host", "careers.cisco.com", "refNum", "CISCISGLOBAL", "locale", "en_global",
                "country", "global"));
        assertThat(AtsDetector.phenom("var phApp = phApp || {\"widgetApiEndpoint\":\"https://careers.example.com/widgets\","
                + "\"locale\":\"en_us\",\"country\":\"us\",\"refNum\":\"EX1US\"};").orElseThrow().params())
                .isEqualTo(Map.of("host", "careers.example.com", "refNum", "EX1US", "locale", "en_us", "country", "us"));
        // no site id, a local address, or a broken object: not a Phenom site the app can read
        assertThat(AtsDetector.phenom("var phApp = phApp || {\"widgetApiEndpoint\":\"https://careers.example.com/widgets\",\"x\":1};")).isEmpty();
        assertThat(AtsDetector.phenom("var phApp = phApp || {\"widgetApiEndpoint\":\"http://localhost:8080/widgets\",\"refNum\":\"X1\"};")).isEmpty();
        assertThat(AtsDetector.phenom("var phApp = phApp || {\"widgetApiEndpoint\": broken, \"refNum\":\"X1\"};")).isEmpty();
    }

    @Test
    void systemsOnTheEmployersOwnDomain() {
        assertThat(AtsDetector.detectPage("https://careers.unitedhealthgroup.com/",
                "<script src=\"https://tbcdn.talentbrew.com/company/34088/js/main.js\"></script>"))
                .contains(new AtsDetector.Detected("radancy", Map.of("host", "careers.unitedhealthgroup.com")));
        assertThat(AtsDetector.detectPage("https://jobs.sap.com/search/", "<a href=\"/services/rss/job/?locale=en_US&keywords=java\">RSS</a>"))
                .contains(new AtsDetector.Detected("successfactors", Map.of("host", "jobs.sap.com")));
        assertThat(AtsDetector.detectPage("https://careers.acme.com/jobs", "<script src=\"https://assets-aws.teamtailor-cdn.com/x.js\"></script>"
                + "<link rel=\"alternate\" type=\"application/rss+xml\" title=\"Jobs\" href=\"https://careers.acme.com/jobs.rss\">"))
                .contains(new AtsDetector.Detected("teamtailor", Map.of("host", "careers.acme.com")));
        // a Teamtailor feed of another site is not this site's
        assertThat(AtsDetector.detectPage("https://careers.acme.com/jobs",
                "<p>teamtailor</p><a href=\"https://elsewhere.example.com/jobs.rss\">feed</a>")).isEmpty();
        // Zoho Recruit behind the employer's domain; the page's link to Zoho's own careers site is not taken
        Map<String, String> zoho = new LinkedHashMap<>();
        zoho.put("host", "careers.zohocorp.com");
        zoho.put("portal", "Careers");
        assertThat(AtsDetector.detectPage("https://careers.zohocorp.com/jobs/Careers", AtsFixtures.read("zohorecruit-careers.html")))
                .contains(new AtsDetector.Detected("zohorecruit", zoho));
        // nothing known, and a page that only mentions a system
        assertThat(AtsDetector.detectPage("https://www.example.com/careers", "<html><body>Join us! We use Teamtailor.</body></html>")).isEmpty();
        assertThat(AtsDetector.detectPage("not a url", "<html></html>")).isEmpty();
    }

    // ---------------------------------------------------------------- the older systems keep their readers

    @Test
    void existingSystemsAreNotMistakenForTheNewOnes() {
        Map<String, String> links = new LinkedHashMap<>();
        links.put("https://boards.greenhouse.io/airbnb", "greenhouse");
        links.put("https://job-boards.greenhouse.io/airbnb/jobs/7212345", "greenhouse");
        links.put("https://jobs.lever.co/meesho/1f2e3d4c-aaaa-bbbb-cccc-1234567890ab", "lever");
        links.put("https://jobs.ashbyhq.com/snowflake", "ashby");
        links.put("https://visa.wd5.myworkdayjobs.com/en-US/Visa/job/Bangalore/Java-Developer_R123", "workday");
        links.put("https://jobs.smartrecruiters.com/Visa/744000012345678-java-developer", "smartrecruiters");
        links.put("https://careers.smartrecruiters.com/BoschGroup", "smartrecruiters");
        links.put("https://eofe.fa.us2.oraclecloud.com/hcmUI/CandidateExperience/en/sites/BNY-Careers/job/123", "oracle");
        links.put("https://apply.workable.com/huggingface/j/ABC123/", "workable");
        links.put("https://box8.recruitee.com/o/java-developer", "recruitee");
        links.put("https://acme.breezy.hr/p/123-java-developer", "breezy");
        links.put("https://acme.bamboohr.com/careers/42", "bamboohr");
        links.put("https://signzy.keka.com/careers/jobdetails/12345", "keka");
        links.put("https://jobs.sap.com/services/rss/job/?locale=en_US&keywords=java", "successfactors");
        links.put("https://www.amazon.jobs/en/jobs/2712345/sde", "amazon");
        links.put("https://fao.taleo.net/careersection/fao_external/jobdetail.ftl?job=2602528&lang=en", "taleo");
        for (Map.Entry<String, String> e : links.entrySet()) {
            assertThat(detect(e.getKey()).type()).as(e.getKey()).isEqualTo(e.getValue());
        }

        // careers pages of the older systems, with stray mentions of the newer ones
        Map<String, String> pages = new LinkedHashMap<>();
        pages.put("<script src=\"https://boards.greenhouse.io/embed/job_board/js?for=acme\"></script>"
                + "<a href=\"https://www.teamtailor.com/\">Teamtailor</a>", "greenhouse");
        pages.put("<a href=\"https://acme.wd3.myworkdayjobs.com/en-US/External\">Jobs</a>"
                + "<a href=\"https://jobs.acme.com/en_US/careers/JobDetail/x\">old</a>", "workday");
        pages.put("<iframe src=\"https://acme.keka.com/careers/\"></iframe><a href=\"https://www.pinpointhq.com\">x</a>", "keka");
        pages.put("<a href=\"https://careers.acme.com/services/rss/job/?locale=en_US\">RSS</a>"
                + "<a href=\"https://acme.avature.net/careers\">partners</a>", "successfactors");
        pages.put("<a href=\"https://jobs.lever.co/acme\">Open roles</a> <a href=\"https://app.jazz.co/\">JazzHR</a>", "lever");
        for (Map.Entry<String, String> e : pages.entrySet()) {
            Optional<AtsDetector.Detected> d = AtsDetector.detectPage("https://www.acme.com/careers", e.getKey());
            assertThat(d).as(e.getKey()).isPresent();
            assertThat(d.get().type()).as(e.getKey()).isEqualTo(e.getValue());
        }
    }
}
