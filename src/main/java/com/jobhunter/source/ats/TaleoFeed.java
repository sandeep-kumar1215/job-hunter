package com.jobhunter.source.ats;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jsoup.nodes.Element;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;
import com.jobhunter.util.Text;

import tools.jackson.databind.JsonNode;

/**
 * Oracle Taleo Enterprise career sections ({tenant}.taleo.net/careersection/{section}/...): the JSON search that the
 * section's own job-search page posts to /careersection/rest/jobboard/searchjobs. The search word goes to the server,
 * and so does an India filter once the section's own id for "India" is known (it differs per tenant).
 * <p>
 * Params: {@code host} ("fao.taleo.net"), {@code section} ("fao_external"; "token" is read as a fallback) and
 * optional {@code portal} (the section's portal number; looked up on its job-search page when missing).
 */
final class TaleoFeed {

    static final String SOURCE = "taleo";

    /** Taleo answers 500 without the time-zone headers its own page sends (verified on fao.taleo.net). */
    private static final Map<String, String> HEADERS = Map.of("tz", "GMT+05:30", "tzname", "Asia/Calcutta");

    private static final Pattern PORTAL = Pattern.compile("portalNo\\s*:\\s*'(\\d{3,20})'|[?&;]portal=(\\d{3,20})");

    /** Learned once per run: a section's portal number and its LOCATION facet id for India. */
    private static final Map<String, String> PORTALS = new ConcurrentHashMap<>();
    private static final Map<String, String> INDIA_IDS = new ConcurrentHashMap<>();

    private TaleoFeed() {}

    record Section(String host, String section, String portal) {
        String jobUrl(String contestNo) {
            return "https://" + host + "/careersection/" + section + "/jobdetail.ftl?job=" + Http.enc(contestNo) + "&lang=en";
        }
    }

    static String searchBody(String keyword, String indiaId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("KEYWORD", keyword == null ? "" : keyword);
        fields.put("LOCATION", "");
        List<Object> filters = indiaId == null ? List.of() : List.of(Map.of("id", "LOCATION", "selectedValues", List.of(indiaId)));
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("multilineEnabled", false);
        b.put("sortingSelection", Map.of("sortBySelectionParam", "3", "ascendingSortingOrder", "false"));
        b.put("fieldData", Map.of("fields", fields, "valid", true));
        b.put("filterSelectionParam", Map.of("searchFilterSelections", filters));
        b.put("advancedSearchFiltersSelectionParam", Map.of("searchFilterSelections", List.of()));
        b.put("pageNo", 1);
        return Json.write(b);
    }

    /** Requisitions in one search answer. Columns are set up by each employer; Taleo says which ones are title / place. */
    static List<RawJob> parseSearch(JsonNode r, Section s, String company, String term) {
        List<RawJob> out = new ArrayList<>();
        for (JsonNode j : Json.list(r, "requisitionList")) {
            List<JsonNode> cols = Json.list(j, "column");
            String contest = Json.firstStr(j, "contestNo", "jobId");
            Long titleCol = num(j, "linkedColumn");
            int t = titleCol == null || titleCol < 0 || titleCol >= cols.size() ? 0 : titleCol.intValue();
            String title = cols.isEmpty() ? "" : cols.get(t).asString("");
            if (contest.isBlank() || title.isBlank()) continue;
            List<String> places = new ArrayList<>();
            for (JsonNode c : Json.list(j, "locationsColumns")) {
                Long i = num(c);
                if (i != null && i >= 0 && i < cols.size()) places.addAll(locations(cols.get(i.intValue()).asString("")));
            }
            out.add(FeedSupport.job(SOURCE, company)
                    .title(title)
                    .location(FeedSupport.join(" / ", places))
                    .url(s.jobUrl(contest))
                    .term(term)
                    .build());
        }
        return out;
    }

    /** A location column holds a JSON list as text: "[\"India-Karnataka-Bangalore\"]". */
    static List<String> locations(String cell) {
        if (Text.blank(cell)) return List.of();
        String c = cell.trim();
        if (c.startsWith("[")) {
            try {
                return Json.list(Json.parse(c)).stream().map(x -> x.asString("")).filter(x -> !x.isBlank()).toList();
            } catch (RuntimeException e) {
                // not JSON after all: use the text as it is
            }
        }
        return List.of(c);
    }

    /** Json.num that also survives a number too big for a long (Jackson 3's longValue() throws on those). */
    private static Long num(JsonNode n, String... path) {
        try {
            return Json.num(n, path);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** The section's id for "India" in this answer's LOCATION facet, when filtering by it would narrow the list. */
    static String indiaFacet(JsonNode r) {
        Long total = num(r, "pagingData", "totalCount");
        for (JsonNode f : Json.list(r, "facetResults")) {
            if (!"LOCATION".equals(Json.str(f, "id"))) continue;
            for (JsonNode v : Json.list(f, "facetValueResults")) {
                if (!"india".equalsIgnoreCase(Json.str(v, "text").trim())) continue;
                Long n = num(v, "quantity");
                if (total != null && n != null && n >= total) return null;   // everything is in India already
                return Json.str(v, "id").isBlank() ? null : Json.str(v, "id");
            }
        }
        return null;
    }

    /** The portal number in a career section's job-search page ("portalNo: '101430233'" or a "portal=" link). */
    static String portalFromPage(String html) {
        Matcher m = PORTAL.matcher(html == null ? "" : html);
        return m.find() ? (m.group(1) != null ? m.group(1) : m.group(2)) : "";
    }

    /**
     * The description on a jobdetail.ftl page: Taleo keeps the page's fields in the hidden "initialHistory" input,
     * separated by "!|!" and percent-encoded; the description is the longest field that holds HTML.
     */
    static String descriptionFromDetail(String html) {
        Element in = FeedSupport.html(html, "").selectFirst("input#initialHistory, input[name=initialHistory]");
        if (in == null) return "";
        String best = "";
        for (String part : in.attr("value").split("!\\|!")) {
            String d = part;
            for (int i = 0; i < 3 && d.contains("%"); i++) d = FeedSupport.percentDecode(d);
            d = d.replace("\\:", ":").replaceFirst("^!\\*!", "");
            if (d.length() > best.length() && d.contains("<")) best = d;
        }
        return best;
    }

    static List<RawJob> read(FeedContext cx, JsonNode p, List<String> terms) throws Exception {
        String host = FeedSupport.host(Json.str(p, "host"));
        String section = FeedSupport.token(Json.firstStr(p, "section", "token"));
        FeedSupport.require(host, section);
        String key = host + "/" + section;
        String portal = Json.str(p, "portal").matches("\\d{3,20}") ? Json.str(p, "portal") : PORTALS.getOrDefault(key, "");
        if (portal.isBlank()) {
            portal = discoverPortal(host, section);
            cx.pause();
        }
        Section s = new Section(host, section, portal);
        String api = "https://" + host + "/careersection/rest/jobboard/searchjobs?lang=en&portal=" + portal;
        Map<String, RawJob> found = FeedSupport.searchEach(cx, terms, RawJob::url, term -> {
            JsonNode r = Http.postJson(api, searchBody(term, INDIA_IDS.get(key)), HEADERS);
            if (!INDIA_IDS.containsKey(key)) {
                String india = indiaFacet(r);
                if (india != null) {       // narrow this word (and the next ones) to India on the server
                    INDIA_IDS.put(key, india);
                    cx.pause();
                    r = Http.postJson(api, searchBody(term, india), HEADERS);
                }
            }
            return parseSearch(r, s, cx.company(), term);
        });
        return withDetails(cx, found);
    }

    /** The job-search page names the portal; a section that sends visitors elsewhere has no readable search. */
    private static String discoverPortal(String host, String section) throws Exception {
        Http.Page page = Http.page("https://" + host + "/careersection/" + section + "/jobsearch.ftl?lang=en");
        String portal = FeedSupport.host(page.finalUrl()).equals(host) ? portalFromPage(page.body()) : "";
        if (portal.isBlank()) throw new IllegalStateException("feed parameters missing");
        PORTALS.put(host + "/" + section, portal);
        return portal;
    }

    private static List<RawJob> withDetails(FeedContext cx, Map<String, RawJob> found) {
        List<RawJob> out = new ArrayList<>();
        for (RawJob j : found.values()) {
            RawJob job = j;
            // Without an India facet the list holds every country: a foreign place there is not worth a page
            if (cx.wantDetail(j.url(), j.title(), j.location())) {
                try {
                    String desc = descriptionFromDetail(Http.get(j.url(), FeedSupport.ACCEPT_HTML));
                    if (!desc.isBlank()) job = copyWithDescription(j, desc);
                } catch (Http.HttpStatusException ex) {
                    if (ex.status() == 429) cx.stopDetails();
                } catch (Exception ex) {
                    // one broken job page must not lose the other postings
                }
                cx.pause();
            }
            out.add(job);
        }
        return out;
    }

    private static RawJob copyWithDescription(RawJob j, String description) {
        return new RawJob(j.source(), j.sourceDetail(), j.title(), j.company(), j.location(), j.url(), description,
                j.postedAt(), j.remote(), j.salaryText(), j.searchTerm(), j.manual());
    }
}
