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

import tools.jackson.databind.JsonNode;

/**
 * Jobvite career sites, jobs.jobvite.com/{company}. Its search page takes the search word on the server
 * (/search?q=...) and lists title and place; the job page has the description. The legacy all-jobs XML feed
 * (app.jobvite.com/CompanyJobs/Xml.aspx) is one multi-megabyte answer per company and timed out after 60 s on a
 * large board, so it is not used. jobs.jobvite.com has no robots.txt rules.
 * <p>
 * Params: {@code token} (the board name in jobs.jobvite.com/{token}; "slug" is read as a fallback).
 */
final class JobviteFeed {

    static final String SOURCE = "jobvite";

    private JobviteFeed() {}

    /**
     * Rows of a search or jobs page; the "featured jobs" box repeats some of them and is skipped. Only job links on
     * jobs.jobvite.com count: promising ones get their page read, so the page cannot send the app anywhere else.
     */
    static List<RawJob.Builder> parseSearch(String html, String company, String term) {
        Document doc = FeedSupport.html(html, "https://jobs.jobvite.com/");
        Map<String, RawJob.Builder> out = new LinkedHashMap<>();
        for (Element row : doc.select("table.jv-job-list tr")) {
            Element a = row.selectFirst("td.jv-job-list-name a[href]");
            if (a == null) continue;
            String url = a.absUrl("href").replaceFirst("[?#].*$", "");
            if (!url.startsWith("https://jobs.jobvite.com/") || !url.contains("/job/") || out.containsKey(url)) continue;
            out.put(url, FeedSupport.job(SOURCE, company)
                    .title(FeedSupport.text(a))
                    .location(FeedSupport.text(row.selectFirst("td.jv-job-list-location")))
                    .url(url)
                    .term(term));
        }
        return new ArrayList<>(out.values());
    }

    record Detail(String description, String location) {}

    /** Description and the places line ("Engineering | Bangalore, India | Req.Num.: 30320") of a job page. */
    static Detail parseJobPage(String html) {
        Document doc = FeedSupport.html(html, "https://jobs.jobvite.com/");
        Element desc = doc.selectFirst(".jv-job-detail-description");
        Element meta = doc.selectFirst(".jv-job-detail-meta");
        String place = "";
        if (meta != null) {
            // "<category> | <place> | Req.Num.: n", with empty separator spans instead of the bars
            for (Element sep : meta.select(".jv-inline-separator")) sep.replaceWith(new org.jsoup.nodes.TextNode(" | "));
            String[] parts = meta.text().split("\\|");
            for (int i = parts.length - 1; i > 0 && place.isBlank(); i--) {
                if (parts[i].trim().startsWith("Req")) place = parts[i - 1].trim();
            }
            if (place.isBlank() && parts.length >= 2) place = parts[1].trim();
            if (place.startsWith("Req")) place = "";
        }
        return new Detail(desc == null ? "" : desc.html().trim(), place);
    }

    static List<RawJob> read(FeedContext cx, JsonNode p, List<String> terms) throws Exception {
        String slug = FeedSupport.token(Json.firstStr(p, "token", "slug"));
        FeedSupport.require(slug);
        // No server-side India filter: the search page's l=India returned nothing on a board with Pune jobs
        Map<String, RawJob.Builder> found = FeedSupport.searchEach(cx, terms, b -> b.build().url(), term -> parseSearch(
                Http.get("https://jobs.jobvite.com/" + slug + "/search?q=" + Http.enc(term), FeedSupport.ACCEPT_HTML), cx.company(), term));
        for (RawJob.Builder b : found.values()) {
            RawJob draft = b.build();
            boolean placeInPage = draft.location() == null || draft.location().isBlank() || draft.location().matches("\\d+ Locations?");
            // A "3 Locations" job whose page showed only foreign places earlier: those places, without the page again
            String foreign = cx.foreignPlace(draft.url());
            if (foreign != null && placeInPage) {
                b.location(foreign);
                continue;
            }
            // No India filter on the server: a foreign place in the list is not worth a page
            if (!cx.wantDetail(draft.url(), draft.title(), draft.location())) continue;
            try {
                Detail d = parseJobPage(Http.get(draft.url(), FeedSupport.ACCEPT_HTML));
                b.description(d.description());
                // "3 Locations" in the list: the job page names them
                if (!d.location().isBlank() && placeInPage) {
                    b.location(d.location());
                    cx.pageRead(draft.url(), d.location());
                }
            } catch (Http.HttpStatusException ex) {
                if (ex.status() == 429) cx.stopDetails();
            } catch (Exception ex) {
                // one broken job page must not lose the other postings
            }
            cx.pause();
        }
        return found.values().stream().map(RawJob.Builder::build).toList();
    }
}
