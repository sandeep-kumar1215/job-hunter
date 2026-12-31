package com.jobhunter.source.ats;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/** Recognises a company's job system from its careers URL or page, and the feed parameters to read it. */
public final class AtsDetector {

    public record Detected(String type, Map<String, String> params) {}

    private AtsDetector() {}

    /**
     * @param strict   values are checked: hosts must be real public names, other values plain board names
     * @param badNames sub-domains / board names that are the vendor's own pages (www, app, help, ...), not a company
     */
    private record Rule(String type, Pattern pattern, String[] names, boolean strict, Set<String> badNames) {}

    private static Rule r(String type, String regex, String... names) {
        return new Rule(type, Pattern.compile(regex), names, false, Set.of());
    }

    private static Rule rx(Set<String> badNames, String type, String regex, String... names) {
        return new Rule(type, Pattern.compile(regex), names, true, badNames);
    }

    private static final Set<String> VENDOR_PAGES = Set.of("www", "app", "api", "help", "support", "docs", "status", "static",
            "assets", "cdn", "files", "blog", "developers", "developer", "community", "login", "accounts", "partner",
            "partners", "marketplace", "css", "js", "img", "images", "download", "internal", "_next", "__assets__",
            "common", "careers", "jobs", "search", "embed");

    private static final List<Rule> RULES = List.of(
            r("greenhouse", "(?:boards|job-boards)(?:\\.eu)?\\.greenhouse\\.io/(?:embed/job_board(?:/js)?\\?for=)?([A-Za-z0-9_-]+)", "token"),
            r("greenhouse", "boards-api\\.greenhouse\\.io/v1/boards/([A-Za-z0-9_-]+)", "token"),
            r("lever", "jobs\\.(?:eu\\.)?lever\\.co/([A-Za-z0-9_.-]+)", "token"),
            r("lever", "api\\.lever\\.co/v0/postings/([A-Za-z0-9_.-]+)", "token"),
            r("ashby", "jobs\\.ashbyhq\\.com/([A-Za-z0-9_.%-]+)", "token"),
            r("workday", "([a-z0-9-]+)\\.(wd\\d+)\\.myworkdayjobs\\.com/(?:[a-z]{2}-[A-Z]{2}/)?([A-Za-z0-9_-]+)", "tenant", "dc", "site"),
            r("smartrecruiters", "(?:careers|jobs)\\.smartrecruiters\\.com/([A-Za-z0-9_-]+)", "token"),
            r("oracle", "([a-z0-9-]+\\.fa\\.[a-z0-9-]+\\.oraclecloud\\.com)/hcmUI/CandidateExperience/[a-z-]+/sites/([A-Za-z0-9_-]+)", "host", "site"),
            r("workable", "apply\\.workable\\.com/([A-Za-z0-9_-]+)", "token"),
            r("recruitee", "([a-z0-9-]+)\\.recruitee\\.com", "token"),
            r("breezy", "([a-z0-9-]+)\\.breezy\\.hr", "token"),
            r("bamboohr", "([a-z0-9-]+)\\.bamboohr\\.com/(?:careers|jobs)", "token"),
            r("keka", "([a-z0-9-]+)\\.keka\\.com/careers", "tenant"),
            // SuccessFactors career sites link their own RSS feed: https://{host}/services/rss/job/... (a public host
            // only: a page linking "http://127.0.0.1/services/rss/job/" must not point the app at this computer)
            rx(Set.of(), "successfactors", "https?://([a-z0-9.-]+)/services/rss/job/", "host"),
            r("amazon", "(amazon\\.jobs)", "token"),
            // Taleo career sections: {tenant}.taleo.net/careersection/{section}/jobsearch.ftl (the portal number is
            // added from the page when it is there, otherwise the reader looks it up)
            rx(Set.of("rest", "feed", "theme", "careersection", "common", "js", "css", "images", "sso"), "taleo",
                    "([a-z0-9-]+\\.taleo\\.net)/careersection/([A-Za-z0-9_-]+)/", "host", "section"),
            rx(VENDOR_PAGES, "zohorecruit", "([a-z0-9-]+\\.zohorecruit\\.(?:com\\.au|com\\.cn|com|in|eu|jp))/jobs/([A-Za-z0-9_-]+)", "host", "portal"),
            rx(VENDOR_PAGES, "zohorecruit", "([a-z0-9-]+\\.zohorecruit\\.(?:com\\.au|com\\.cn|com|in|eu|jp))", "host"),
            rx(VENDOR_PAGES, "freshteam", "([a-z0-9-]+)\\.freshteam\\.com", "token"),
            rx(VENDOR_PAGES, "jobvite", "jobs\\.jobvite\\.com/([A-Za-z0-9_-]+)", "token"),
            rx(VENDOR_PAGES, "personio", "([a-z0-9-]+\\.jobs\\.personio\\.(?:de|com))", "host"),
            // {company}.teamtailor.com, and {company}.na.teamtailor.com for boards in Teamtailor's North American region
            rx(VENDOR_PAGES, "teamtailor", "([a-z0-9-]+(?:\\.na)?\\.teamtailor\\.com)", "host"),
            rx(VENDOR_PAGES, "jazzhr", "([a-z0-9-]+)\\.applytojob\\.com", "token"),
            rx(VENDOR_PAGES, "jazzhr", "app\\.jazz\\.co/feeds/export/jobs/([A-Za-z0-9_-]+)", "token"),
            rx(VENDOR_PAGES, "pinpoint", "([a-z0-9-]+)\\.pinpointhq\\.com", "token"),
            // Avature portals, also on the employer's own domain: /{locale}/{portal}/SearchJobs (the RSS link the
            // search page advertises is .../SearchJobs/feed/) and /{portal}/JobDetail/{title}/{id} (or .../JobDetail/{id})
            rx(Set.of(), "avature", "https://([a-z0-9.-]+)/([a-z]{2}_[A-Z]{2})/([A-Za-z0-9_-]+)/SearchJobs\\b", "host", "locale", "portal"),
            rx(Set.of(), "avature", "https://([a-z0-9.-]+)/(?:([a-z]{2}_[A-Z]{2})/)?([A-Za-z0-9_-]+)/JobDetail/(?:[^/\\s\"'<>]+/)?\\d+", "host", "locale", "portal"),
            rx(Set.of(), "avature", "([a-z0-9-]+\\.avature\\.net)/(?:([a-z]{2}_[A-Z]{2})/)?([A-Za-z0-9_-]+)/SearchJobs", "host", "locale", "portal"),
            // Recognised, but without a feed the app reads (kept as careers links with a clear message): Rippling's
            // job API answers the app's requests with a Cloudflare challenge page, which the app does not get around;
            // Darwinbox has no documented public feed (its careers app's own API has no reader here yet); iCIMS' job
            // feed is for its partners only
            rx(VENDOR_PAGES, "darwinbox", "([a-z0-9-]+\\.darwinbox\\.(?:in|com))/ms/candidate", "host"),
            rx(VENDOR_PAGES, "icims", "([a-z0-9-]+\\.icims\\.com)/jobs", "host"),
            rx(VENDOR_PAGES, "rippling", "ats\\.rippling\\.com/api/v2/board/([A-Za-z0-9_-]+)", "token"),
            rx(VENDOR_PAGES, "rippling", "ats\\.rippling\\.com/(?:[a-z]{2}-[A-Z]{2}/)?([A-Za-z0-9_-]+)", "token"));

    private static final Set<String> BAD_TOKENS = Set.of("embed", "v1", "jobs", "job", "search", "en", "api", "careers",
            "job_board", "js", "www", "app", "static", "assets");

    /** Phenom pages define their settings in one flat object: var phApp = phApp || {"widgetApiEndpoint": ...}. */
    private static final Pattern PH_APP = Pattern.compile("phApp\\s*=\\s*phApp\\s*\\|\\|\\s*(\\{[^{}]{20,4000}\\})");
    private static final Pattern TEAMTAILOR_RSS = Pattern.compile("https://([a-z0-9.-]+)/jobs\\.rss");
    private static final Pattern ZOHO_PORTAL = Pattern.compile("/jobs/([A-Za-z0-9_-]+)");

    /** First job system found in the text (a URL or a whole page). */
    public static Optional<Detected> detect(String text) {
        if (text == null || text.isBlank()) return Optional.empty();
        // A Phenom site first: its pages also carry apply links into the system behind it (often Workday), but the
        // site's own search is the better feed (India filter and search word on the server)
        Optional<Detected> ph = phenom(text);
        if (ph.isPresent()) return ph;
        for (Rule rule : RULES) {
            Matcher m = rule.pattern().matcher(text);
            while (m.find()) {
                Map<String, String> params = new LinkedHashMap<>();
                boolean bad = false;
                for (int i = 0; i < rule.names().length; i++) {
                    String v = m.group(i + 1);
                    String name = rule.names()[i];
                    if (v == null) continue;                    // an optional part that is not in this link
                    if (name.equals("token") && BAD_TOKENS.contains(v.toLowerCase())) bad = true;
                    if (rule.strict() && !acceptable(rule, name, v)) bad = true;
                    params.put(name, v);
                }
                if (!bad && rule.type().equals("taleo")) {
                    String portal = TaleoFeed.portalFromPage(text);
                    if (!portal.isBlank()) params.put("portal", portal);
                }
                if (!bad) return Optional.of(new Detected(rule.type(), params));
            }
        }
        return Optional.empty();
    }

    /**
     * Strict rules: real public host names only, and neither the host's first label, the token nor the Taleo
     * section may be one of the vendor's own pages. Portal and locale names are only checked for their form
     * (Zoho's standard portal is called "Careers", which is fine there).
     */
    private static boolean acceptable(Rule rule, String name, String v) {
        String lower = v.toLowerCase();
        return switch (name) {
            case "host" -> !FeedSupport.host(v).isEmpty() && !rule.badNames().contains(lower.substring(0, lower.indexOf('.')));
            case "token", "section" -> !FeedSupport.token(v).isEmpty() && !rule.badNames().contains(lower);
            default -> !FeedSupport.token(v).isEmpty();
        };
    }

    /**
     * The job system of a careers page, given where it finally landed and its HTML: the page address, then the site
     * platforms that sit in front of other systems (Phenom, Radancy), then links in the page, then systems that run
     * on the employer's own domain and give themselves away only by their page (SuccessFactors, Teamtailor, Zoho Recruit).
     */
    public static Optional<Detected> detectPage(String pageUrl, String html) {
        Optional<Detected> d = detect(pageUrl);
        if (d.isPresent()) return d;
        String body = html == null ? "" : html;
        String host = FeedSupport.host(pageUrl);
        d = phenom(body);
        if (d.isPresent()) return d;
        // Radancy (TalentBrew) sites load their scripts from tbcdn.talentbrew.com; jobs come from their own sitemap
        if (!host.isEmpty() && body.contains("tbcdn.talentbrew.com")) return Optional.of(new Detected("radancy", Map.of("host", host)));
        d = detect(body);
        if (d.isPresent() || host.isEmpty()) return d;
        // A relative "/services/rss/job/" link means a SuccessFactors site on this very host
        if (body.contains("/services/rss/job/")) return Optional.of(new Detected("successfactors", Map.of("host", host)));
        if (body.toLowerCase().contains("teamtailor")) {
            Matcher m = TEAMTAILOR_RSS.matcher(body);
            while (m.find()) {
                if (FeedSupport.host(m.group(1)).equals(host)) return Optional.of(new Detected("teamtailor", Map.of("host", host)));
            }
        }
        // Zoho Recruit on the employer's domain: the careers page holds its jobs in <input id="jobs"> and loads
        // Zoho's recruit scripts
        if (body.contains("id=\"jobs\"") && (body.contains("zohorecruit") || body.contains("static.zohocdn.com/recruit"))) {
            Map<String, String> p = new LinkedHashMap<>();
            p.put("host", host);
            Matcher m = ZOHO_PORTAL.matcher(pageUrl.replaceFirst("^https?://[^/]+", ""));
            if (m.find()) p.put("portal", m.group(1));
            return Optional.of(new Detected("zohorecruit", p));
        }
        return Optional.empty();
    }

    /** Phenom's settings object: the widgets host, the site id (refNum) and the locale / country of its URLs. */
    static Optional<Detected> phenom(String text) {
        if (text == null || !text.contains("phApp")) return Optional.empty();
        Matcher m = PH_APP.matcher(text);
        if (!m.find()) return Optional.empty();
        JsonNode o;
        try {
            o = Json.parse(m.group(1));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
        String host = FeedSupport.host(Json.firstStr(o, "widgetApiEndpoint", "rootDomain", "baseDomain"));
        String refNum = FeedSupport.token(Json.str(o, "refNum"));
        if (host.isEmpty() || refNum.isEmpty()) return Optional.empty();
        Map<String, String> p = new LinkedHashMap<>();
        p.put("host", host);
        p.put("refNum", refNum);
        String locale = Json.str(o, "locale").toLowerCase();
        String country = Json.str(o, "country").toLowerCase();
        if (locale.matches("[a-z]{2}_[a-z]{2,10}")) p.put("locale", locale);
        if (country.matches("[a-z]{2,10}")) p.put("country", country);
        return Optional.of(new Detected("phenom", p));
    }
}
