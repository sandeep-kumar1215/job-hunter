package com.jobhunter.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

/** Absurd numbers and dates from a feed give "unknown" (null), never an exception that would lose the whole read. */
class JsonTextEdgeTest {

    @Test
    void numbersTooBigForALongAreUnknown() {
        JsonNode n = Json.parse("{\"big\":99999999999999999999999,\"neg\":-99999999999999999999999,\"max\":9223372036854775807,"
                + "\"min\":-9223372036854775808,\"over\":9223372036854775808,\"frac\":52000.9,\"negfrac\":-3.7,\"huge\":1e300,"
                + "\"str\":\" 123 \",\"strfrac\":\"12.5\",\"strbig\":\"99999999999999999999\",\"bool\":true,\"obj\":{},\"arr\":[1],"
                + "\"nul\":null,\"text\":\"12 LPA\"}");
        assertThat(Json.num(n, "big")).isNull();
        assertThat(Json.num(n, "neg")).isNull();
        assertThat(Json.num(n, "over")).isNull();
        assertThat(Json.num(n, "max")).isEqualTo(Long.MAX_VALUE);
        assertThat(Json.num(n, "min")).isEqualTo(Long.MIN_VALUE);
        assertThat(Json.num(n, "frac")).isEqualTo(52000L);          // fractions are truncated, as before
        assertThat(Json.num(n, "negfrac")).isEqualTo(-3L);
        assertThat(Json.num(n, "huge")).isNull();
        assertThat(Json.num(n, "str")).isEqualTo(123L);
        assertThat(Json.num(n, "strfrac")).isEqualTo(12L);
        assertThat(Json.num(n, "strbig")).isNull();
        for (String f : List.of("bool", "obj", "arr", "nul", "text", "missing")) assertThat(Json.num(n, f)).as(f).isNull();
        assertThat(Json.num(Json.parse("[1e400]").path(0))).isNull();
        assertThat(Json.num(null)).isNull();
    }

    @Test
    void absurdRelativeDatesAreUnknown() {
        for (String s : List.of("99999999999999999999 days ago", "Posted 9223372036854775807 days ago", "9999999999999 weeks ago",
                "999999999999999999 months ago", "9223372036854775807 minutes ago", "Posted 30000000000000 hours ago",
                "Posted 99999999999999999999999999999999+ Days Ago")) {
            assertThat(Text.relative(s)).as(s).isNull();
            assertThat(Text.parseDate(s)).as(s).isNull();
        }
    }

    @Test
    void ordinaryDatesStillWork() {
        Instant now = Instant.now();
        assertThat(Text.relative("Posted 3 Days Ago")).isBetween(now.minus(3, ChronoUnit.DAYS).minusSeconds(60),
                now.minus(3, ChronoUnit.DAYS).plusSeconds(60));
        assertThat(Text.relative("2 weeks ago")).isBetween(now.minus(14, ChronoUnit.DAYS).minusSeconds(60),
                now.minus(14, ChronoUnit.DAYS).plusSeconds(60));
        assertThat(Text.relative("Posted 30+ Days Ago")).isNotNull();
        assertThat(Text.relative("Posted Today")).isNotNull();
        assertThat(Text.relative("posted yesterday")).isNotNull();
        assertThat(Text.relative("whenever")).isNull();
        assertThat(Text.parseDate("2026-01-15 10:00:00 UTC")).isEqualTo(Instant.parse("2026-01-15T10:00:00Z"));
        assertThat(Text.parseDate("2026-02-30")).isNull();           // no such day: unknown, not an error
        assertThat(Text.parseDate("1766400000")).isEqualTo(Instant.ofEpochSecond(1766400000L));
        assertThat(Text.parseDate("Tue, 22 Dec 2026 10:00:00 GMT")).isEqualTo(Instant.parse("2026-12-22T10:00:00Z"));
    }

    @Test
    void numericDatesNeverThrow() throws Exception {
        assertThat(Text.epoch(null)).isNull();
        assertThat(Text.epoch(1766400000L)).isEqualTo(Instant.ofEpochSecond(1766400000L));
        assertThat(Text.epoch(0L)).isEqualTo(Instant.EPOCH);
        assertThat(Text.epoch(253402300799L)).isEqualTo(Instant.parse("9999-12-31T23:59:59Z"));
        assertThat(Text.epoch(1766400000123L)).isEqualTo(Instant.ofEpochMilli(1766400000123L));   // milliseconds
        for (long absurd : List.of(Long.MAX_VALUE, Long.MIN_VALUE, 99999999999999999L, -99999999999999999L, 31556889864403200L)) {
            assertThat(Text.epoch(absurd)).as("%d", absurd).isNull();          // Instant.ofEpochSecond would throw
        }
        // the readers that take a date number: Himalayas (pubDate) and Eightfold (t_create / postedTs)
        JsonNode bad = Json.parse("{\"title\":\"Java Developer\",\"companyName\":\"Acme\",\"guid\":\"https://himalayas.app/x\","
                + "\"pubDate\":9223372036854775807}");
        java.lang.reflect.Method himalayas = Class.forName("com.jobhunter.source.api.RemoteBoardSources$Himalayas")
                .getDeclaredMethod("job", JsonNode.class, String.class);
        himalayas.setAccessible(true);
        com.jobhunter.source.RawJob job = (com.jobhunter.source.RawJob) himalayas.invoke(null, bad, "java");
        assertThat(job.title()).isEqualTo("Java Developer");
        assertThat(job.postedAt()).isNull();
        com.jobhunter.source.RawJob ok = (com.jobhunter.source.RawJob) himalayas.invoke(null,
                Json.parse("{\"title\":\"Java Developer\",\"guid\":\"https://himalayas.app/y\",\"pubDate\":1766400000}"), "java");
        assertThat(ok.postedAt()).isEqualTo(Instant.ofEpochSecond(1766400000L));
    }
}
