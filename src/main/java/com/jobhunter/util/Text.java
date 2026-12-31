package com.jobhunter.util;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;

/** Text clean-up and date parsing shared by all sources. */
public final class Text {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private Text() {}

    /** Elements that start a new line: their text never runs into the text around them. */
    private static final Set<String> LINE_ELEMENTS = Set.of("div", "li", "tr", "dt", "dd", "section", "article",
            "header", "footer", "pre", "address", "figure", "form");
    /** Elements that stand as a paragraph of their own: an empty line before and after. */
    private static final Set<String> PARAGRAPH_ELEMENTS = Set.of("p", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol",
            "dl", "table", "blockquote", "hr");
    private static final String BULLET = "• ";

    /**
     * HTML (even HTML that was escaped twice, as Greenhouse sends it) to plain text that keeps its lines: a {@code <br>}
     * and every block element (a paragraph, a heading, a list item, ...) start a new line, a list item gets a bullet,
     * and several empty lines in a row become one (plainLines). Text without any tag keeps its own lines.
     * The pages show it as text only, line by line. E.g. "&lt;p&gt;Java&lt;/p&gt;&lt;ul&gt;&lt;li&gt;Spring&lt;/li&gt;&lt;/ul&gt;"
     * -> "Java\n\n• Spring".
     */
    public static String htmlLines(String html) {
        if (html == null || html.isBlank()) return "";
        Document doc = Jsoup.parse(html);
        if (doc.text().contains("<") && doc.text().contains(">")) doc = Jsoup.parse(doc.wholeText());
        if (doc.body().children().isEmpty()) return plainLines(doc.body().wholeText());
        StringBuilder out = new StringBuilder();
        NodeTraversor.traverse(new NodeVisitor() {
            @Override
            public void head(Node node, int depth) {
                if (node instanceof TextNode text) out.append(text.getWholeText().replaceAll("\\s+", " "));
                else if (node instanceof Element e) openElement(e, out);
            }

            @Override
            public void tail(Node node, int depth) {
                if (node instanceof Element e) closeElement(e, out);
            }
        }, doc.body());
        return plainLines(out.toString());
    }

    private static void openElement(Element e, StringBuilder out) {
        String tag = e.normalName();
        if ("br".equals(tag)) out.append('\n');
        else if (PARAGRAPH_ELEMENTS.contains(tag)) endLines(out, 2);
        else if (LINE_ELEMENTS.contains(tag)) endLines(out, 1);
        if ("li".equals(tag)) out.append(BULLET);
    }

    private static void closeElement(Element e, StringBuilder out) {
        String tag = e.normalName();
        if (PARAGRAPH_ELEMENTS.contains(tag)) endLines(out, 2);
        else if (LINE_ELEMENTS.contains(tag)) endLines(out, 1);
        else if ("td".equals(tag) || "th".equals(tag)) out.append(' ');      // table cells side by side, not glued
    }

    /** Makes the text end with at least this many line breaks (none at the very start). */
    private static void endLines(StringBuilder out, int breaks) {
        if (out.isEmpty()) return;
        int end = out.length();
        while (end > 0 && out.charAt(end - 1) == ' ') end--;
        int have = 0;
        while (have < end && out.charAt(end - 1 - have) == '\n') have++;
        for (int i = have; i < breaks; i++) out.append('\n');
    }

    /** HTML (even HTML that was escaped twice, as Greenhouse sends it) to plain text. */
    public static String strip(String html) {
        if (html == null || html.isBlank()) return "";
        String t = Jsoup.parse(html).text();
        if (t.contains("<") && t.contains(">")) t = Jsoup.parse(t).text();
        return t.replace(' ', ' ').replaceAll("\\s+", " ").trim();
    }

    /**
     * Plain text that a person pasted (a WhatsApp post, an e-mail): the lines stay lines. Each line loses its extra
     * spaces, and several empty lines in a row become one. Never HTML: the pages show it as text only.
     * E.g. "Java Developer\n\n\n  Location:   Pune " -> "Java Developer\n\nLocation: Pune".
     */
    public static String plainLines(String text) {
        if (text == null || text.isBlank()) return "";
        StringBuilder out = new StringBuilder();
        boolean emptyLineBefore = false;
        for (String line : text.replace("\r", "").split("\n")) {
            String clean = line.replace('\u00A0', ' ').replaceAll("\\s+", " ").trim();
            if (clean.isEmpty()) {
                emptyLineBefore = out.length() > 0;
                continue;
            }
            if (out.length() > 0) out.append(emptyLineBefore ? "\n\n" : "\n");
            out.append(clean);
            emptyLineBefore = false;
        }
        return out.toString();
    }

    /** Lower-case words separated by single spaces; used for matching and de-duplication. */
    public static String norm(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9+#]+", " ").trim().replaceAll("\\s+", " ");
    }

    public static String cut(String s, int max) {
        if (s == null) return null;
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, Math.max(0, max - 1)) + "…";
    }

    public static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    public static String firstNonBlank(String... values) {
        for (String v : values) if (!blank(v)) return v.trim();
        return "";
    }

    /** Parses ISO dates/times, "yyyy-MM-dd", epoch seconds/millis and phrases like "Posted 3 Days Ago". */
    public static Instant parseDate(String raw) {
        if (blank(raw)) return null;
        String s = raw.trim();
        // "2026-01-15 10:00:00 UTC" (Recruitee and others): treat as UTC
        if (s.matches("\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}(:\\d{2}(\\.\\d+)?)? ?(UTC|GMT|Z)")) {
            try {
                return java.time.LocalDateTime.parse(s.replaceAll(" ?(UTC|GMT|Z)$", "").replace(' ', 'T'))
                        .atZone(java.time.ZoneOffset.UTC).toInstant();
            } catch (DateTimeException ignored) {
                // fall through
            }
        }
        try {
            if (s.matches("\\d{12,14}")) return Instant.ofEpochMilli(Long.parseLong(s));
            if (s.matches("\\d{9,11}")) return Instant.ofEpochSecond(Long.parseLong(s));
            if (s.matches("\\d{4}-\\d{2}-\\d{2}")) return LocalDate.parse(s).atStartOfDay(IST).toInstant();
            if (s.matches("\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}(:\\d{2}(\\.\\d+)?)?")) {
                return java.time.LocalDateTime.parse(s.replace(' ', 'T')).atZone(IST).toInstant();
            }
            return OffsetDateTime.parse(s).toInstant();
        } catch (DateTimeException | NumberFormatException | ArithmeticException ignored) {
            // try the other formats below (DateTimeException also covers parse errors and out-of-range values)
        }
        try {
            return ZonedDateTime.parse(s, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
        } catch (DateTimeException ignored) {
            // fall through
        }
        try {
            return LocalDate.parse(s, DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH)).atStartOfDay(IST).toInstant();
        } catch (DateTimeException ignored) {
            // fall through
        }
        return relative(s);
    }

    /** 9999-12-31T23:59:59Z: a larger number of epoch seconds is no posting date. */
    private static final long LAST_EPOCH_SECOND = 253402300799L;

    /**
     * A feed's numeric date: epoch seconds, or epoch milliseconds when the number is too big to be seconds before the
     * year 10000 (as parseDate reads 12-14 digit strings). Null for null or an absurd value, never an error: one bad
     * date must not lose a whole read.
     */
    public static Instant epoch(Long n) {
        if (n == null) return null;
        long v = n;
        if (v >= -LAST_EPOCH_SECOND && v <= LAST_EPOCH_SECOND) return Instant.ofEpochSecond(v);
        if (v >= -LAST_EPOCH_SECOND * 1000 && v <= LAST_EPOCH_SECOND * 1000 + 999) return Instant.ofEpochMilli(v);
        return null;
    }

    private static final Pattern REL = Pattern.compile("(\\d+)\\+?\\s*(minute|hour|day|week|month)s?\\s*ago", Pattern.CASE_INSENSITIVE);

    /** "Posted Today", "Posted Yesterday", "Posted 30+ Days Ago", "3 days ago". Absurd numbers give null, never an error. */
    public static Instant relative(String s) {
        if (blank(s)) return null;
        String l = s.toLowerCase(Locale.ROOT);
        Instant now = Instant.now();
        if (l.contains("just now") || l.contains("today")) return now;
        if (l.contains("yesterday")) return now.minus(1, ChronoUnit.DAYS);
        Matcher m = REL.matcher(l);
        if (m.find()) {
            try {
                long n = Long.parseLong(m.group(1));
                return switch (m.group(2)) {
                    case "minute" -> now.minus(n, ChronoUnit.MINUTES);
                    case "hour" -> now.minus(n, ChronoUnit.HOURS);
                    case "day" -> now.minus(n, ChronoUnit.DAYS);
                    case "week" -> now.minus(Math.multiplyExact(n, 7L), ChronoUnit.DAYS);
                    default -> now.minus(Math.multiplyExact(n, 30L), ChronoUnit.DAYS);
                };
            } catch (NumberFormatException | DateTimeException | ArithmeticException e) {
                // "99999999999999999999 days ago": too big for a number, or before the earliest possible instant
                return null;
            }
        }
        return null;
    }
}
