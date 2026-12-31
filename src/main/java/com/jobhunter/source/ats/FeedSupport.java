package com.jobhunter.source.ats;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Text;

/** Small helpers shared by the job-board readers of this package: dates, XML / HTML, slugs and decoding. */
final class FeedSupport {

    private FeedSupport() {}

    static final Map<String, String> ACCEPT_HTML = Map.of("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8");
    static final Map<String, String> ACCEPT_XML = Map.of("Accept",
            "application/rss+xml, application/xml;q=0.9, text/xml;q=0.8, */*;q=0.5");

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    static RawJob.Builder job(String source, String company) {
        return RawJob.of(source).detail(company).company(company);
    }

    static void require(String... values) {
        for (String v : values) if (Text.blank(v)) throw new IllegalStateException("feed parameters missing");
    }

    // ---------------------------------------------------------------- one search per word

    /** One search request of a reader: the jobs it found for one word. */
    @FunctionalInterface
    interface Search<T> {
        List<T> run(String term) throws IOException, InterruptedException;
    }

    /**
     * One search per word, a polite pause after each, and the first find of each job link kept. A failure before
     * anything was found is this company's error and is thrown; a later one (time-out, HTTP 429, an answer that is
     * not what the reader expects) ends the read with what the earlier words found.
     */
    static <T> Map<String, T> searchEach(FeedContext cx, List<String> terms, Function<T, String> url, Search<T> search)
            throws IOException, InterruptedException {
        Map<String, T> found = new LinkedHashMap<>();
        for (String term : terms) {
            List<T> jobs;
            try {
                jobs = search.run(term);
            } catch (IOException | RuntimeException e) {
                if (found.isEmpty()) throw e;
                break;
            }
            for (T j : jobs) found.putIfAbsent(url.apply(j), j);
            cx.pause();
        }
        return found;
    }

    // ---------------------------------------------------------------- hosts and names

    /**
     * "https://careers.abb/global/en/" -> "careers.abb". Only public-looking names pass: no IP literals, ports or
     * "localhost", so a careers page can never point the app at itself or the local network.
     */
    static String host(String raw) {
        if (Text.blank(raw)) return "";
        String h = raw.trim().toLowerCase(Locale.ROOT).replaceFirst("^[a-z]+://", "").replaceFirst("[/?#:].*$", "");
        if (!h.matches("[a-z0-9-]+(?:\\.[a-z0-9-]+)+") || h.matches("[0-9.]+") || h.endsWith(".local")
                || h.endsWith(".internal") || h.endsWith(".localhost")) return "";
        return h;
    }

    /** A board name used inside a URL path or as a sub-domain ("snapsheet", "Careers"); anything else is refused. */
    static String token(String raw) {
        if (Text.blank(raw)) return "";
        String t = raw.trim();
        return t.matches("[A-Za-z0-9_.-]{1,80}") && !t.contains("..") ? t : "";
    }

    /** "Software Engineer – Java & Cloud" -> "Software-Engineer-Java-Cloud" (job-page links ignore the slug's exact form). */
    static String slug(String title) {
        String s = title == null ? "" : title.replaceAll("[^A-Za-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return s.isEmpty() ? "job" : s;
    }

    /** "software-engineering-lead-java" -> "Software Engineering Lead Java". */
    static String unslug(String slug) {
        StringBuilder out = new StringBuilder();
        for (String w : (slug == null ? "" : slug).split("[-_]+")) {
            if (w.isEmpty()) continue;
            if (!out.isEmpty()) out.append(' ');
            out.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return out.toString();
    }

    /** Non-blank parts joined with the separator, each place only once ("Pune, Maharashtra, India"). */
    static String join(String sep, String... parts) {
        return join(sep, java.util.Arrays.asList(parts));     // asList, not List.of: missing values arrive as null
    }

    static String join(String sep, List<String> parts) {
        Set<String> seen = new LinkedHashSet<>();
        List<String> out = new ArrayList<>();
        for (String p : parts) {
            if (Text.blank(p)) continue;
            String t = p.trim().replaceAll("\\s+", " ");
            if (seen.add(t.toLowerCase(Locale.ROOT))) out.add(t);
        }
        return String.join(sep, out);
    }

    // ---------------------------------------------------------------- dates

    private static DateTimeFormatter fmt(String pattern) {
        return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(Locale.ENGLISH);
    }

    /** Date-times the shared parser does not read: RSS dates with an unpadded hour or a zone name, "+0000" offsets. */
    private static final List<DateTimeFormatter> ZONED = List.of(
            fmt("EEE, d MMM yyyy H:mm[:ss] zzz"),       // "Mon, 21 Dec 2026 7:19:11 EST", "Tue, 22 Dec 2026 2:01:00 GMT"
            fmt("EEE, d MMM yyyy H:mm[:ss] Z"),         // "Tue, 22 Dec 2026 2:01:00 +0000"
            fmt("d MMM yyyy H:mm[:ss] zzz"),
            fmt("yyyy-MM-dd'T'HH:mm:ss[.SSS][.SS][.S]Z"));  // Phenom: "2026-11-28T00:00:00.000+0000"

    /** Plain days written out: "Friday, October 2, 2026" (Avature), "21-Dec-2026" (Taleo), "Dec 21, 2026". */
    private static final List<DateTimeFormatter> DAYS = List.of(
            fmt("EEEE, MMMM d, yyyy"),
            fmt("d-MMM-yyyy"),
            fmt("MMM d, yyyy"),
            fmt("d MMMM yyyy"));

    /** Text.parseDate first; then the extra feed formats above. Null when nothing fits; never throws. */
    static Instant date(String raw) {
        if (Text.blank(raw)) return null;
        Instant t;
        try {
            t = Text.parseDate(raw);
        } catch (RuntimeException e) {
            // "99999999999999999999 days ago": Text.relative overflows on absurd numbers; a date is never worth a read
            return null;
        }
        if (t != null) return t;
        String s = raw.trim().replaceAll("\\s+", " ");
        for (DateTimeFormatter f : ZONED) {
            try {
                return ZonedDateTime.parse(s, f).toInstant();
            } catch (DateTimeParseException ignored) {
                // try the next format
            }
        }
        for (DateTimeFormatter f : DAYS) {
            try {
                return LocalDate.parse(s, f).atStartOfDay(IST).toInstant();
            } catch (DateTimeParseException ignored) {
                // try the next format
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- XML and HTML

    static Document xml(String body) {
        return Jsoup.parse(body == null ? "" : body, "", Parser.xmlParser());
    }

    static Document html(String body, String baseUrl) {
        return Jsoup.parse(body == null ? "" : body, baseUrl == null ? "" : baseUrl);
    }

    static String text(Element e) {
        return e == null ? "" : e.text().trim();
    }

    /** First direct child with this tag name (XML feeds nest the same names, e.g. Personio's offices). */
    static Element child(Element parent, String tag) {
        if (parent == null) return null;
        for (Element c : parent.children()) if (c.normalName().equalsIgnoreCase(tag)) return c;
        return null;
    }

    static String childText(Element parent, String tag) {
        return text(child(parent, tag));
    }

    // ---------------------------------------------------------------- decoding

    /** Decodes %XX escapes as UTF-8 and leaves any other '%' alone ("line-height:115%;" in Taleo's styles stays). */
    static String percentDecode(String s) {
        if (s == null || s.indexOf('%') < 0) return s == null ? "" : s;
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length() && hex(s, i + 1) >= 0 && hex(s, i + 2) >= 0) {
                out.write(hex(s, i + 1) * 16 + hex(s, i + 2));
                i += 3;
                continue;
            }
            int cp = s.codePointAt(i);
            byte[] b = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8);
            out.write(b, 0, b.length);
            i += Character.charCount(cp);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    private static int hex(String s, int i) {
        if (i >= s.length()) return -1;
        return Character.digit(s.charAt(i), 16);
    }

    /** The value of a JavaScript string literal's body: \xHH, \\uHHHH, \n and "\c means c". */
    static String jsUnescape(String s) {
        if (s == null || s.indexOf('\\') < 0) return s == null ? "" : s;
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) {
                out.append(c);
                continue;
            }
            char n = s.charAt(++i);
            switch (n) {
                case 'x' -> {
                    if (i + 2 < s.length() && hex(s, i + 1) >= 0 && hex(s, i + 2) >= 0) {
                        out.append((char) (hex(s, i + 1) * 16 + hex(s, i + 2)));
                        i += 2;
                    } else {
                        out.append(n);
                    }
                }
                case 'u' -> {
                    if (i + 4 < s.length() && s.substring(i + 1, i + 5).matches("[0-9A-Fa-f]{4}")) {
                        out.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                        i += 4;
                    } else {
                        out.append(n);
                    }
                }
                case 'n' -> out.append('\n');
                case 't' -> out.append('\t');
                case 'r' -> out.append('\r');
                default -> out.append(n);
            }
        }
        return out.toString();
    }
}
