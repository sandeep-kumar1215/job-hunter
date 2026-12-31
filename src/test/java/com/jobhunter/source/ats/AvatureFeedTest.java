package com.jobhunter.source.ats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Json;

class AvatureFeedTest {

    @Test
    void feedItemsBecomeJobs() {
        List<RawJob> jobs = AvatureFeed.parseFeed(AtsFixtures.read("avature-feed.xml"), "jobs.lenovo.com", "Lenovo", "java")
                .stream().map(RawJob.Builder::build).toList();
        assertThat(jobs).hasSize(3);
        RawJob j = jobs.get(2);
        assertThat(j.title()).isEqualTo("AI Developer");
        assertThat(j.url()).isEqualTo("https://jobs.lenovo.com/careers/JobDetail/AI-Developer/76792");
        assertThat(j.postedAt()).isEqualTo(Instant.parse("2026-04-28T00:00:00Z"));
        assertThat(j.searchTerm()).isEqualTo("java");
        assertThat(j.source()).isEqualTo("avature");
        assertThat(j.location()).isNull();          // the feed names no place; the job page does
        assertThat(AvatureFeed.parseFeed("<rss><channel><item><title>X</title><link>javascript:x</link></item></channel></rss>",
                "jobs.lenovo.com", "A", "x")).isEmpty();
    }

    @Test
    void jobPagePlaceDescriptionAndDate() {
        AvatureFeed.Detail d = AvatureFeed.parseJobPage(AtsFixtures.read("avature-job.html"));
        assertThat(d.location()).isEqualTo("Bucharest, Romania");
        assertThat(d.description()).contains("Senior Backend Engineer").doesNotContain("WD00105404");
        assertThat(FeedSupport.date(d.date())).isEqualTo(Instant.parse("2026-10-01T18:30:00Z"));
        // a portal with one "Location:" field instead of city and country
        AvatureFeed.Detail one = AvatureFeed.parseJobPage("<div class=\"article__content__view__field\">"
                + "<div class=\"article__content__view__field__label\">Location:</div>"
                + "<div class=\"article__content__view__field__value\">Pune, India</div></div>");
        assertThat(one.location()).isEqualTo("Pune, India");
        assertThat(one.description()).isEmpty();
    }

    @Test
    void newPromisingJobsAreReturnedOnlyWithTheirPageRead() {
        List<RawJob.Builder> found = AvatureFeed.parseFeed("<rss><channel>"
                + item("Java Developer", 1) + item("Backend Engineer", 2) + item("Scrum Master", 3) + item("Spring Developer", 4)
                + "</channel></rss>", "jobs.siemens.com", "Siemens", "java");
        FeedContext cx = AtsFixtures.context("https://jobs.siemens.com/externaljobs/JobDetail/x/4"::equals, 1);

        List<AvatureFeed.Pick> plan = AvatureFeed.plan(found, cx);

        // the first new developer job gets its page (budget 1); the second waits for a later refresh, so it is
        // never stored without a place; the Scrum Master and the stored job come as the feed has them
        assertThat(plan).extracting(p -> p.job().build().title()).containsExactly("Java Developer", "Scrum Master", "Spring Developer");
        assertThat(plan).extracting(AvatureFeed.Pick::readPage).containsExactly(true, false, false);
        // during onboarding every link counts as stored: no job pages, every job returned
        assertThat(AvatureFeed.plan(found, AtsFixtures.context(u -> true, 4))).hasSize(4).noneMatch(AvatureFeed.Pick::readPage);
    }

    private static String item(String title, int id) {
        return "<item><title><![CDATA[" + title + "]]></title><link>https://jobs.siemens.com/externaljobs/JobDetail/x/" + id
                + "</link><pubDate>Wed, 03 Feb 2021 00:00:00 +0000</pubDate></item>";
    }

    @Test
    void portalSettingsAndFeedLink() {
        AvatureFeed.Portal p = AvatureFeed.portal(Json.parse("{\"host\":\"jobs.lenovo.com\",\"locale\":\"en_US\",\"portal\":\"careers\"}"));
        assertThat(p.feed("java developer"))
                .isEqualTo("https://jobs.lenovo.com/en_US/careers/SearchJobs/feed/?search=java+developer&jobRecordsPerPage=20");
        // detected from a job link that has no locale: the reader uses en_US; odd values never reach the URL
        assertThat(AvatureFeed.portal(Json.parse("{\"host\":\"jobs.lenovo.com\",\"portal\":\"careers\"}")).locale()).isEqualTo("en_US");
        assertThat(AvatureFeed.portal(Json.parse("{\"host\":\"jobs.lenovo.com\",\"locale\":\"../x\",\"portal\":\"careers\"}")).locale())
                .isEqualTo("en_US");
        assertThatThrownBy(() -> AvatureFeed.read(AtsFixtures.context(u -> false, 0),
                Json.parse("{\"host\":\"localhost\",\"portal\":\"careers\"}"), List.of("java"))).hasMessage("feed parameters missing");
        assertThatThrownBy(() -> AvatureFeed.read(AtsFixtures.context(u -> false, 0),
                Json.parse("{\"host\":\"jobs.lenovo.com\",\"portal\":\"a/b\"}"), List.of("java"))).hasMessage("feed parameters missing");
    }

    // ---------------------------------------------------------------- review fixes

    private static String itemAt(String title, String link, String date) {
        return "<item><title><![CDATA[" + title + "]]></title><link>" + link + "</link>"
                + (date == null ? "" : "<pubDate>" + date + "</pubDate>") + "</item>";
    }

    @Test
    void feedLinksOffThePortalAreNeverReadAndTrackingQueriesAreDropped() {
        String rss = "<rss><channel>"
                + itemAt("Java Developer", "https://127.0.0.1/careers/JobDetail/x/1", null)
                + itemAt("Java Developer", "https://evil.example.net/careers/JobDetail/x/2", null)
                + itemAt("Java Developer", "https://jobs.lenovo.com.evil.example.net/careers/JobDetail/x/3", null)
                + itemAt("Java Developer", "https://jobs.lenovo.com/careers/JobDetail/Java-Developer/4?qtvc=abc123#top", null)
                + itemAt("Java Developer", "https://lenovo.avature.net/careers/JobDetail/Java-Developer/5", null)
                + "</channel></rss>";
        List<RawJob> jobs = AvatureFeed.parseFeed(rss, "jobs.lenovo.com", "Lenovo", "java").stream().map(RawJob.Builder::build).toList();
        // robots.txt on Avature portals forbids "qtvc=" links; the JobDetail path alone names the job
        assertThat(jobs).extracting(RawJob::url).containsExactly(
                "https://jobs.lenovo.com/careers/JobDetail/Java-Developer/4", "https://lenovo.avature.net/careers/JobDetail/Java-Developer/5");
    }

    @Test
    void theJobPagesOwnDateBeatsTheFeedDate() {
        // jobs.siemens.com 2026-12-22: the feed dates job 525910 "Wed, 03 Feb 2021"; its page says "Posted since 15-Oct-2026"
        RawJob.Builder b = AvatureFeed.parseFeed("<rss><channel>" + itemAt("Full Stack Dev (Angular + C#) 3-6 Y",
                "https://jobs.siemens.com/externaljobs/JobDetail/Full-Stack-Dev-Angular-C-3-6-Y/525910", "Wed, 03 Feb 2021 00:00:00 +0000")
                + "</channel></rss>", "jobs.siemens.com", "Siemens", "java").get(0);
        assertThat(b.build().postedAt()).isEqualTo(Instant.parse("2021-02-03T00:00:00Z"));
        AvatureFeed.Detail d = AvatureFeed.parseJobPage("<div class=\"article__content__view__field\">"
                + "<div class=\"article__content__view__field__label\">Posted since</div>"
                + "<div class=\"article__content__view__field__value\">15-Oct-2026</div></div>"
                + "<div class=\"article__content__view__field\"><div class=\"article__content__view__field__label\">Location(s)</div>"
                + "<div class=\"article__content__view__field__value\"><ul><li>Chennai - Tamil Nadu - India</li></ul></div></div>");
        RawJob j = AvatureFeed.withPage(b, d).build();
        assertThat(j.postedAt()).isEqualTo(Instant.parse("2026-10-14T18:30:00Z"));      // 15 Oct, start of the day in India
        assertThat(j.location()).isEqualTo("Chennai - Tamil Nadu - India");
        // a page without a readable date keeps the feed's
        RawJob.Builder k = AvatureFeed.parseFeed("<rss><channel>" + itemAt("Java Developer", "https://jobs.siemens.com/x/JobDetail/y/1",
                "Mon, 09 Feb 2026 00:00:00 +0000") + "</channel></rss>", "jobs.siemens.com", "Siemens", "java").get(0);
        assertThat(AvatureFeed.withPage(k, new AvatureFeed.Detail("", "", "soon")).build().postedAt())
                .isEqualTo(Instant.parse("2026-02-09T00:00:00Z"));
    }

    @Test
    void aJobWhosePageShowedAForeignPlaceDoesNotTakeThePageBudgetAgain() {
        // Lenovo's "java" feed starts with jobs in Warsaw and elsewhere: they are never stored, so without a memory the
        // same ones would be read on every refresh and the Indian jobs further down would never get their page
        String warsaw = "https://jobs.review-test-avature.com/careers/JobDetail/AI-Developer/76792";
        String pune = "https://jobs.review-test-avature.com/careers/JobDetail/Java-Developer/80001";
        List<RawJob.Builder> found = AvatureFeed.parseFeed("<rss><channel>" + itemAt("AI Developer", warsaw, null)
                + itemAt("Java Developer", pune, null) + "</channel></rss>", "jobs.review-test-avature.com", "Lenovo", "java");

        FeedContext first = AtsFixtures.context(u -> false, 1);
        assertThat(AvatureFeed.plan(found, first)).extracting(p -> p.job().build().url(), AvatureFeed.Pick::readPage)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(warsaw, true));
        first.pageRead(warsaw, "Warsaw, Poland");                   // what read() does after the page

        FeedContext next = AtsFixtures.context(u -> false, 1);
        List<AvatureFeed.Pick> plan = AvatureFeed.plan(found, next);
        assertThat(plan).extracting(p -> p.job().build().url(), AvatureFeed.Pick::readPage)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(warsaw, false), org.assertj.core.groups.Tuple.tuple(pune, true));
        assertThat(plan.get(0).job().build().location()).isEqualTo("Warsaw, Poland");   // dropped by the place rule when stored

        // a place inside your rules is not remembered
        next.pageRead(pune, "Pune, Maharashtra, India");
        assertThat(next.foreignPlace(pune)).isNull();
        next.pageRead(warsaw, "Pune, India");
        assertThat(next.foreignPlace(warsaw)).isNull();
    }

    @Test
    void garbageNeverThrows() {
        for (String junk : List.of("", "<html><body><h1>502 Bad Gateway</h1></body></html>", "{\"jobs\":[]}", "<rss><channel><item>"
                + "<title></title><link></link></item><item><link>https://jobs.lenovo.com/x</link></item></channel>", "\u0000\u0001<<<>>>")) {
            assertThat(AvatureFeed.parseFeed(junk, "jobs.lenovo.com", "A", "x")).isEmpty();
            AvatureFeed.Detail d = AvatureFeed.parseJobPage(junk);
            assertThat(d.location()).isEmpty();
            assertThat(d.date()).isEmpty();
        }
        assertThat(AvatureFeed.parseFeed(null, "jobs.lenovo.com", "A", "x")).isEmpty();
        assertThat(AvatureFeed.parseJobPage(null).description()).isEmpty();
    }
}
