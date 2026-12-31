package com.jobhunter.source.ats;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jsoup.nodes.Element;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/**
 * Teamtailor career sites ({company}.teamtailor.com or the employer's own domain): the documented jobs RSS,
 * /jobs.rss?per_page=100&offset=N, with places in the tt: namespace. It has no search word, so the whole board is
 * read (at most two pages) and the matcher filters it.
 * <p>
 * Params: {@code host} ("acme.teamtailor.com" or the employer's own careers host) or {@code token} ("acme").
 */
final class TeamtailorFeed {

    static final String SOURCE = "teamtailor";
    static final int PER_PAGE = 100;
    private static final int MAX_PAGES = 2;

    private TeamtailorFeed() {}

    static List<RawJob> parse(String xml, String company) {
        List<RawJob> out = new ArrayList<>();
        for (Element item : FeedSupport.xml(xml).select("item")) {
            String link = FeedSupport.childText(item, "link");
            String title = FeedSupport.childText(item, "title");
            if (link.isBlank() || title.isBlank()) continue;
            List<String> places = new ArrayList<>();
            for (Element l : item.select("tt|location")) {
                String city = FeedSupport.text(l.selectFirst("tt|city"));
                String country = FeedSupport.text(l.selectFirst("tt|country"));
                String one = FeedSupport.join(", ", city, country);
                places.add(one.isBlank() ? FeedSupport.text(l.selectFirst("tt|name")) : one);
            }
            // Teamtailor's remote states: none, hybrid, temporary, fully
            String remote = FeedSupport.childText(item, "remoteStatus").toLowerCase();
            out.add(FeedSupport.job(SOURCE, company)
                    .title(title)
                    .location(FeedSupport.join(" / ", places))
                    .url(link)
                    .description(FeedSupport.childText(item, "description"))
                    .posted(FeedSupport.date(FeedSupport.childText(item, "pubDate")))
                    .remote(remote.equals("fully") || remote.equals("remote"))
                    .build());
        }
        return out;
    }

    static List<RawJob> read(FeedContext cx, JsonNode p) throws Exception {
        String raw = Json.firstStr(p, "host", "token");            // "acme" or "careers.acme.com"
        String host = FeedSupport.host(raw.contains(".") ? raw : raw + ".teamtailor.com");
        FeedSupport.require(host);
        Map<String, RawJob> found = new LinkedHashMap<>();
        for (int page = 0; page < MAX_PAGES; page++) {
            List<RawJob> jobs;
            try {
                jobs = parse(Http.get("https://" + host + "/jobs.rss?per_page=" + PER_PAGE + "&offset=" + page * PER_PAGE,
                        FeedSupport.ACCEPT_XML), cx.company());
            } catch (java.io.IOException | RuntimeException e) {
                if (page == 0) throw e;          // the first page is the board itself: this company's error
                break;                           // keep the first page
            }
            for (RawJob j : jobs) found.putIfAbsent(j.url(), j);
            if (jobs.size() < PER_PAGE) break;
            cx.pause();
        }
        return new ArrayList<>(found.values());
    }
}
