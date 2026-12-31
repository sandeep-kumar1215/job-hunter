package com.jobhunter.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/** robots.txt parsing and decisions (RFC 9309, as the big crawlers read it), and the per-host cache. No network. */
class RobotsTxtTest {

    private static RobotsTxt.Rules rules(String txt) {
        return RobotsTxt.parse(txt, RobotsTxt.AGENT);
    }

    // ---------------------------------------------------------------- matching

    @Test
    void theLongestMatchingRuleDecidesAndAllowWinsATie() {
        RobotsTxt.Rules r = rules("User-agent: *\nDisallow: /services/\nAllow: /services/rss/\nDisallow: /services/rss/job/private\n");
        assertThat(r.allowed("/services/x")).isFalse();
        assertThat(r.allowed("/services/rss/job/?locale=en_US&keywords=java")).isTrue();
        assertThat(r.allowed("/services/rss/job/private/1")).isFalse();
        assertThat(r.allowed("/other")).isTrue();
        assertThat(r.allowed("")).isTrue();
        assertThat(r.decisive("/services/rss/x")).isEqualTo(new RobotsTxt.Rule("/services/rss/", true));
        // patterns of equal length: Allow wins, in either order
        assertThat(rules("User-agent: *\nDisallow: /page\nAllow: /page\n").allowed("/page")).isTrue();
        assertThat(rules("User-agent: *\nAllow: /page\nDisallow: /page\n").allowed("/page")).isTrue();
        assertThat(rules("User-agent: *\nAllow: /page\nDisallow: /page/\n").allowed("/page/x")).isFalse();
        // Disallow: / blocks everything; an Allow for one path opens just that
        RobotsTxt.Rules all = rules("User-agent: *\nDisallow: /\nAllow: /en/job/\n");
        assertThat(all.allowed("/")).isFalse();
        assertThat(all.allowed("/en/search-jobs")).isFalse();
        assertThat(all.allowed("/en/job/hyderabad/x/87/1")).isTrue();
    }

    @Test
    void wildcardsAndTheEndAnchor() {
        RobotsTxt.Rules r = rules("User-agent: *\nDisallow: /*.php$\nDisallow: /*sessionid=\nDisallow: /fish*\nAllow: /fish/ok$\n"
                + "Disallow: /*/px-widgets\nDisallow: *qtvc=\n");
        assertThat(r.allowed("/index.php")).isFalse();
        assertThat(r.allowed("/a/b/index.php")).isFalse();
        assertThat(r.allowed("/index.php?x=1")).isTrue();            // "$": the path must end there (the query counts)
        assertThat(r.allowed("/index.php5")).isTrue();
        assertThat(r.allowed("/search?q=1&sessionid=2")).isFalse();
        assertThat(r.allowed("/fish")).isFalse();
        assertThat(r.allowed("/fishheads/catfish.php")).isFalse();
        assertThat(r.allowed("/Fish.asp")).isTrue();                  // paths are case-sensitive
        assertThat(r.allowed("/fish/ok")).isTrue();                   // longer than "/fish*"
        assertThat(r.allowed("/fish/ok/more")).isFalse();
        assertThat(r.allowed("/global/en/px-widgets/x")).isFalse();
        assertThat(r.allowed("/widgets")).isTrue();
        assertThat(r.allowed("/en_US/portal/JobDetail/1?qtvc=abc")).isFalse();
        assertThat(r.allowed("/en_US/portal/JobDetail/1")).isTrue();
        assertThat(RobotsTxt.matches("/anything", "*")).isTrue();
        assertThat(RobotsTxt.matches("/a", "/a$")).isTrue();
        assertThat(RobotsTxt.matches("/ab", "/a$")).isFalse();
        assertThat(RobotsTxt.matches("/a$b", "/a$b")).isTrue();        // "$" inside a pattern is a plain character
        assertThat(RobotsTxt.matches("/x", "/x**")).isTrue();
    }

    @Test
    void percentEncodingIsComparedCanonically() {
        RobotsTxt.Rules r = rules("User-agent: *\nDisallow: /jobs/%7euser\nDisallow: /café\nDisallow: /a%2fb\n");
        assertThat(r.allowed("/jobs/~user/x")).isFalse();             // %7E is "~"
        assertThat(r.allowed("/caf%C3%A9/menu")).isFalse();           // non-ASCII is compared as UTF-8 %XX
        assertThat(r.allowed("/caf%c3%a9")).isFalse();
        assertThat(r.allowed("/a%2Fb")).isFalse();                    // hex case does not matter
        assertThat(r.allowed("/a/b")).isTrue();                       // an encoded "/" is not a "/"
        assertThat(RobotsTxt.canonical("/a b/%41%2f%zz")).isEqualTo("/a%20b/A%2F%zz");
    }

    // ---------------------------------------------------------------- groups

    @Test
    void theMostSpecificGroupForTheAppApplies() {
        String txt = "User-agent: *\nDisallow: /\n\nUser-agent: JobHunter\nDisallow: /private/\n\nUser-agent: Googlebot\nAllow: /\n";
        RobotsTxt.Rules prefix = rules(txt);                         // "JobHunter" is a prefix of the app's name
        assertThat(prefix.group()).isEqualTo("jobhunter");
        assertThat(prefix.allowed("/jobs")).isTrue();
        assertThat(prefix.allowed("/private/x")).isFalse();
        // the app's full name (any case, with a version) beats the prefix, wherever it stands
        RobotsTxt.Rules full = rules(txt + "\nUser-agent: JOBHUNTERLOCAL/2.0\nDisallow: /api/\n");
        assertThat(full.group()).isEqualTo("jobhunterlocal");
        assertThat(full.allowed("/private/x")).isTrue();
        assertThat(full.allowed("/api/apply/v2/jobs")).isFalse();
        // another bot's name that merely starts like the app's is not the app
        RobotsTxt.Rules other = rules("User-agent: JobHunterLocalBot\nDisallow: /\n\nUser-agent: *\nDisallow: /x\n");
        assertThat(other.group()).isEqualTo("*");
        assertThat(other.allowed("/jobs")).isTrue();
        // only other bots' groups: nothing applies, everything is allowed
        RobotsTxt.Rules none = rules("User-agent: Googlebot\nDisallow: /\n");
        assertThat(none.group()).isNull();
        assertThat(none.allowed("/")).isTrue();
    }

    @Test
    void groupsShareUserAgentLinesAndMerge() {
        RobotsTxt.Rules r = rules("User-agent: a-bot\nUser-agent: *\nDisallow: /one\n\nUser-agent: b-bot\nDisallow: /x\n\n"
                + "User-agent: *\nDisallow: /two\n");
        assertThat(r.allowed("/one")).isFalse();
        assertThat(r.allowed("/two")).isFalse();
        assertThat(r.allowed("/x")).isTrue();
        // a User-agent line after rules starts a new group; one before any rule joins the current group
        RobotsTxt.Rules s = rules("User-agent: googlebot\nDisallow: /g\nUser-agent: *\nDisallow: /all\n");
        assertThat(s.allowed("/g")).isTrue();
        assertThat(s.allowed("/all")).isFalse();
    }

    @Test
    void lenientSyntaxIsReadAsCrawlersReadIt() {
        String txt = "\uFEFFuser-AGENT: *\r\n# a comment line\r\nDISALLOW: /a # a trailing comment\r\n"
                + "Sitemap: https://x.example.com/sitemap.xml\r\nCrawl-delay: 5\rDisallow: /b\n"
                + "Dissallow: /typo\nuser agent: other-bot\nDisallow /c\n";
        RobotsTxt.Rules r = rules(txt);
        assertThat(r.group()).isEqualTo("*");
        assertThat(r.allowed("/a")).isFalse();                       // BOM, CRLF, case, comment
        assertThat(r.allowed("/b")).isFalse();                       // Sitemap / Crawl-delay do not end the group; CR alone
        assertThat(r.allowed("/typo")).isFalse();                    // a common misspelling
        assertThat(r.allowed("/c")).isTrue();                        // "Disallow /c" belongs to other-bot
        assertThat(r.allowed("/sitemap.xml")).isTrue();
        // a path without its leading slash, and spaces around the colon
        assertThat(rules("User-agent : *\nDisallow :   services/\n").allowed("/services/rss")).isFalse();
    }

    @Test
    void emptyGarbageAndHtmlFilesAllowEverything() {
        for (String junk : List.of("", "   \n\n", "<html><body><h1>Not Found</h1></body></html>",
                "\u0000\u0001 garbage ::: ##", "Disallow: /\nAllow: /x\n",   // rules before any User-agent line
                "User-agent: *\nDisallow:\n", "User-agent:\nDisallow: /\n", "User-agent: *\nAllow: /\n", "\uFEFF")) {
            assertThat(rules(junk).allowed("/services/rss/job/")).as(junk).isTrue();
        }
        assertThat(rules(null).allowed("/")).isTrue();
    }

    @Test
    void onlyTheFirst512KbAreRead() {
        String pad = "#" + "x".repeat(RobotsTxt.MAX_BYTES) + "\n";
        RobotsTxt.Rules r = rules("User-agent: *\nDisallow: /early\n" + pad + "Disallow: /late\n");
        assertThat(r.allowed("/early")).isFalse();
        assertThat(r.allowed("/late")).isTrue();
    }

    // ---------------------------------------------------------------- fetching and the cache

    /** Answers with whatever the test sets, and counts the requests. */
    private static final class FakeFetcher implements RobotsTxt.Fetcher {
        final List<String> urls = Collections.synchronizedList(new ArrayList<>());
        volatile RobotsTxt.Fetch answer;

        FakeFetcher(RobotsTxt.Fetch answer) {
            this.answer = answer;
        }

        @Override
        public RobotsTxt.Fetch fetch(String robotsUrl) {
            urls.add(robotsUrl);
            return answer;
        }
    }

    private static final class TestClock extends Clock {
        Instant now = Instant.parse("2026-12-22T10:00:00Z");

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }

        void advance(Duration d) {
            now = now.plus(d);
        }
    }

    private static final String EY = "User-agent: *\nDisallow: /services/\nDisallow: /*?*keywords=secret\n";

    @Test
    void aDisallowedAddressGetsAPlainMessage() {
        FakeFetcher f = new FakeFetcher(new RobotsTxt.Fetch(200, EY, null));
        RobotsTxt robots = new RobotsTxt(f, new TestClock());
        RobotsTxt.Verdict v = robots.check("https://careers.ey.com/services/rss/job/?locale=en_US&keywords=java");
        assertThat(v.allowed()).isFalse();
        assertThat(v.host()).isEqualTo("careers.ey.com");
        assertThat(v.path()).isEqualTo("/services/rss/job/");
        assertThat(v.message()).isEqualTo("Not read: robots.txt of careers.ey.com disallows /services/rss/job/ (link only)");
        assertThat(robots.check("https://careers.ey.com/ey/job/Bengaluru-Java/1/").allowed()).isTrue();
        assertThat(robots.check("https://careers.ey.com/search/?q=1&keywords=secret").allowed()).isFalse();   // the query counts
        assertThat(robots.check("https://careers.ey.com").allowed()).isTrue();
        assertThat(f.urls).containsExactly("https://careers.ey.com/robots.txt");                              // once per host
        // host names in any case share the entry; another port or scheme has its own robots.txt
        robots.check("https://CAREERS.EY.COM/x");
        robots.check("https://careers.ey.com:8443/x");
        robots.check("http://careers.ey.com/x");
        assertThat(f.urls).containsExactly("https://careers.ey.com/robots.txt", "https://careers.ey.com:8443/robots.txt",
                "http://careers.ey.com/robots.txt");
    }

    @Test
    void answersWithoutRules() {
        for (int status : List.of(404, 410, 400, 405, 301)) {
            RobotsTxt.Verdict v = new RobotsTxt(new FakeFetcher(new RobotsTxt.Fetch(status, "", null)), new TestClock())
                    .check("https://jobs.example.com/api/x");
            assertThat(v.allowed()).as("HTTP %d", status).isTrue();
            assertThat(v.message()).as("HTTP %d", status).isNull();
        }
        // refused to the app: unknown, read, and the company says so
        for (int status : List.of(401, 403)) {
            RobotsTxt.Verdict v = new RobotsTxt(new FakeFetcher(new RobotsTxt.Fetch(status, "", null)), new TestClock())
                    .check("https://jobs.example.com/api/x");
            assertThat(v.allowed()).isTrue();
            assertThat(v.note()).isEqualTo("robots.txt of jobs.example.com answered HTTP " + status + ", so its rules could not be checked");
            assertThat(v.message()).isEqualTo(v.note());
        }
        // down for now (5xx, 429, time-out, network error): RFC 9309 2.3.1.4, assume complete disallow until it answers
        for (RobotsTxt.Fetch down : List.of(new RobotsTxt.Fetch(500, "", null), new RobotsTxt.Fetch(503, "", null),
                new RobotsTxt.Fetch(429, "", null), new RobotsTxt.Fetch(0, "", "IOException: Timed out"))) {
            RobotsTxt.Verdict v = new RobotsTxt(new FakeFetcher(down), new TestClock()).check("https://jobs.example.com/api/x");
            assertThat(v.allowed()).isFalse();
            assertThat(v.message()).contains("could not be read").contains("jobs.example.com");
        }
        // a fetcher that fails or answers nothing counts as down
        assertThat(new RobotsTxt(u -> { throw new IllegalStateException("boom"); }, new TestClock()).check("https://a.example.com/x").allowed()).isFalse();
        assertThat(new RobotsTxt(u -> null, new TestClock()).check("https://a.example.com/x").allowed()).isFalse();
    }

    @Test
    void rulesAreKeptADayAndUnknownAnswersAnHour() {
        TestClock clock = new TestClock();
        FakeFetcher f = new FakeFetcher(new RobotsTxt.Fetch(200, EY, null));
        RobotsTxt robots = new RobotsTxt(f, clock);
        assertThat(robots.cached("https://careers.ey.com/x")).isFalse();
        robots.check("https://careers.ey.com/x");
        assertThat(robots.cached("https://careers.ey.com/other")).isTrue();
        clock.advance(Duration.ofHours(23));
        robots.check("https://careers.ey.com/x");
        assertThat(f.urls).hasSize(1);
        clock.advance(Duration.ofHours(2));
        assertThat(robots.cached("https://careers.ey.com/x")).isFalse();
        robots.check("https://careers.ey.com/x");
        assertThat(f.urls).hasSize(2);

        // robots.txt down: asked again within the hour, and the new rules apply at once
        FakeFetcher down = new FakeFetcher(new RobotsTxt.Fetch(503, "", null));
        RobotsTxt r2 = new RobotsTxt(down, clock);
        assertThat(r2.check("https://jobs.example.com/services/x").allowed()).isFalse();
        clock.advance(Duration.ofMinutes(30));
        r2.check("https://jobs.example.com/services/x");
        assertThat(down.urls).hasSize(1);
        clock.advance(Duration.ofMinutes(31));
        down.answer = new RobotsTxt.Fetch(200, EY, null);
        assertThat(r2.check("https://jobs.example.com/services/x").allowed()).isFalse();
        assertThat(down.urls).hasSize(2);
    }

    @Test
    void addressesThatNeedNoRobotsTxt() {
        AtomicInteger calls = new AtomicInteger();
        RobotsTxt robots = new RobotsTxt(u -> {
            calls.incrementAndGet();
            return new RobotsTxt.Fetch(200, "User-agent: *\nDisallow: /\n", null);
        }, new TestClock());
        for (String url : java.util.Arrays.asList("not a url", "ftp://x.example.com/a", "mailto:a@b.c", "/relative/only", null, "")) {
            assertThat(robots.check(url).allowed()).as(String.valueOf(url)).isTrue();
        }
        assertThat(calls).hasValue(0);
    }

    @Test
    void aSchemesOwnPortSharesTheHostsRobotsTxt() {
        FakeFetcher f = new FakeFetcher(new RobotsTxt.Fetch(200, EY, null));
        RobotsTxt robots = new RobotsTxt(f, new TestClock());
        assertThat(robots.check("https://careers.ey.com:443/services/rss/job/").allowed()).isFalse();
        assertThat(robots.check("https://careers.ey.com/services/rss/job/").allowed()).isFalse();
        assertThat(robots.cached("https://careers.ey.com:443/x")).isTrue();
        robots.check("http://careers.ey.com:80/x");
        robots.check("http://careers.ey.com/x");
        robots.check("http://careers.ey.com:443/x");                  // 443 on http is another server
        assertThat(f.urls).containsExactly("https://careers.ey.com/robots.txt", "http://careers.ey.com/robots.txt",
                "http://careers.ey.com:443/robots.txt");
    }

    @Test
    void rulesReadBeforeStayWhileRobotsTxtIsUnreachable() {
        TestClock clock = new TestClock();
        FakeFetcher f = new FakeFetcher(new RobotsTxt.Fetch(200, EY, null));
        RobotsTxt robots = new RobotsTxt(f, clock);
        String feed = "https://careers.ey.com/services/rss/job/?locale=en_US&keywords=java";
        assertThat(robots.check(feed).allowed()).isFalse();
        // a day later the site has trouble: the rules read before still apply (RFC 9309, 2.4), asked again within the hour
        clock.advance(Duration.ofHours(25));
        for (RobotsTxt.Fetch down : List.of(new RobotsTxt.Fetch(503, "", null), new RobotsTxt.Fetch(429, "", null),
                new RobotsTxt.Fetch(0, "", "IOException: Timed out"))) {
            f.answer = down;
            assertThat(robots.check(feed).allowed()).as("%s", down).isFalse();
            assertThat(robots.check(feed).message()).isEqualTo("Not read: robots.txt of careers.ey.com disallows /services/rss/job/ (link only)");
            clock.advance(Duration.ofMinutes(61));
        }
        assertThat(f.urls).hasSize(4);
        // readable again: its new answer counts
        f.answer = new RobotsTxt.Fetch(200, "User-agent: *\nDisallow: /private/\n", null);
        assertThat(robots.check(feed).allowed()).isTrue();

        // "refused to the app" is kept the same way, note and all
        FakeFetcher refused = new FakeFetcher(new RobotsTxt.Fetch(403, "", null));
        RobotsTxt r2 = new RobotsTxt(refused, clock);
        String api = "https://jobs.example.com/api/x";
        assertThat(r2.check(api).note()).contains("HTTP 403");
        clock.advance(Duration.ofHours(25));
        refused.answer = new RobotsTxt.Fetch(500, "", null);
        assertThat(r2.check(api).allowed()).isTrue();
        assertThat(r2.check(api).note()).contains("HTTP 403");
        assertThat(refused.urls).hasSize(2);
        // never read at all (a fetcher that fails): unreachable, not read this time
        assertThat(new RobotsTxt(u -> { throw new IllegalStateException("boom"); }, clock).check(api).allowed()).isFalse();
    }

    @Test
    void oneFetchPerHostWhileManyReadersWaitAndOtherHostsAreNotHeldUp() throws Exception {
        java.util.concurrent.CountDownLatch slowStarted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        List<String> fetched = Collections.synchronizedList(new ArrayList<>());
        RobotsTxt robots = new RobotsTxt(url -> {
            fetched.add(url);
            if (url.startsWith("https://slow.example.com")) {
                slowStarted.countDown();
                if (!release.await(20, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("not released");
            }
            return new RobotsTxt.Fetch(200, "User-agent: *\nDisallow: /private/\n", null);
        }, Clock.systemUTC());
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            List<java.util.concurrent.Future<Boolean>> slow = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                String path = i % 2 == 0 ? "/private/x" : "/jobs";
                slow.add(pool.submit(() -> robots.check("https://slow.example.com" + path).allowed()));
            }
            assertThat(slowStarted.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            // another host is checked at once, while slow.example.com is still being fetched
            assertThat(robots.check("https://fast.example.com/private/y").allowed()).isFalse();
            release.countDown();
            for (int i = 0; i < slow.size(); i++) {
                assertThat(slow.get(i).get(20, java.util.concurrent.TimeUnit.SECONDS)).as("reader %d", i).isEqualTo(i % 2 != 0);
            }
            assertThat(fetched).containsOnlyOnce("https://slow.example.com/robots.txt", "https://fast.example.com/robots.txt");
            assertThat(fetched).hasSize(2);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }
}
