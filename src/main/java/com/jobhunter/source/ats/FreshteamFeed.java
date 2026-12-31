package com.jobhunter.source.ats;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;
import com.jobhunter.util.Text;

import tools.jackson.databind.JsonNode;

/**
 * Freshteam (Freshworks) career sites, {company}.freshteam.com/jobs. Their robots.txt allows only /jobs, so the app
 * reads that page (every opening with its place) and, for a few promising jobs, the job page's JobPosting data.
 * The JSON widget endpoint under /hire/ is disallowed and is not used. Freshworks is winding Freshteam down, so
 * boards disappear: a missing board is reported, not silently empty.
 * <p>
 * Params: {@code host} ("acme.freshteam.com") or {@code token} ("acme").
 */
final class FreshteamFeed {

    static final String SOURCE = "freshteam";

    private FreshteamFeed() {}

    /**
     * Every job link on the /jobs page, once (each job is linked from its title and from its Apply button). Only
     * https links on the board's own host or another freshteam.com board count: promising ones get their page read,
     * so the page cannot send the app anywhere else.
     */
    static List<RawJob.Builder> parseList(String html, String base, String company) {
        Document doc = FeedSupport.html(html, base);
        String boardHost = FeedSupport.host(base);
        Map<String, RawJob.Builder> out = new LinkedHashMap<>();
        for (Element a : doc.select("a[href^=/jobs/][data-portal-location], a[href*=.freshteam.com/jobs/][data-portal-location]")) {
            String url = a.absUrl("href").replaceFirst("[?#].*$", "");
            String host = FeedSupport.host(url);
            boolean onBoard = url.startsWith("https://") && !host.isEmpty() && (host.equals(boardHost) || host.endsWith(".freshteam.com"));
            if (!onBoard || !url.contains("/jobs/") || out.containsKey(url)) continue;
            String title = FeedSupport.text(a.selectFirst(".job-title"));
            if (title.isBlank()) title = FeedSupport.unslug(Text.firstNonBlank(a.attr("data-portal-title"), ""));
            out.put(url, FeedSupport.job(SOURCE, company)
                    .title(title)
                    .location(a.attr("data-portal-location").trim())
                    .url(url)
                    .remote("true".equalsIgnoreCase(a.attr("data-portal-remote-location").trim())));
        }
        return new ArrayList<>(out.values());
    }

    /** An unknown company name still gets HTTP 200, with a short "We couldn't find" page and no job list. */
    static boolean isBoard(String html) {
        Document doc = FeedSupport.html(html, "");
        return doc.selectFirst("[data-portal-id=jobs_list], .job-role-list, a[data-portal-location]") != null;
    }

    static List<RawJob> read(FeedContext cx, JsonNode p) throws Exception {
        String raw = Json.firstStr(p, "host", "token");        // "dextragroup" or "dextragroup.freshteam.com"
        String host = FeedSupport.host(raw.contains(".") ? raw : raw + ".freshteam.com");
        FeedSupport.require(host);
        String base = "https://" + host + "/jobs";
        String page = Http.get(base, FeedSupport.ACCEPT_HTML);
        if (!isBoard(page)) throw new IllegalStateException("No Freshteam job board at " + Http.shorten(base));
        List<RawJob> out = new ArrayList<>();
        for (RawJob.Builder b : parseList(page, base, cx.company())) {
            RawJob draft = b.build();
            if (cx.wantDetail(draft.url(), draft.title(), draft.location())) {
                cx.pause();
                try {
                    JobPostingLd.read(Http.get(draft.url(), FeedSupport.ACCEPT_HTML)).ifPresent(d -> {
                        b.description(d.description()).posted(d.posted());
                        if (Text.blank(draft.location()) && !Text.blank(d.location())) b.location(d.location());
                        if (d.remote()) b.remote(true);
                    });
                } catch (Http.HttpStatusException ex) {
                    if (ex.status() == 429) cx.stopDetails();
                } catch (Exception ex) {
                    // one broken job page must not lose the other postings
                }
            }
            out.add(b.build());
        }
        return out;
    }
}
