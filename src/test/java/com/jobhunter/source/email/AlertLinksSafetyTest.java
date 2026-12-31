package com.jobhunter.source.email;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * Alert e-mails are untrusted input of up to about 1 MB: no pattern may backtrack for long on hostile text, and a huge
 * link or e-mail must be refused or parsed quickly. A catastrophic pattern would take minutes here, so the limits are
 * loose enough for a busy machine and still catch one.
 */
class AlertLinksSafetyTest {

    private static final int MB = 1 << 20;

    /** Strings built to trip up the path, line and subject patterns: long runs, near-misses and repeated prefixes. */
    private static List<String> hostile() {
        return List.of(
                "1".repeat(MB),
                "1-".repeat(MB / 2),
                "a_".repeat(MB / 2),
                "a.".repeat(MB / 2),
                "/jobs/view/" + "1-".repeat(MB / 2),
                "/job-listings-" + "a1-".repeat(MB / 3),
                "/x/job/" + "a_".repeat(MB / 2),
                "/en-us/site/job/" + "a/".repeat(MB / 2),
                "/us/en/job/" + "a".repeat(MB),
                "/CL0/" + "x".repeat(MB) + "/1/",
                "/v3/" + "A".repeat(MB),
                "/job-detail/" + "a-jobid-".repeat(MB / 8),
                "posted " + "1 ".repeat(MB / 2),
                "(" + "1,".repeat(MB / 2) + " reviews)",
                " \u00b7 a year/".repeat(MB / 12));
    }

    @Test
    void everyPatternStaysFastOnOneMegabyteOfHostileText() {
        List<String> inputs = hostile();
        List<Pattern> patterns = AlertEmailParser.patterns();
        assertThat(patterns).hasSizeGreaterThan(30);
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
            for (Pattern p : patterns) {
                long start = System.nanoTime();
                for (String s : inputs) {
                    p.matcher(s).find();
                    p.matcher(s).matches();
                }
                long ms = (System.nanoTime() - start) / 1_000_000;
                assertThat(ms).as("pattern %s on %d hostile 1 MB inputs", p.pattern(), inputs.size()).isLessThan(10_000);
            }
        });
    }

    /** More shapes: runs of one separator, digits or '%', nested brackets, one letter then a long run, rating tails. */
    private static List<String> moreHostile() {
        return List.of(
                "-".repeat(MB), "/".repeat(MB), "9".repeat(MB), "%".repeat(MB), "%2".repeat(MB / 2),
                "(".repeat(MB / 2) + ")".repeat(MB / 2), "a" + "x".repeat(MB), "/jobs/view/" + "-".repeat(MB),
                "/job-listings-" + "1".repeat(MB), "/x/job/" + "_".repeat(MB), "/careers/job/" + "1".repeat(MB),
                "/" + "a/".repeat(MB / 2) + "job/x/1234567/", " 1.1".repeat(MB / 4) + "x", " (1 reviews)".repeat(MB / 12) + "x",
                "\r\n".repeat(MB / 2) + "\r", "Not disclosed ".repeat(MB / 14));
    }

    @Test
    void everyPatternStaysFastOnMoreHostileShapes() {
        List<String> inputs = moreHostile();
        assertTimeoutPreemptively(Duration.ofSeconds(90), () -> {
            for (Pattern p : AlertEmailParser.patterns()) {
                long start = System.nanoTime();
                for (String s : inputs) {
                    p.matcher(s).find();
                    p.matcher(s).matches();
                }
                long ms = (System.nanoTime() - start) / 1_000_000;
                assertThat(ms).as("pattern %s on %d more hostile 1 MB inputs", p.pattern(), inputs.size()).isLessThan(15_000);
            }
        });
    }

    @Test
    void deeplyNestedMailsAndHugeQueriesStayCheap() {
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
            // 1 MB of nested <div>s with 300 job links at growing depth: marking each link's ancestors used to cost
            // depth x jobs in time and memory (about 25 s and over a GB here); now each element is marked at most twice
            int depth = 200_000;
            StringBuilder d = new StringBuilder("<html><body>");
            for (int i = 0; i < depth; i++) {
                d.append("<div>");
                if (i % (depth / 300) == 0) {
                    d.append("<a href=\"https://www.linkedin.com/comm/jobs/view/40").append(10_000_000 + i).append("/\">Java Developer ").append(i).append("</a>");
                }
            }
            long start = System.nanoTime();
            List<?> jobs = AlertEmailParser.parse("linkedin", d.toString(), Instant.now());
            long ms = (System.nanoTime() - start) / 1_000_000;
            assertThat(jobs).hasSize(300);
            assertThat(ms).as("deep nesting").isLessThan(15_000);
            // A link with a 16 KB query of "&&&..." used to cost one scan of the rest per part, for every parameter looked up
            String q = "https://www.example.com/x?" + "a&".repeat(8_000);
            start = System.nanoTime();
            for (int i = 0; i < 200; i++) assertThat(AlertEmailParser.canonical(q + i)).isNull();
            ms = (System.nanoTime() - start) / 1_000_000;
            assertThat(ms).as("200 links with a 16 KB query").isLessThan(10_000);
        });
    }

    @Test
    void hugeLinksAndHugeMailsAreHandledQuickly() {
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
            // Subjects are read only up to 1,000 characters
            assertThat(AlertEmailParser.looksLikeAlertSubject("New jobs for you: " + "1".repeat(MB))).isTrue();
            assertThat(AlertEmailParser.looksLikeAlertSubject("1".repeat(2_000) + " new jobs for you")).isFalse();
            for (String s : hostile()) {
                AlertEmailParser.looksLikeAlertSubject(s);
                assertThat(AlertEmailParser.canonical("https://www.naukri.com" + s)).isNull();    // over the link size limit
                assertThat(AlertEmailParser.canonical("https://www.naukri.com" + s.substring(0, 16_000))).isNull();
                assertThat(AlertEmailParser.canonical("https://x.wd1.myworkdayjobs.com" + s.substring(0, 16_000))).isNull();
                assertThat(AlertEmailParser.canonical("https://et.example.com/CL0/" + s.substring(0, 16_000))).isNull();
            }
            // ~1 MB e-mail: thousands of near-miss links, deep nesting, one real job and long text
            StringBuilder html = new StringBuilder("<html><body>");
            for (int i = 0; i < 3000; i++) {
                html.append("<div><a href=\"https://www.naukri.com/job-listings-").append("a1-".repeat(30)).append(i)
                        .append("\">near miss ").append(i).append("</a><span>").append("x".repeat(150)).append("</span></div>");
            }
            html.append("<div>".repeat(400)).append("<a href=\"https://www.linkedin.com/comm/jobs/view/4012345678/?trk=x\">")
                    .append("Java Developer</a><p>Acme · Pune</p>").append("</div>".repeat(400));
            html.append("<p>").append("word ".repeat(MB / 10)).append("</p></body></html>");
            assertThat(html.length()).isGreaterThan(MB);
            long start = System.nanoTime();
            var jobs = AlertEmailParser.parse("linkedin", html.toString(), Instant.now());
            long ms = (System.nanoTime() - start) / 1_000_000;
            assertThat(jobs).hasSize(1);
            assertThat(jobs.get(0).url()).isEqualTo("https://www.linkedin.com/jobs/view/4012345678/");
            assertThat(ms).isLessThan(20_000);
        });
    }
}
