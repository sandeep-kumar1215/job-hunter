package com.jobhunter.source.ats;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import org.springframework.stereotype.Component;

import com.jobhunter.config.AppProperties;
import com.jobhunter.model.Company;
import com.jobhunter.service.MatchService;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;
import com.jobhunter.util.RobotsTxt;
import com.jobhunter.util.Text;

import tools.jackson.databind.JsonNode;

/**
 * Readers for the public job-board APIs of applicant-tracking systems (the same feeds the companies' own careers
 * pages use). One gentle pass per company; detail pages only for a few India matches.
 */
@Component
public class AtsFeeds {

    public static final Set<String> SUPPORTED = Set.of("greenhouse", "lever", "ashby", "workday", "smartrecruiters",
            "oracle", "eightfold", "amazon", "workable", "recruitee", "breezy", "bamboohr", "successfactors", "keka",
            "phenom", "taleo", "zohorecruit", "freshteam", "jobvite", "personio", "teamtailor", "jazzhr", "pinpoint",
            "avature", "radancy");

    /** Job systems whose feed takes a search word (the others always return the whole board). */
    private static final Set<String> SEARCH_CAPABLE = Set.of("workday", "oracle", "eightfold", "amazon", "successfactors",
            "smartrecruiters", "phenom", "taleo", "jobvite", "avature");

    /** Null-safe: companies without a detected job system have no type. */
    public static boolean supports(String type) {
        return type != null && SUPPORTED.contains(type);
    }

    private static final int MAX_DETAILS = 8;

    private final AppProperties props;
    private final MatchService matcher;
    private final com.jobhunter.service.ProfileService profile;

    public AtsFeeds(AppProperties props, MatchService matcher, com.jobhunter.service.ProfileService profile) {
        this.props = props;
        this.matcher = matcher;
        this.profile = profile;
    }

    /** Job systems whose feed takes a search word (the others always return the whole board). */
    public static boolean searchCapable(String type) {
        return type != null && SEARCH_CAPABLE.contains(type);
    }

    /**
     * @param known true for job URLs already in the database (their details are not fetched again)
     */
    public List<RawJob> fetch(Company c, Predicate<String> known) throws Exception {
        return fetch(c, known, null);
    }

    /** @param terms search words for search-capable systems; null = the ones built from your skills */
    public List<RawJob> fetch(Company c, Predicate<String> known, List<String> terms) throws Exception {
        JsonNode p = Json.parse(c.getAtsParams() == null ? "{}" : c.getAtsParams());
        String token = Json.str(p, "token");
        List<String> t = terms == null || terms.isEmpty() ? defaultTerms() : terms;
        return switch (c.getAtsType() == null ? "" : c.getAtsType()) {
            case "greenhouse" -> greenhouse(c, token);
            case "lever" -> lever(c, token);
            case "ashby" -> ashby(c, token);
            case "workday" -> workday(c, Json.str(p, "tenant"), Json.str(p, "dc"), Json.str(p, "site"), known, t);
            case "smartrecruiters" -> smartRecruiters(c, token, known, terms);
            case "oracle" -> oracle(c, Json.str(p, "host"), Json.str(p, "site"), t);
            case "eightfold" -> eightfold(c, Json.firstStr(p, "subdomain", "token"), Json.str(p, "domain"), t);
            case "amazon" -> amazon(c, t);
            case "workable" -> workable(c, token);
            case "recruitee" -> recruitee(c, token);
            case "breezy" -> breezy(c, token);
            case "bamboohr" -> bamboo(c, token);
            case "successfactors" -> successFactors(c, Json.firstStr(p, "host", "token"), t);
            case "keka" -> keka(c, Json.firstStr(p, "tenant", "token"));
            // One small reader class per system (fetching and parsing apart, so the parsing is tested offline)
            case "phenom" -> PhenomFeed.read(context(c, known, MAX_DETAILS / 2), p, t);
            case "taleo" -> TaleoFeed.read(context(c, known, MAX_DETAILS / 2), p, t);
            case "zohorecruit" -> ZohoRecruitFeed.read(context(c, known, MAX_DETAILS / 2), p);
            case "freshteam" -> FreshteamFeed.read(context(c, known, MAX_DETAILS / 2), p);
            case "jobvite" -> JobviteFeed.read(context(c, known, MAX_DETAILS / 2), p, t);
            case "personio" -> PersonioFeed.read(context(c, known, 0), p);
            case "teamtailor" -> TeamtailorFeed.read(context(c, known, 0), p);
            case "jazzhr" -> JazzHrFeed.read(context(c, known, 0), p);
            case "pinpoint" -> PinpointFeed.read(context(c, known, 0), p);
            case "avature" -> AvatureFeed.read(context(c, known, MAX_DETAILS / 2), p, t);
            // The sitemap names no description at all, so this one may read a few more job pages
            case "radancy" -> RadancyFeed.read(context(c, known, MAX_DETAILS), p);
            default -> List.of();
        };
    }

    private FeedContext context(Company c, Predicate<String> known, int maxDetails) {
        return new FeedContext(c.getName(), known, matcher, props.getPoliteDelayMs(), maxDetails);
    }

    private RawJob.Builder base(String source, Company c) {
        return RawJob.of(source).detail(c.getName()).company(c.getName());
    }

    private List<String> defaultTerms() {
        List<String> t = profile.searchTerms();
        return t.size() > 4 ? t.subList(0, 4) : t;
    }

    private void pause() {
        Http.pause(props.getPoliteDelayMs());
    }

    private static void require(String... values) {
        for (String v : values) if (Text.blank(v)) throw new IllegalStateException("feed parameters missing");
    }

    // ---------------------------------------------------------------- Greenhouse
    private List<RawJob> greenhouse(Company c, String token) throws Exception {
        require(token);
        JsonNode r = Http.getJson("https://boards-api.greenhouse.io/v1/boards/" + Http.enc(token) + "/jobs?content=true");
        List<RawJob> out = new ArrayList<>();
        for (JsonNode j : Json.list(r, "jobs")) {
            out.add(base("greenhouse", c)
                    .title(Json.str(j, "title"))
                    .location(Json.str(j, "location", "name"))
                    .url(Json.str(j, "absolute_url"))
                    .description(Json.str(j, "content"))
                    .posted(Text.parseDate(Json.firstStr(j, "first_published", "updated_at")))
                    .build());
        }
        return out;
    }

    // ---------------------------------------------------------------- Lever
    private List<RawJob> lever(Company c, String token) throws Exception {
        require(token);
        JsonNode r = Http.getJsonSlow("https://api.lever.co/v0/postings/" + Http.enc(token) + "?mode=json", 120);
        List<RawJob> out = new ArrayList<>();
        for (JsonNode j : Json.list(r)) {
            List<String> locs = new ArrayList<>();
            String main = Json.str(j, "categories", "location");
            if (!main.isBlank()) locs.add(main);
            for (JsonNode l : Json.list(j, "categories", "allLocations")) {
                String s = l.asString("");
                if (!s.isBlank() && !locs.contains(s)) locs.add(s);
            }
            StringBuilder desc = new StringBuilder(Json.str(j, "descriptionPlain"));
            for (JsonNode l : Json.list(j, "lists")) desc.append(' ').append(Json.str(l, "text")).append(' ').append(Json.str(l, "content"));
            desc.append(' ').append(Json.str(j, "additionalPlain"));
            Long created = Json.num(j, "createdAt");
            out.add(base("lever", c)
                    .title(Json.str(j, "text"))
                    .location(String.join(" / ", locs))
                    .url(Json.firstStr(j, "hostedUrl", "applyUrl"))
                    .description(desc.toString())
                    .remote("remote".equalsIgnoreCase(Json.str(j, "workplaceType")))
                    .posted(created == null ? null : java.time.Instant.ofEpochMilli(created))
                    .build());
        }
        return out;
    }

    // ---------------------------------------------------------------- Ashby
    private List<RawJob> ashby(Company c, String token) throws Exception {
        require(token);
        JsonNode r = Http.getJson("https://api.ashbyhq.com/posting-api/job-board/" + Http.enc(token) + "?includeCompensation=true");
        List<RawJob> out = new ArrayList<>();
        for (JsonNode j : Json.list(r, "jobs")) {
            List<String> locs = new ArrayList<>();
            String main = Json.str(j, "location");
            if (!main.isBlank()) locs.add(main);
            for (JsonNode l : Json.list(j, "secondaryLocations")) {
                String s = Json.str(l, "location");
                if (!s.isBlank()) locs.add(s);
            }
            out.add(base("ashby", c)
                    .title(Json.str(j, "title"))
                    .location(String.join(" / ", locs))
                    .url(Json.firstStr(j, "jobUrl", "applyUrl"))
                    .description(Json.firstStr(j, "descriptionPlain", "descriptionHtml"))
                    .remote(Json.bool(j, "isRemote"))
                    .salary(Json.str(j, "compensation", "compensationTierSummary"))
                    .posted(Text.parseDate(Json.str(j, "publishedAt")))
                    .build());
        }
        return out;
    }

    // ---------------------------------------------------------------- Workday
    // All Workday career sites share one rate limit, so Workday calls are made one at a time across ALL companies,
    // at least WORKDAY_GAP_MS apart, and the whole Workday pass pauses for a while after an HTTP 429.
    private static final java.util.concurrent.Semaphore WORKDAY = new java.util.concurrent.Semaphore(1, true);
    private static final long WORKDAY_GAP_MS = 2000;
    private static final long WORKDAY_COOLDOWN_MS = 20 * 60 * 1000;
    private static volatile long workdayLastCall = 0;
    private static volatile long workdayCooldownUntil = 0;

    private static <T> T workdayCall(java.util.concurrent.Callable<T> call) throws Exception {
        if (System.currentTimeMillis() < workdayCooldownUntil) {
            throw new IllegalStateException("Workday asked us to slow down; skipped until the next refresh");
        }
        WORKDAY.acquire();
        try {
            // Re-check: a call made while this thread waited in line may have hit the rate limit
            if (System.currentTimeMillis() < workdayCooldownUntil) {
                throw new IllegalStateException("Workday asked us to slow down; skipped until the next refresh");
            }
            long wait = workdayLastCall + WORKDAY_GAP_MS - System.currentTimeMillis();
            if (wait > 0) Thread.sleep(wait);
            try {
                return call.call();
            } catch (Http.HttpStatusException e) {
                if (e.status() == 429) workdayCooldownUntil = System.currentTimeMillis() + WORKDAY_COOLDOWN_MS;
                throw e;
            } finally {
                workdayLastCall = System.currentTimeMillis();
            }
        } finally {
            WORKDAY.release();
        }
    }

    private List<RawJob> workday(Company c, String tenant, String dc, String site, Predicate<String> known, List<String> terms) throws Exception {
        require(tenant, dc, site);
        String host = "https://" + tenant + "." + dc + ".myworkdayjobs.com";
        String api = host + "/wday/cxs/" + tenant + "/" + site;
        Map<String, String> headers = Map.of("Origin", host, "Referer", host + "/" + site);
        Map<String, RawJob.Builder> found = new LinkedHashMap<>();
        Map<String, String> paths = new LinkedHashMap<>();
        List<String> wdTerms = terms.size() > 2 ? terms.subList(0, 2) : terms;
        for (String term : wdTerms) {
            String body = "{\"appliedFacets\":{},\"limit\":20,\"offset\":0,\"searchText\":" + Json.write(term) + "}";
            JsonNode r;
            try {
                r = workdayCall(() -> Http.postJson(api + "/jobs", body, headers));
            } catch (Http.HttpStatusException | IllegalStateException ex) {
                if (found.isEmpty()) throw ex;   // nothing yet: report it as this company's error
                break;                           // keep what the earlier search found
            }
            for (JsonNode j : Json.list(r, "jobPostings")) {
                String path = Json.str(j, "externalPath");
                if (path.isBlank()) continue;
                String url = host + "/" + site + path;
                if (found.containsKey(url)) continue;
                String loc = Json.str(j, "locationsText");
                found.put(url, base("workday", c)
                        .title(Json.str(j, "title"))
                        .location(loc)
                        .url(url)
                        .description(String.join(" ", Json.list(j, "bulletFields").stream().map(x -> x.asString("")).toList()))
                        .posted(Text.relative(Json.str(j, "postedOn")))
                        .term(term));
                paths.put(url, path);
            }
            pause();
        }
        // Details (description + exact location) for a few promising, not-yet-known postings:
        // only developer titles that are in India or list several locations (which may include India)
        int details = 0;
        for (Map.Entry<String, RawJob.Builder> e : found.entrySet()) {
            if (details >= MAX_DETAILS / 2) break;
            RawJob draft = e.getValue().build();
            boolean multi = draft.location() != null && draft.location().matches("\\d+ Locations?");
            if (known.test(e.getKey()) || !matcher.titleLooksRelevant(draft.title())) continue;
            if (!multi && !matcher.locationOk(draft.location(), false)) continue;
            try {
                String detailUrl = api + paths.get(e.getKey());
                JsonNode d = workdayCall(() -> Http.getJson(detailUrl));
                JsonNode info = d.path("jobPostingInfo");
                String loc = Json.str(info, "location");
                List<String> extra = Json.list(info, "additionalLocations").stream().map(x -> x.asString("")).toList();
                if (!extra.isEmpty()) loc = loc + " / " + String.join(" / ", extra);
                e.getValue().description(Json.str(info, "jobDescription")).location(loc.isBlank() ? draft.location() : loc);
                details++;
            } catch (Http.HttpStatusException | IllegalStateException ex) {
                break;      // rate-limited: keep everything found so far
            } catch (Exception ex) {
                // one slow or broken detail page must not lose the other postings
            }
            pause();
        }
        return found.values().stream().map(RawJob.Builder::build).toList();
    }

    // ---------------------------------------------------------------- SmartRecruiters
    private List<RawJob> smartRecruiters(Company c, String token, Predicate<String> known, List<String> terms) throws Exception {
        require(token);
        String api = "https://api.smartrecruiters.com/v1/companies/" + Http.enc(token) + "/postings";
        // A refresh lists all India postings; Explore / Find jobs searches each word instead
        List<JsonNode> postings = new ArrayList<>();
        if (terms == null || terms.isEmpty()) {
            postings.addAll(Json.list(Http.getJson(api + "?limit=100&country=in"), "content"));
        } else {
            for (String term : terms) {
                postings.addAll(Json.list(Http.getJson(api + "?limit=100&country=in&q=" + Http.enc(term)), "content"));
                pause();
            }
        }
        List<RawJob> out = new ArrayList<>();
        int details = 0;
        java.util.Set<String> seenIds = new java.util.HashSet<>();
        for (JsonNode j : postings) {
            String id = Json.str(j, "id");
            if (!seenIds.add(id)) continue;
            String url = "https://jobs.smartrecruiters.com/" + token + "/" + id;
            String loc = String.join(", ", List.of(Json.str(j, "location", "city"), Json.str(j, "location", "region"),
                    Json.str(j, "location", "country").toUpperCase()).stream().filter(s -> !s.isBlank()).toList());
            if ("IN".equals(Json.str(j, "location", "country").toUpperCase())) loc = loc + ", India";
            String desc = "";
            if (details < MAX_DETAILS && !known.test(url) && matcher.titleLooksRelevant(Json.str(j, "name"))) {
                try {
                    JsonNode d = Http.getJson(api + "/" + Http.enc(id));
                    JsonNode s = d.path("jobAd").path("sections");
                    desc = Json.str(s, "jobDescription", "text") + " " + Json.str(s, "qualifications", "text");
                    details++;
                    pause();
                } catch (Http.HttpStatusException ex) {
                    if (ex.status() == 429) details = MAX_DETAILS;
                }
            }
            out.add(base("smartrecruiters", c)
                    .title(Json.str(j, "name"))
                    .location(loc)
                    .url(url)
                    .description(desc)
                    .remote(Json.bool(j, "location", "remote"))
                    .posted(Text.parseDate(Json.str(j, "releasedDate")))
                    .build());
        }
        return out;
    }

    // ---------------------------------------------------------------- Oracle HCM Candidate Experience
    private List<RawJob> oracle(Company c, String host, String site, List<String> terms) throws Exception {
        require(host, site);
        Map<String, RawJob> found = new LinkedHashMap<>();
        for (String term : terms) {
            String kw = Http.enc(term).replace("+", "%20");
            String url = "https://" + host + "/hcmRestApi/resources/latest/recruitingCEJobRequisitions?onlyData=true"
                    + "&expand=requisitionList.secondaryLocations&finder=findReqs;siteNumber=" + site
                    + ",keyword=" + kw + ",sortBy=POSTING_DATES_DESC,limit=25";
            JsonNode r = Http.getJson(url);
            for (JsonNode item : Json.list(r, "items")) {
                for (JsonNode j : Json.list(item, "requisitionList")) {
                    String id = Json.str(j, "Id");
                    String jobUrl = "https://" + host + "/hcmUI/CandidateExperience/en/sites/" + site + "/job/" + id;
                    List<String> locs = new ArrayList<>();
                    locs.add(Json.str(j, "PrimaryLocation"));
                    for (JsonNode l : Json.list(j, "secondaryLocations")) locs.add(Json.str(l, "Name"));
                    found.putIfAbsent(jobUrl, base("oracle", c)
                            .title(Json.str(j, "Title"))
                            .location(String.join(" / ", locs.stream().filter(s -> !s.isBlank()).toList()))
                            .url(jobUrl)
                            .description(Json.firstStr(j, "ShortDescriptionStr", "ExternalDescriptionStr"))
                            .posted(Text.parseDate(Json.str(j, "PostedDate")))
                            .remote(Json.str(j, "WorkplaceType").toLowerCase().contains("remote"))
                            .term(term)
                            .build());
                }
            }
            pause();
        }
        return new ArrayList<>(found.values());
    }

    // ---------------------------------------------------------------- Eightfold
    private List<RawJob> eightfold(Company c, String sub, String domain, List<String> terms) throws Exception {
        require(sub, domain);
        // "aexp" -> aexp.eightfold.ai; a full host such as "apply.careers.microsoft.com" is used as it is
        String host = sub.contains(".") ? sub : sub + ".eightfold.ai";
        Map<String, RawJob> found = new LinkedHashMap<>();
        for (String term : terms) {
            String query = "?domain=" + Http.enc(domain) + "&query=" + Http.enc(term) + "&location=India&start=0&num=20";
            JsonNode r;
            try {
                r = Http.getJson("https://" + host + "/api/apply/v2/jobs" + query);
            } catch (Http.HttpStatusException e) {
                if (e.status() != 403 && e.status() != 404) throw e;
                String newer = "https://" + host + "/api/pcsx/search" + query; // newer Eightfold sites
                // only where robots.txt allows it (the first endpoint was checked before the read: robotsCheck)
                RobotsTxt.Verdict v = RobotsTxt.shared().check(newer);
                if (!v.allowed()) throw new IllegalStateException(v.message());
                r = Http.getJson(newer);
            }
            List<JsonNode> positions = Json.list(r, "positions");
            if (positions.isEmpty()) positions = Json.list(r, "data", "positions");
            for (JsonNode j : positions) {
                String id = Json.str(j, "id");
                String jobUrl = Json.firstStr(j, "canonicalPositionUrl", "positionUrl", "publicUrl");
                if (jobUrl.isBlank()) jobUrl = "https://" + host + "/careers?pid=" + id + "&domain=" + Http.enc(domain);
                else if (jobUrl.startsWith("/")) jobUrl = "https://" + host + jobUrl;
                List<String> locs = Json.list(j, "locations").stream()
                        .map(x -> x.isObject() ? Json.firstStr(x, "name", "location") : x.asString("")).toList();
                found.putIfAbsent(jobUrl, base("eightfold", c)
                        .title(Json.firstStr(j, "name", "title", "posting_name"))
                        .location(locs.isEmpty() ? Json.str(j, "location") : String.join(" / ", locs))
                        .url(jobUrl)
                        .description(Json.str(j, "job_description"))
                        .posted(eightfoldPosted(j))
                        .remote(Json.firstStr(j, "work_location_option", "workLocationOption", "locationFlexibility").toLowerCase().contains("remote"))
                        .term(term)
                        .build());
            }
            pause();
        }
        return new ArrayList<>(found.values());
    }

    /** "t_create" (or the newer sites' "postedTs") in epoch seconds; an absurd number is no date, not a lost read. */
    static java.time.Instant eightfoldPosted(JsonNode j) {
        Long t = Json.num(j, "t_create");
        return Text.epoch(t != null ? t : Json.num(j, "postedTs"));
    }

    // ---------------------------------------------------------------- Amazon (amazon.jobs public search)
    private List<RawJob> amazon(Company c, List<String> terms) throws Exception {
        Map<String, RawJob> found = new LinkedHashMap<>();
        for (String term : terms) {
            JsonNode r = Http.getJson("https://www.amazon.jobs/en/search.json?base_query=" + Http.enc(term)
                    + "&loc_query=India&country=IND&result_limit=50&sort=recent");
            for (JsonNode j : Json.list(r, "jobs")) {
                String url = "https://www.amazon.jobs" + Json.str(j, "job_path");
                found.putIfAbsent(url, base("amazon", c)
                        .title(Json.str(j, "title"))
                        .location(Json.firstStr(j, "normalized_location", "location", "city"))
                        .url(url)
                        .description(Json.str(j, "description_short") + " " + Json.str(j, "basic_qualifications")
                                + " " + Json.str(j, "preferred_qualifications"))
                        .posted(Text.parseDate(Json.str(j, "posted_date")))
                        .term(term)
                        .build());
            }
            pause();
        }
        return new ArrayList<>(found.values());
    }

    // ---------------------------------------------------------------- Workable
    private List<RawJob> workable(Company c, String token) throws Exception {
        require(token);
        JsonNode r = Http.getJson("https://apply.workable.com/api/v1/widget/accounts/" + Http.enc(token) + "?details=true");
        List<RawJob> out = new ArrayList<>();
        for (JsonNode j : Json.list(r, "jobs")) {
            String loc = String.join(", ", List.of(Json.str(j, "city"), Json.str(j, "state"), Json.str(j, "country"))
                    .stream().filter(s -> !s.isBlank()).toList());
            out.add(base("workable", c)
                    .title(Json.str(j, "title"))
                    .location(loc)
                    .url(Json.firstStr(j, "url", "application_url", "shortlink"))
                    .description(Json.str(j, "description"))
                    .remote(Json.bool(j, "telecommuting"))
                    .posted(Text.parseDate(Json.firstStr(j, "published_on", "created_at")))
                    .build());
        }
        return out;
    }

    // ---------------------------------------------------------------- Recruitee
    private List<RawJob> recruitee(Company c, String token) throws Exception {
        require(token);
        JsonNode r = Http.getJson("https://" + Http.enc(token) + ".recruitee.com/api/offers/");
        List<RawJob> out = new ArrayList<>();
        for (JsonNode j : Json.list(r, "offers")) {
            out.add(base("recruitee", c)
                    .title(Json.str(j, "title"))
                    .location(Json.firstStr(j, "location", "city", "country"))
                    .url(Json.firstStr(j, "careers_url", "careers_apply_url"))
                    .description(Json.str(j, "description") + " " + Json.str(j, "requirements"))
                    .remote(Json.bool(j, "remote"))
                    .posted(Text.parseDate(Json.str(j, "published_at")))
                    .build());
        }
        return out;
    }

    // ---------------------------------------------------------------- Breezy HR
    private List<RawJob> breezy(Company c, String token) throws Exception {
        require(token);
        JsonNode r = Http.getJson("https://" + Http.enc(token) + ".breezy.hr/json");
        List<RawJob> out = new ArrayList<>();
        for (JsonNode j : Json.list(r)) {
            String loc = Json.firstStr(j, "location.name", "location.city");
            String country = Json.str(j, "location", "country", "name");
            out.add(base("breezy", c)
                    .title(Json.str(j, "name"))
                    .location(country.isBlank() || loc.contains(country) ? loc : loc + ", " + country)
                    .url(Json.str(j, "url"))
                    .remote(Json.bool(j, "location", "is_remote"))
                    .posted(Text.parseDate(Json.str(j, "published_date")))
                    .build());
        }
        return out;
    }

    // ---------------------------------------------------------------- BambooHR
    private List<RawJob> bamboo(Company c, String token) throws Exception {
        require(token);
        JsonNode r = Http.getJson("https://" + Http.enc(token) + ".bamboohr.com/careers/list");
        List<RawJob> out = new ArrayList<>();
        for (JsonNode j : Json.list(r, "result")) {
            String loc = String.join(", ", List.of(Json.str(j, "location", "city"), Json.str(j, "location", "state"),
                    Json.firstStr(j, "location.country", "location.addressCountry")).stream().filter(s -> !s.isBlank()).toList());
            out.add(base("bamboohr", c)
                    .title(Json.str(j, "jobOpeningName"))
                    .location(loc)
                    .url("https://" + token + ".bamboohr.com/careers/" + Json.str(j, "id"))
                    .remote(Json.bool(j, "isRemote"))
                    .build());
        }
        return out;
    }
    // ---------------------------------------------------------------- SAP SuccessFactors career sites (RSS)
    private static final java.util.regex.Pattern SF_TITLE = java.util.regex.Pattern.compile("^(.*?)\\s*\\(([^()]*)\\)\\s*$");

    /** The career site's own RSS search feed: https://{host}/services/rss/job/?locale=en_US&keywords={word}. */
    private List<RawJob> successFactors(Company c, String host, List<String> terms) throws Exception {
        require(host);
        // A public host name only ("careers.ey.com"; a scheme or path around it is dropped), never a local address
        String h = FeedSupport.host(host);
        require(h);
        Map<String, RawJob> found = new LinkedHashMap<>();
        for (String term : terms) {
            String xml = Http.get("https://" + h + "/services/rss/job/?locale=en_US&keywords=" + Http.enc(term),
                    Map.of("Accept", "application/rss+xml, application/xml;q=0.9, */*;q=0.5"));
            for (RawJob j : successFactorsItems(xml, c.getName(), term)) found.putIfAbsent(j.url(), j);
            pause();
        }
        return new ArrayList<>(found.values());
    }

    /**
     * The jobs in one SuccessFactors RSS answer. A search without matches still sends one item, "No jobs currently
     * available - Check out our other opportunities.", linking to the site's home page: it is not a job and is skipped,
     * as is any item whose link is not a job page (/job/... or a numeric job id at the end).
     */
    static List<RawJob> successFactorsItems(String xml, String company, String term) {
        List<RawJob> out = new ArrayList<>();
        for (org.jsoup.nodes.Element item : FeedSupport.xml(xml).select("item")) {
            String rawTitle = text(item.selectFirst("title"));
            String link = text(item.selectFirst("link"));
            if (link.isBlank() || rawTitle.isBlank() || sfPlaceholder(rawTitle, link)) continue;
            String title = rawTitle, loc = "";
            java.util.regex.Matcher m = SF_TITLE.matcher(rawTitle);
            if (m.matches()) {               // "Java Developer (Bengaluru, IN)"
                title = m.group(1).trim();
                loc = m.group(2).trim();
                if (loc.matches("(?i).*,\\s*IN$")) loc = loc.replaceFirst("(?i),\\s*IN$", ", India"); // "Bengaluru, IN" -> "Bengaluru, India"
            }
            out.add(FeedSupport.job("successfactors", company)
                    .title(title)
                    .location(loc)
                    .url(link)
                    .description(text(item.selectFirst("description")))
                    // "Tue, 22 Dec 2026 2:01:00 GMT": the unpadded hour is not RFC 1123, so the lenient parser
                    .posted(FeedSupport.date(text(item.selectFirst("pubDate"))))
                    .term(term)
                    .build());
        }
        return out;
    }

    private static final java.util.regex.Pattern SF_NO_JOBS = java.util.regex.Pattern.compile(
            "(?i)^\\s*no\\s+(?:jobs?|job\\s+openings?|openings?|positions?|vacancies|results?)\\b.*");

    private static boolean sfPlaceholder(String title, String link) {
        String path = link.replaceFirst("(?i)^https?://[^/]*", "").replaceFirst("[?#].*$", "");
        boolean jobPage = path.contains("/job/") || path.matches(".*/\\d{4,}/?");
        return !jobPage || SF_NO_JOBS.matcher(title).matches();
    }

    private static String text(org.jsoup.nodes.Element e) {
        return e == null ? "" : e.text().trim();
    }

    // ---------------------------------------------------------------- robots.txt guard

    /**
     * Job systems read through endpoints that are not a documented public API but the ones the company's own careers
     * site uses: they are read only where that host's robots.txt allows them. The documented public job-board APIs
     * (Greenhouse, Lever, Ashby, SmartRecruiters, Workable, Recruitee, Breezy, BambooHR, Personio, Teamtailor, JazzHR,
     * Pinpoint) are published for exactly this use and are exempt.
     */
    public static final Set<String> ROBOTS_GUARDED = Set.of("workday", "phenom", "eightfold", "oracle", "radancy", "avature",
            "successfactors", "taleo", "zohorecruit", "freshteam", "jobvite", "keka", "amazon");

    public static boolean robotsGuarded(String type) {
        return type != null && ROBOTS_GUARDED.contains(type);
    }

    /** Search word in the probe addresses: robots.txt rules name paths and parameters, not search words. */
    private static final String PROBE_WORD = "developer";

    /**
     * The addresses a reader of this type requests, one of each kind (search or list, job page), built the way the
     * reader builds them, for the robots.txt check before a read. Empty for exempt types and when parameters are
     * missing (the reader reports that itself). Not probed: Radancy's child sitemaps and job links on other hosts
     * (Avature's *.avature.net), which only the answers name; Eightfold's newer endpoint, checked when it is needed.
     */
    public static List<String> robotsProbes(String type, JsonNode params, String careersUrl) {
        if (!robotsGuarded(type)) return List.of();
        JsonNode p = params == null ? Json.parse("{}") : params;
        String w = Http.enc(PROBE_WORD);
        try {
            return switch (type) {
                case "workday" -> {
                    String tenant = Json.str(p, "tenant"), dc = Json.str(p, "dc"), site = Json.str(p, "site");
                    require(tenant, dc, site);
                    String api = "https://" + tenant + "." + dc + ".myworkdayjobs.com/wday/cxs/" + tenant + "/" + site;
                    yield List.of(api + "/jobs", api + "/job/x");
                }
                case "phenom" -> {
                    PhenomFeed.Site s = PhenomFeed.site(p);
                    require(s.host(), s.refNum());
                    yield List.of("https://" + s.host() + "/widgets", s.base() + "job/1/x");
                }
                case "eightfold" -> {
                    String sub = Json.firstStr(p, "subdomain", "token"), domain = Json.str(p, "domain");
                    require(sub, domain);
                    String host = sub.contains(".") ? sub : sub + ".eightfold.ai";
                    yield List.of("https://" + host + "/api/apply/v2/jobs?domain=" + Http.enc(domain) + "&query=" + w
                            + "&location=India&start=0&num=20");
                }
                case "oracle" -> {
                    String host = Json.str(p, "host"), site = Json.str(p, "site");
                    require(host, site);
                    yield List.of("https://" + host + "/hcmRestApi/resources/latest/recruitingCEJobRequisitions?onlyData=true"
                            + "&expand=requisitionList.secondaryLocations&finder=findReqs;siteNumber=" + site
                            + ",keyword=" + w + ",sortBy=POSTING_DATES_DESC,limit=25");
                }
                case "amazon" -> List.of("https://www.amazon.jobs/en/search.json?base_query=" + w
                        + "&loc_query=India&country=IND&result_limit=50&sort=recent");
                case "successfactors" -> {
                    String h = FeedSupport.host(Json.firstStr(p, "host", "token"));
                    require(h);
                    yield List.of("https://" + h + "/services/rss/job/?locale=en_US&keywords=" + w);
                }
                case "keka" -> {
                    String tenant = Json.firstStr(p, "tenant", "token");
                    require(tenant);
                    yield List.of("https://" + tenant.replaceFirst("(?i)\\.keka\\.com.*$", "") + ".keka.com/careers/api/jobs/default/active");
                }
                case "taleo" -> {
                    String host = FeedSupport.host(Json.str(p, "host"));
                    String section = FeedSupport.token(Json.firstStr(p, "section", "token"));
                    require(host, section);
                    String portal = Json.str(p, "portal").matches("\\d{3,20}") ? Json.str(p, "portal") : "";
                    String base = "https://" + host + "/careersection/";
                    List<String> out = new ArrayList<>();
                    if (portal.isBlank()) out.add(base + section + "/jobsearch.ftl?lang=en");   // where the portal is looked up
                    out.add(base + "rest/jobboard/searchjobs?lang=en&portal=" + (portal.isBlank() ? "1" : portal));
                    out.add(base + section + "/jobdetail.ftl?job=1&lang=en");
                    yield out;
                }
                case "zohorecruit" -> {
                    String raw = Json.firstStr(p, "host", "token");
                    String host = FeedSupport.host(raw.contains(".") ? raw : raw + ".zohorecruit.com");
                    String portal = FeedSupport.token(Json.str(p, "portal"));
                    require(host);
                    String base = "https://" + host + "/jobs/" + (portal.isBlank() ? "Careers" : portal);
                    yield List.of(base, base + "/1/x");
                }
                case "freshteam" -> {
                    String raw = Json.firstStr(p, "host", "token");
                    String host = FeedSupport.host(raw.contains(".") ? raw : raw + ".freshteam.com");
                    require(host);
                    yield List.of("https://" + host + "/jobs", "https://" + host + "/jobs/x/x");
                }
                case "jobvite" -> {
                    String slug = FeedSupport.token(Json.firstStr(p, "token", "slug"));
                    require(slug);
                    yield List.of("https://jobs.jobvite.com/" + slug + "/search?q=" + w, "https://jobs.jobvite.com/" + slug + "/job/x");
                }
                case "avature" -> {
                    AvatureFeed.Portal portal = AvatureFeed.portal(p);
                    require(portal.host(), portal.portal());
                    yield List.of(portal.feed(PROBE_WORD),
                            "https://" + portal.host() + "/" + portal.locale() + "/" + portal.portal() + "/JobDetail/x/1");
                }
                case "radancy" -> {
                    String host = FeedSupport.host(Json.firstStr(p, "host", "token"));
                    require(host);
                    yield List.of("https://" + host + "/sitemap.xml", "https://" + host + "/" + radancyLanguage(host, careersUrl) + "job/x/x/1/1");
                }
                default -> List.of();
            };
        } catch (IllegalStateException e) {
            return List.of();                   // parameters missing: the reader says so
        }
    }

    /**
     * Job links on some Radancy sites start with a language ("careers.amgen.com/en/job/..."), which the careers
     * address shows: "en/" then, "" otherwise. The sitemap that names the links is only read after the check.
     */
    private static String radancyLanguage(String host, String careersUrl) {
        if (Text.blank(careersUrl) || !FeedSupport.host(careersUrl).equals(host)) return "";
        String first = careersUrl.trim().replaceFirst("(?i)^https?://[^/]*/?", "").split("[/?#]", 2)[0];
        return first.matches("[A-Za-z]{2}(?:[-_][A-Za-z]{2})?") ? first + "/" : "";
    }

    /**
     * What robots.txt says about reading this company now: the first probe address it disallows, otherwise allowed
     * (with a note when a robots.txt answered 401 / 403 and could not be checked). No request for exempt types.
     */
    public static RobotsTxt.Verdict robotsCheck(Company c) {
        return robotsCheck(c, RobotsTxt.shared());
    }

    static RobotsTxt.Verdict robotsCheck(Company c, RobotsTxt robots) {
        String type = c.getAtsType();
        if (!robotsGuarded(type)) return RobotsTxt.Verdict.ALLOWED;
        JsonNode p;
        try {
            p = Json.parse(c.getAtsParams() == null ? "{}" : c.getAtsParams());
        } catch (RuntimeException e) {
            return RobotsTxt.Verdict.ALLOWED;   // broken parameters: the reader reports them
        }
        RobotsTxt.Verdict noted = RobotsTxt.Verdict.ALLOWED;
        for (String url : robotsProbes(type, p, c.getCareersUrl())) {
            RobotsTxt.Verdict v = "workday".equals(type) ? workdayRobots(robots, url) : robots.check(url);
            if (!v.allowed()) return v;
            if (v.note() != null && noted.note() == null) noted = v;
        }
        return noted;
    }

    /** Workday sites share one rate limit: a robots.txt there that is not known yet waits its turn like every Workday call. */
    private static RobotsTxt.Verdict workdayRobots(RobotsTxt robots, String url) {
        if (robots.cached(url)) return robots.check(url);
        try {
            return workdayCall(() -> robots.check(url));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return RobotsTxt.Verdict.ALLOWED;
        } catch (Exception e) {
            return RobotsTxt.Verdict.ALLOWED;   // cooling down after an HTTP 429: the reader reports that itself
        }
    }

    // ---------------------------------------------------------------- Keka (Indian HR system) careers
    private List<RawJob> keka(Company c, String tenant) throws Exception {
        require(tenant);
        String t = tenant.replaceFirst("(?i)\\.keka\\.com.*$", "");
        JsonNode r = Http.getJson("https://" + t + ".keka.com/careers/api/jobs/default/active");
        List<RawJob> out = new ArrayList<>();
        for (JsonNode j : Json.list(r)) {
            List<String> locs = new ArrayList<>();
            for (JsonNode l : Json.list(j, "jobLocations")) {
                String s = String.join(", ", List.of(Json.str(l, "city"), Json.str(l, "countryName")).stream().filter(x -> !x.isBlank()).toList());
                if (s.isBlank()) s = Json.str(l, "name");
                if (!s.isBlank()) locs.add(s);
            }
            String exp = Json.str(j, "experience");
            String skills = String.join(", ", Json.list(j, "skillNames").stream().map(x -> x.asString("")).toList());
            out.add(base("keka", c)
                    .title(Json.str(j, "title"))
                    .location(String.join(" / ", locs))
                    .url("https://" + t + ".keka.com/careers/jobdetails/" + Json.str(j, "id"))
                    .description(Json.str(j, "description") + (exp.isBlank() ? "" : " Experience: " + exp + " years.")
                            + (skills.isBlank() ? "" : " Skills: " + skills))
                    .posted(Text.parseDate(Json.str(j, "publishedOn")))
                    .build());
        }
        return out;
    }
}
