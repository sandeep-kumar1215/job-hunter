package com.jobhunter.source.ats;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;
import com.jobhunter.util.Text;

import tools.jackson.databind.JsonNode;

/**
 * Phenom career sites (careers.cisco.com, careers.abb, ...): the same POST /widgets "refineSearch" call the site's
 * own search page makes, with the search word and the India filter applied on the server. robots.txt on these
 * sites blocks /apply, /px-widgets and similar, not /widgets or the /job/ pages.
 * <p>
 * Params: {@code host} (the careers host; "token" is read as a fallback), {@code refNum} (Phenom's site id), and
 * optional {@code locale} ("en_global") and {@code country} ("global") of the site's URLs. AtsDetector reads all
 * four from the page's phApp settings.
 */
final class PhenomFeed {

    static final String SOURCE = "phenom";
    private static final int PAGE_SIZE = 25;

    private PhenomFeed() {}

    /** One career site: host, Phenom's id for it, and the locale / country part of its URLs ("en_global", "global"). */
    record Site(String host, String refNum, String locale, String country) {
        String lang() {
            int i = locale.indexOf('_');
            return i > 0 ? locale.substring(0, i) : locale;
        }

        /** "https://careers.cisco.com/global/en/" */
        String base() {
            return "https://" + host + "/" + country + "/" + lang() + "/";
        }
    }

    static Site site(JsonNode p) {
        String locale = Json.str(p, "locale").toLowerCase();
        String country = Json.str(p, "country").toLowerCase();
        return new Site(FeedSupport.host(Json.firstStr(p, "host", "token")), FeedSupport.token(Json.str(p, "refNum")),
                locale.matches("[a-z]{2}_[a-z]{2,10}") ? locale : "en_global",
                country.matches("[a-z]{2,10}") ? country : "global");
    }

    /** The body the site's own search box sends; "India" is the country facet's value on every site tested. */
    static String searchBody(Site s, String term, int from) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("lang", s.locale());
        b.put("deviceType", "desktop");
        b.put("country", s.country());
        b.put("pageName", "search-results");
        b.put("ddoKey", "refineSearch");
        b.put("sortBy", "");
        b.put("subsearch", "");
        b.put("from", from);
        b.put("jobs", true);
        b.put("counts", true);
        b.put("all_fields", List.of("country", "city"));
        b.put("size", PAGE_SIZE);
        b.put("clearAll", false);
        b.put("jdsource", "facets");
        b.put("isSliderEnable", false);
        b.put("siteType", "external");
        b.put("keywords", term == null ? "" : term);
        b.put("global", true);
        b.put("selected_fields", Map.of("country", List.of("India")));
        b.put("locationData", Map.of());
        b.put("refNum", s.refNum());
        return Json.write(b);
    }

    /** Jobs in one refineSearch answer; a site that changed its API fails here, loudly, for this company only. */
    static List<RawJob.Builder> parseSearch(JsonNode r, Site s, String company, String term) {
        JsonNode rs = r.path("refineSearch");
        String status = Json.str(rs, "status");
        if (rs.isMissingNode() || (!status.isBlank() && !"200".equals(status))) {
            throw new IllegalStateException("Phenom search answered " + (status.isBlank() ? "something unexpected" : "status " + status));
        }
        List<RawJob.Builder> out = new ArrayList<>();
        for (JsonNode j : Json.list(rs, "data", "jobs")) {
            String id = Json.str(j, "jobId");
            String title = Json.str(j, "title");
            if (id.isBlank() || title.isBlank()) continue;
            List<String> locs = new ArrayList<>();
            for (JsonNode l : Json.list(j, "multi_location")) locs.add(l.asString(""));
            if (locs.isEmpty()) locs.add(Json.firstStr(j, "cityStateCountry", "location"));
            if (FeedSupport.join("", locs).isBlank()) locs.add(FeedSupport.join(", ", Json.str(j, "city"), Json.str(j, "country")));
            out.add(FeedSupport.job(SOURCE, company)
                    .title(title)
                    .location(FeedSupport.join(" / ", locs))
                    .url(s.base() + "job/" + Http.enc(id).replace("+", "%20") + "/" + FeedSupport.slug(title))
                    .description(Json.str(j, "descriptionTeaser"))
                    .posted(FeedSupport.date(Json.firstStr(j, "postedDate", "dateCreated")))
                    .remote(Json.firstStr(j, "RemoteType", "remoteType", "workplaceType").toLowerCase().contains("remote"))
                    .term(term));
        }
        return out;
    }

    static List<RawJob> read(FeedContext cx, JsonNode params, List<String> terms) throws Exception {
        Site s = site(params);
        FeedSupport.require(s.host(), s.refNum());
        Map<String, RawJob.Builder> found = FeedSupport.searchEach(cx, terms, b -> b.build().url(),
                term -> parseSearch(Http.postJson("https://" + s.host() + "/widgets", searchBody(s, term, 0), null), s, cx.company(), term));
        // The list has a short teaser only: the job page's JobPosting data has the whole description
        for (Map.Entry<String, RawJob.Builder> e : found.entrySet()) {
            if (!cx.detailsLeft()) break;
            RawJob draft = e.getValue().build();
            if (!cx.wantDetail(draft.url(), draft.title())) continue;
            try {
                JobPostingLd.read(Http.get(draft.url(), FeedSupport.ACCEPT_HTML)).ifPresent(d -> {
                    if (!Text.blank(d.description())) e.getValue().description(d.description());
                    if (draft.postedAt() == null && d.posted() != null) e.getValue().posted(d.posted());
                });
            } catch (Http.HttpStatusException ex) {
                if (ex.status() == 429) cx.stopDetails();
            } catch (Exception ex) {
                // one slow or broken job page must not lose the other postings
            }
            cx.pause();
        }
        return found.values().stream().map(RawJob.Builder::build).toList();
    }
}
