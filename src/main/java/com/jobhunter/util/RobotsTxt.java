package com.jobhunter.util;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * robots.txt (RFC 9309) of the sites whose undocumented endpoints the app reads. Fetched through {@link Http} (public
 * addresses only, every redirect checked), cut at 512 KB and kept for 24 hours per host.
 * <p>
 * The app's group is the most specific one whose User-agent names the app ({@value #AGENT}, the product token at
 * the end of Http's User-Agent; a shorter prefix such as "JobHunter" also counts, the longest wins), otherwise the
 * "*" group. In it the longest matching Allow / Disallow pattern decides ("*" matches anything, a final "$" anchors
 * the end) and Allow wins a tie. No robots.txt (404, 410, other 4xx) allows everything. One that cannot be read right
 * now (5xx, 429, time-out, network error) keeps the answer read before, if any (RFC 9309, 2.4); one never read counts
 * as "disallow everything" for now (RFC 9309, 2.3.1.4): the feed is skipped this time and asked again within the hour. One refused to the app (401, 403) is unknown as well, and
 * the company's message says so ({@link Verdict#note()}).
 */
public final class RobotsTxt {

    private static final Logger log = LoggerFactory.getLogger(RobotsTxt.class);

    /** The name robots.txt groups are matched against. */
    public static final String AGENT = Http.PRODUCT_TOKEN;

    /** Longest robots.txt read; the rest is ignored (RFC 9309 asks crawlers to read at least 500 KiB). */
    static final int MAX_BYTES = 512 * 1024;
    static final Duration KEEP = Duration.ofHours(24);
    /** A robots.txt that could not be read is asked for again after this. */
    static final Duration KEEP_UNKNOWN = Duration.ofHours(1);
    private static final long FETCH_SECONDS = 20;
    private static final int MAX_HOSTS = 5000;

    /** One fetch of a robots.txt: its HTTP status (0 when nothing answered), the text, and the problem if any. */
    public record Fetch(int status, String body, String problem) {}

    /** Brings one robots.txt; tests pass their own, the app uses {@link Http}. */
    @FunctionalInterface
    public interface Fetcher {
        Fetch fetch(String robotsUrl) throws InterruptedException;
    }

    /** What robots.txt says about reading one address. */
    public record Verdict(boolean allowed, String host, String path, String note) {

        /** Allowed, nothing to say (also for addresses that need no check). */
        public static final Verdict ALLOWED = new Verdict(true, null, null, null);

        /**
         * The company's message: "Not read: robots.txt of careers.ey.com disallows /services/rss/job/ (link only)",
         * or the note for an allowed address whose rules could not be checked; null when there is nothing to say.
         */
        public String message() {
            return allowed ? note : note != null ? note : "Not read: robots.txt of " + host + " disallows " + path + " (link only)";
        }
    }

    private enum Status { RULES, NONE, REFUSED, UNREACHABLE }

    private record Entry(Status status, Rules rules, int httpStatus, Instant until) {}

    private final Fetcher fetcher;
    private final Clock clock;
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();
    private final Map<String, Object> locks = new ConcurrentHashMap<>();

    public RobotsTxt(Fetcher fetcher, Clock clock) {
        this.fetcher = fetcher;
        this.clock = clock;
    }

    private static volatile RobotsTxt shared = new RobotsTxt(RobotsTxt::fetchLive, Clock.systemUTC());

    /** The app's one instance (one cache for all readers). */
    public static RobotsTxt shared() {
        return shared;
    }

    /** Tests only: replaces the shared instance (e.g. with one whose fetcher never goes online); returns the previous one. */
    public static RobotsTxt useShared(RobotsTxt r) {
        RobotsTxt old = shared;
        shared = r;
        return old;
    }

    private static Fetch fetchLive(String robotsUrl) throws InterruptedException {
        try {
            Http.Reply r = Http.fetch(robotsUrl, Map.of("Accept", "text/plain, */*;q=0.5"), MAX_BYTES, FETCH_SECONDS);
            return new Fetch(r.status(), r.body(), null);
        } catch (IOException | IllegalArgumentException e) {
            return new Fetch(0, "", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    // ---------------------------------------------------------------- checks

    /** Whether the app may read this address. Never throws; anything that is not an http(s) address is left to Http. */
    public Verdict check(String url) {
        URI u;
        try {
            u = URI.create(url);
        } catch (IllegalArgumentException | NullPointerException e) {
            return Verdict.ALLOWED;
        }
        String origin = origin(u);
        if (origin == null) return Verdict.ALLOWED;
        String host = u.getHost().toLowerCase(Locale.ROOT);
        String path = u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath();
        String target = u.getRawQuery() == null ? path : path + "?" + u.getRawQuery();
        Entry e = entry(origin, host);
        return switch (e.status()) {
            case RULES -> e.rules().allowed(target) ? Verdict.ALLOWED : new Verdict(false, host, path, null);
            case REFUSED -> new Verdict(true, host, path,
                    "robots.txt of " + host + " answered HTTP " + e.httpStatus() + ", so its rules could not be checked");
            case NONE -> Verdict.ALLOWED;
            // RFC 9309 2.3.1.4: robots.txt unreachable (server error, too many requests, no answer) = assume complete
            // disallow for now. It is asked again within the hour; rules read before are kept meanwhile (see load).
            case UNREACHABLE -> new Verdict(false, host, path, "Not read this time: robots.txt of " + host
                    + " could not be read (server error or no answer); it is tried again at the next refresh");
        };
    }

    /** True when this address's robots.txt is known and fresh, so a check makes no request. */
    public boolean cached(String url) {
        try {
            String origin = origin(URI.create(url));
            Entry e = origin == null ? null : cache.get(origin);
            return origin == null || (e != null && clock.instant().isBefore(e.until()));
        } catch (IllegalArgumentException | NullPointerException e) {
            return true;
        }
    }

    /**
     * "https://careers.ey.com" (with a port when one other than the scheme's own is given: ":443" on https is the
     * same robots.txt); null for anything but http(s) with a host.
     */
    private static String origin(URI u) {
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if (u.getHost() == null || !(scheme.equals("http") || scheme.equals("https"))) return null;
        int port = u.getPort();
        boolean defaultPort = port < 0 || (port == 80 && scheme.equals("http")) || (port == 443 && scheme.equals("https"));
        return scheme + "://" + u.getHost().toLowerCase(Locale.ROOT) + (defaultPort ? "" : ":" + port);
    }

    private Entry entry(String origin, String host) {
        Entry e = cache.get(origin);
        if (e != null && clock.instant().isBefore(e.until())) return e;
        synchronized (locks.computeIfAbsent(origin, k -> new Object())) {
            e = cache.get(origin);
            Instant now = clock.instant();
            if (e != null && now.isBefore(e.until())) return e;
            Entry previous = e;
            e = load(origin, host, now, previous);
            if (e == null) {                                    // interrupted: nothing new is kept
                return previous != null && previous.status() != Status.UNREACHABLE ? previous : new Entry(Status.UNREACHABLE, null, 0, now);
            }
            if (cache.size() >= MAX_HOSTS) {
                cache.entrySet().removeIf(x -> !now.isBefore(x.getValue().until()));
                if (cache.size() >= MAX_HOSTS) cache.clear();
                if (locks.size() >= MAX_HOSTS) locks.clear();
            }
            cache.put(origin, e);
            return e;
        }
    }

    /** @param previous the expired entry for this host, if any: its rules stay in force while robots.txt is unreachable */
    private Entry load(String origin, String host, Instant now, Entry previous) {
        Fetch f;
        try {
            f = fetcher.fetch(origin + "/robots.txt");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (RuntimeException ex) {
            f = new Fetch(0, "", ex.toString());
        }
        if (f == null) f = new Fetch(0, "", "no answer");
        int s = f.status();
        if (s >= 200 && s < 300) return new Entry(Status.RULES, parse(f.body(), AGENT), s, now.plus(KEEP));
        if (s == 401 || s == 403) {
            log.info("robots.txt of {} answered HTTP {}: its rules are unknown; feeds there are read and the company says so", host, s);
            return new Entry(Status.REFUSED, null, s, now.plus(KEEP));
        }
        // 404, 410 and other 4xx (and a redirect that was not followed): there is no robots.txt, everything is allowed
        if (s >= 300 && s < 500 && s != 429) return new Entry(Status.NONE, null, s, now.plus(KEEP));
        String why = s > 0 ? "HTTP " + s : f.problem();
        // 5xx, 429, time-out, network error. Rules read before stay in force (RFC 9309, 2.4: a cached copy may be
        // used past 24 hours while robots.txt is unreachable); asked again within the hour
        if (previous != null && previous.status() != Status.UNREACHABLE) {
            log.info("robots.txt of {} could not be read ({}); the answer read before still applies", host, why);
            return new Entry(previous.status(), previous.rules(), previous.httpStatus(), now.plus(KEEP_UNKNOWN));
        }
        // never read: assume "disallow everything" for now (RFC 9309, 2.3.1.4); asked again within the hour
        log.info("robots.txt of {} could not be read ({}); its feeds are skipped this time", host, why);
        return new Entry(Status.UNREACHABLE, null, s, now.plus(KEEP_UNKNOWN));
    }

    // ---------------------------------------------------------------- parsing

    /** One Allow or Disallow line; the pattern is in canonical percent-encoding (see {@link #canonical}). */
    public record Rule(String pattern, boolean allow) {}

    private record Group(List<String> agents, List<Rule> rules) {}

    /** The rules of one robots.txt that apply to one agent. */
    public static final class Rules {
        private final String group;
        private final List<Rule> rules;

        Rules(String group, List<Rule> rules) {
            this.group = group;
            this.rules = List.copyOf(rules);
        }

        /** The User-agent value of the group that applies ("*", "jobhunterlocal", ...); null when no group applies. */
        public String group() {
            return group;
        }

        public List<Rule> rules() {
            return rules;
        }

        /** For a path with its query ("/services/rss/job/?keywords=java"). */
        public boolean allowed(String pathAndQuery) {
            Rule r = decisive(pathAndQuery);
            return r == null || r.allow();
        }

        /** The rule that decides: the longest matching pattern, Allow on a tie; null when none matches. */
        public Rule decisive(String pathAndQuery) {
            String p = canonical(pathAndQuery == null || pathAndQuery.isEmpty() ? "/" : pathAndQuery);
            Rule best = null;
            for (Rule r : rules) {
                if (!matches(p, r.pattern())) continue;
                int len = r.pattern().length(), bestLen = best == null ? -1 : best.pattern().length();
                if (len > bestLen || (len == bestLen && r.allow() && !best.allow())) best = r;
            }
            return best;
        }
    }

    /**
     * The rules of a robots.txt for an agent. Lenient, as the big crawlers are: a byte-order mark, CR / LF / CRLF line
     * ends, comments, field names in any case ("user agent", "useragent", common "disallow" misspellings) and
     * "Disallow /x" without a colon are all read. Sitemap, Crawl-delay and unknown lines are ignored and do not end a
     * group; rules before the first User-agent line belong to no group. Groups naming the same agent are merged.
     */
    public static Rules parse(String text, String agent) {
        String t = text == null ? "" : text;
        if (t.length() > MAX_BYTES) t = t.substring(0, MAX_BYTES);
        if (t.startsWith("\uFEFF")) t = t.substring(1);
        List<Group> groups = new ArrayList<>();
        Group cur = null;
        boolean ruled = false;               // the current group has rules: a User-agent line now starts a new one
        for (String raw : t.split("\r\n|\r|\n")) {
            int hash = raw.indexOf('#');
            String line = (hash >= 0 ? raw.substring(0, hash) : raw).strip();
            if (line.isEmpty()) continue;
            String key, value;
            int colon = line.indexOf(':');
            if (colon >= 0) {
                key = line.substring(0, colon);
                value = line.substring(colon + 1).strip();
            } else {
                String[] kv = line.split("\\s+", 2);
                if (kv.length < 2) continue;
                key = kv[0];
                value = kv[1].strip();
            }
            String field = field(key);
            if (field.equals("user-agent")) {
                if (cur == null || ruled) {
                    cur = new Group(new ArrayList<>(), new ArrayList<>());
                    groups.add(cur);
                    ruled = false;
                }
                cur.agents().add(agentName(value));
            } else if ((field.equals("allow") || field.equals("disallow")) && cur != null) {
                ruled = true;
                // an empty value is no rule ("Disallow:" = nothing disallowed); a path without its leading "/" gets one
                if (!value.isEmpty()) {
                    String pattern = value.startsWith("/") || value.startsWith("*") ? value : "/" + value;
                    cur.rules().add(new Rule(canonical(pattern), field.equals("allow")));
                }
            }
        }
        String me = agent == null ? "" : agent.toLowerCase(Locale.ROOT);
        String best = null;
        for (Group g : groups) {
            for (String a : g.agents()) {
                if (!a.isEmpty() && !a.equals("*") && me.startsWith(a) && (best == null || a.length() > best.length())) best = a;
            }
        }
        String chosen = best == null ? "*" : best;
        List<Rule> rules = new ArrayList<>();
        boolean found = false;
        for (Group g : groups) {
            if (g.agents().contains(chosen)) {
                rules.addAll(g.rules());
                found = true;
            }
        }
        return new Rules(found ? chosen : null, rules);
    }

    private static String field(String key) {
        return switch (key.strip().toLowerCase(Locale.ROOT).replaceAll("[\\s_-]+", "")) {
            case "useragent" -> "user-agent";
            case "allow" -> "allow";
            case "disallow", "dissallow", "dissalow", "disalow", "diasllow", "disallaw" -> "disallow";
            default -> "";
        };
    }

    /** "JobHunterLocal/1.0" -> "jobhunterlocal" (letters, "_" and "-" only); "*" for the group of every crawler. */
    private static String agentName(String v) {
        if (v.equals("*") || (v.startsWith("*") && Character.isWhitespace(v.charAt(1)))) return "*";
        int i = 0;
        while (i < v.length() && ((v.charAt(i) >= 'a' && v.charAt(i) <= 'z') || (v.charAt(i) >= 'A' && v.charAt(i) <= 'Z')
                || v.charAt(i) == '_' || v.charAt(i) == '-')) i++;
        return v.substring(0, i).toLowerCase(Locale.ROOT);
    }

    /**
     * Comparable percent-encoding (RFC 9309, 2.2.2): characters outside printable ASCII are encoded as UTF-8, %xx of
     * unreserved characters (letters, digits, "-._~") are decoded and other %xx are written with upper-case digits.
     */
    static String canonical(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder(b.length);
        for (int i = 0; i < b.length; i++) {
            int c = b[i] & 0xff;
            if (c == '%' && i + 2 < b.length && hex(b[i + 1]) >= 0 && hex(b[i + 2]) >= 0) {
                int v = hex(b[i + 1]) * 16 + hex(b[i + 2]);
                if ((v >= 'a' && v <= 'z') || (v >= 'A' && v <= 'Z') || (v >= '0' && v <= '9') || "-._~".indexOf(v) >= 0) {
                    out.append((char) v);
                } else {
                    out.append('%').append(HEX[v >> 4]).append(HEX[v & 15]);
                }
                i += 2;
            } else if (c <= 0x20 || c >= 0x7f) {
                out.append('%').append(HEX[c >> 4]).append(HEX[c & 15]);
            } else {
                out.append((char) c);
            }
        }
        return out.toString();
    }

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private static int hex(byte b) {
        return Character.digit((char) (b & 0xff), 16);
    }

    /**
     * Whether a pattern matches the start of a path: "*" matches any run of characters, a "$" at the very end means
     * the path must end there (the matching of Google's open-source robots.txt parser).
     */
    static boolean matches(String path, String pattern) {
        int len = path.length();
        int[] pos = new int[len + 1];       // ascending path positions the pattern read so far can end at
        int count = 1;
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '$' && i == pattern.length() - 1) return pos[count - 1] == len;
            if (c == '*') {
                count = len - pos[0] + 1;
                for (int k = 1; k < count; k++) pos[k] = pos[k - 1] + 1;
            } else {
                int next = 0;
                for (int k = 0; k < count; k++) {
                    if (pos[k] < len && path.charAt(pos[k]) == c) pos[next++] = pos[k] + 1;
                }
                if (next == 0) return false;
                count = next;
            }
        }
        return true;
    }
}
