package com.jobhunter.source.ats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Json;

class RadancyFeedTest {

    private static final String HOST = "careers.unitedhealthgroup.com";

    private static RadancyFeed.Entry entry(String city, String titleSlug, long id) {
        return new RadancyFeed.Entry("https://" + HOST + "/job/" + city + "/" + titleSlug + "/34088/" + id, city, titleSlug, id);
    }

    @Test
    void sitemapJobLinksNewestFirst() {
        List<RadancyFeed.Entry> entries = RadancyFeed.parseSitemap(AtsFixtures.read("radancy-sitemap.xml"), HOST);
        assertThat(entries).hasSize(5);                     // the category page is not a job
        RadancyFeed.Entry newest = entries.get(0);
        assertThat(newest.id()).isEqualTo(104914197616L);
        assertThat(newest.cityName()).isEqualTo("Bengaluru");
        assertThat(newest.title()).isEqualTo("Manager Tech Project Or Program Management");
        assertThat(newest.url()).isEqualTo("https://careers.unitedhealthgroup.com/job/bengaluru/manager-tech-project-or-program-management/34088/104914197616");
        assertThat(entries.get(4).id()).isEqualTo(97617457664L);
        // job links of another host are not this company's
        assertThat(RadancyFeed.parseSitemap(AtsFixtures.read("radancy-sitemap.xml"), "jobs.intuit.com")).isEmpty();
    }

    @Test
    void sitemapIndexChildrenOnTheSameHostOnly() {
        String index = "<sitemapindex><sitemap><loc>https://careers.unitedhealthgroup.com/sitemap1.xml</loc></sitemap>"
                + "<sitemap><loc>https://elsewhere.example.net/sitemap.xml</loc></sitemap></sitemapindex>";
        assertThat(RadancyFeed.childSitemaps(index, HOST)).containsExactly("https://careers.unitedhealthgroup.com/sitemap1.xml");
        assertThat(RadancyFeed.parseSitemap(index, HOST)).isEmpty();
    }

    @Test
    void planReadsPagesOnlyForNewPromisingJobsInAllowedPlaces() {
        RadancyFeed.Entry newJava = entry("bengaluru", "java-developer", 105);
        RadancyFeed.Entry newBackend = entry("pune", "backend-engineer", 104);
        RadancyFeed.Entry lead = entry("noida", "software-engineering-lead-java", 103);
        RadancyFeed.Entry abroad = entry("indianapolis", "java-developer", 102);
        RadancyFeed.Entry stored = entry("hyderabad", "java-developer", 101);
        FeedContext cx = AtsFixtures.context(Set.of(stored.url())::contains, 1);

        List<RadancyFeed.Pick> plan = RadancyFeed.plan(List.of(newJava, newBackend, lead, abroad, stored), cx);

        // Indianapolis is not India; the second new developer job is over this read's page budget and waits
        assertThat(plan).extracting(p -> p.entry().url()).containsExactly(newJava.url(), lead.url(), stored.url());
        assertThat(plan).extracting(RadancyFeed.Pick::readPage).containsExactly(true, false, false);
        assertThat(plan).allMatch(RadancyFeed.Pick::india);
    }

    @Test
    void jobFromItsLinkAndFromItsPage() {
        RadancyFeed.Entry e = RadancyFeed.parseSitemap(AtsFixtures.read("radancy-sitemap.xml"), HOST).get(4);
        RawJob link = RadancyFeed.fromLink(e, "Optum", true).build();
        assertThat(link.title()).isEqualTo("Software Engineering Lead Java");
        assertThat(link.location()).isEqualTo("Noida, India");
        assertThat(link.source()).isEqualTo("radancy");
        assertThat(RadancyFeed.fromLink(entry("eden-prairie", "x", 1), "Optum", false).build().location()).isEqualTo("Eden Prairie");

        JobPostingLd.Posting d = JobPostingLd.read(AtsFixtures.read("radancy-job.html")).orElseThrow();
        RawJob page = RadancyFeed.fromPage(e, "Optum", true, d).build();
        assertThat(page.title()).isEqualTo("Software Engineering Lead - Java");
        assertThat(page.location()).isEqualTo("Noida, Uttar Pradesh, India");
        assertThat(page.postedAt()).isEqualTo(Instant.parse("2026-12-21T18:30:00Z"));   // 22 Dec, start of the day in India
        assertThat(page.description()).contains("Optum is a global organization");
        assertThat(page.url()).isEqualTo(e.url());
    }

    @Test
    void jobLinksAfterALanguageSegment() {
        // careers.amgen.com and careers.mckesson.com: /sitemap.xml moves to /en/sitemap.xml, whose job links are /en/job/...
        String xml = "<urlset><url><loc>https://careers.amgen.com/en/category/engineering-jobs/87/8497280/1</loc></url>"
                + "<url><loc>https://careers.amgen.com/en/job/hyderabad/senior-manager-data-acquisition-ecoa-and-irt/87/104913122352</loc></url>"
                + "<url><loc>https://careers.amgen.com/en-gb/job/uxbridge/scientist/87/104913122353</loc></url>"
                + "<url><loc>https://careers.amgen.com/job/thousand-oaks/grad-intern/87/104913124928</loc></url>"
                + "<url><loc>https://careers.amgen.com/english/job/x/y/87/1</loc></url>"
                + "<url><loc>https://elsewhere.example.net/en/job/hyderabad/java/87/2</loc></url></urlset>";
        List<RadancyFeed.Entry> entries = RadancyFeed.parseSitemap(xml, "careers.amgen.com");
        assertThat(entries).extracting(RadancyFeed.Entry::id).containsExactly(104913124928L, 104913122353L, 104913122352L);
        RadancyFeed.Entry hyd = entries.get(2);
        assertThat(hyd.cityName()).isEqualTo("Hyderabad");
        assertThat(hyd.title()).isEqualTo("Senior Manager Data Acquisition Ecoa And Irt");
        assertThat(hyd.url()).isEqualTo("https://careers.amgen.com/en/job/hyderabad/senior-manager-data-acquisition-ecoa-and-irt/87/104913122352");
    }

    @Test
    void aJobWhosePageShowedAForeignPlaceIsLeftOutLater() {
        // "multiple-locations" passes the place rules as an unknown place; its page then shows where it really is
        RadancyFeed.Entry multi = entry("multiple-locations", "java-developer-review-test", 901);
        RadancyFeed.Entry pune = entry("pune", "java-developer-review-test", 902);
        FeedContext first = AtsFixtures.context(u -> false, 1);
        assertThat(RadancyFeed.plan(List.of(multi, pune), first)).extracting(p -> p.entry().url()).containsExactly(multi.url());
        first.pageRead(multi.url(), "New York, NY, US");

        FeedContext next = AtsFixtures.context(u -> false, 1);
        List<RadancyFeed.Pick> plan = RadancyFeed.plan(List.of(multi, pune), next);
        assertThat(plan).extracting(p -> p.entry().url()).containsExactly(pune.url());
        assertThat(plan.get(0).readPage()).isTrue();
    }

    @Test
    void garbageSitemapsNeverThrow() {
        for (String junk : List.of("", "<html><body>503 Service Unavailable</body></html>", "{\"urlset\":1}",
                "<urlset><url><loc>https://" + HOST + "/job/a/b/34088/99999999999999999999999</loc></url>"
                        + "<url><loc>https://" + HOST + "/job/a/b/c/1</loc></url><url><loc> </loc></url></urlset>",
                "<sitemapindex><sitemap><loc>http://" + HOST + "/plain-http.xml</loc></sitemap>"
                        + "<sitemap><loc>https://127.0.0.1/sitemap.xml</loc></sitemap></sitemapindex>")) {
            assertThat(RadancyFeed.parseSitemap(junk, HOST)).isEmpty();
            assertThat(RadancyFeed.childSitemaps(junk, HOST)).isEmpty();
        }
        assertThat(RadancyFeed.parseSitemap(null, HOST)).isEmpty();
        assertThat(RadancyFeed.childSitemaps(null, HOST)).isEmpty();
    }

    @Test
    void onlyPublicHostsAreRead() {
        assertThatThrownBy(() -> RadancyFeed.read(AtsFixtures.context(u -> false, 0), Json.parse("{\"host\":\"192.168.1.10\"}")))
                .hasMessage("feed parameters missing");
    }
}
