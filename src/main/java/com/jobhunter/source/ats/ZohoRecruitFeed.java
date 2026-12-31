package com.jobhunter.source.ats;

import java.util.ArrayList;
import java.util.List;

import org.jsoup.nodes.Element;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;
import com.jobhunter.util.Text;

import tools.jackson.databind.JsonNode;

/**
 * Zoho Recruit career sites ({sub}.zohorecruit.com/jobs/Careers or the employer's own domain, e.g. careers.zohocorp.com).
 * The careers page itself carries every open job as JSON in a hidden input (id="jobs"); robots.txt allows /jobs/*.
 * That list cuts descriptions short, so a few promising jobs get their own page read for the whole text.
 * <p>
 * Params: {@code host} ("acme.zohorecruit.com" or the employer's own careers host; a bare "acme" or "token" means
 * acme.zohorecruit.com) and optional {@code portal} ("Careers" when missing).
 */
final class ZohoRecruitFeed {

    static final String SOURCE = "zohorecruit";

    private ZohoRecruitFeed() {}

    /** The open jobs embedded in a careers page (empty when the page has none). */
    static List<JsonNode> jobsFromPage(String html) {
        Element in = FeedSupport.html(html, "").selectFirst("input#jobs");
        if (in == null) return List.of();
        String json = in.attr("value");        // jsoup already turned &#34; back into quotes
        if (!json.trim().startsWith("[")) return List.of();
        return Json.list(Json.parse(json));
    }

    /** "https://careers.zohocorp.com/jobs/Careers/193779000024445975/Technical-Support-Engineers" */
    static String jobUrl(String base, JsonNode j) {
        return base + "/" + Json.str(j, "id") + "/" + FeedSupport.slug(title(j));
    }

    private static String title(JsonNode j) {
        return Json.firstStr(j, "Posting_Title", "Job_Opening_Name");
    }

    static RawJob.Builder toJob(JsonNode j, String base, String company) {
        String exp = Json.str(j, "Work_Experience");
        return FeedSupport.job(SOURCE, company)
                .title(title(j))
                .location(FeedSupport.join(", ", Json.str(j, "City"), Json.str(j, "State"), Json.firstStr(j, "Country", "Country1")))
                .url(jobUrl(base, j))
                .description(Json.str(j, "Job_Description") + (exp.isBlank() ? "" : " Experience: " + exp + "."))
                .posted(FeedSupport.date(Json.str(j, "Date_Opened")))
                .remote(Json.bool(j, "Remote_Job"));
    }

    /**
     * The whole job record on a job page: the page script holds it as JSON.parse('[{...}]') with JavaScript escapes.
     * Returns a missing node when the page has no such record.
     */
    static JsonNode recordFromJobPage(String html) {
        String h = html == null ? "" : html;
        int from = 0;
        while (true) {
            int i = h.indexOf("JSON.parse('", from);
            if (i < 0) return Json.parse("");
            int start = i + "JSON.parse('".length();
            int end = start;
            while (end < h.length() && h.charAt(end) != '\'') end += h.charAt(end) == '\\' ? 2 : 1;
            from = end;
            if (end >= h.length()) return Json.parse("");
            String literal = h.substring(start, end);
            if (!literal.contains("Job_Description")) continue;
            try {
                JsonNode n = Json.parse(FeedSupport.jsUnescape(literal));
                return n.isArray() ? n.path(0) : n;
            } catch (RuntimeException e) {
                // not the record after all: keep looking
            }
        }
    }

    static List<RawJob> read(FeedContext cx, JsonNode p) throws Exception {
        String raw = Json.firstStr(p, "host", "token");        // "zenatta", "zenatta.zohorecruit.com" or a custom domain
        String host = FeedSupport.host(raw.contains(".") ? raw : raw + ".zohorecruit.com");
        String portal = FeedSupport.token(Json.str(p, "portal"));
        FeedSupport.require(host);
        String base = "https://" + host + "/jobs/" + (portal.isBlank() ? "Careers" : portal);
        String page = Http.get(base, FeedSupport.ACCEPT_HTML);
        // A board that was removed still answers 200, with a "does not exist" page and no job list
        if (FeedSupport.html(page, base).selectFirst("input#jobs") == null) {
            throw new IllegalStateException("No Zoho Recruit job list at " + Http.shorten(base));
        }
        List<JsonNode> jobs = jobsFromPage(page);
        List<RawJob> out = new ArrayList<>();
        for (JsonNode j : jobs) {
            if (title(j).isBlank() || Json.str(j, "id").isBlank()) continue;
            if (j.path("Publish").isBoolean() && !Json.bool(j, "Publish")) continue;
            RawJob.Builder b = toJob(j, base, cx.company());
            RawJob draft = b.build();
            if (cx.wantDetail(draft.url(), draft.title(), draft.location())) {
                cx.pause();
                try {
                    JsonNode full = recordFromJobPage(Http.get(draft.url(), FeedSupport.ACCEPT_HTML));
                    if (!Text.blank(Json.str(full, "Job_Description"))) b = toJob(merge(j, full), base, cx.company());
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

    /** The job page's record, with the list's values for anything the page leaves out. */
    private static JsonNode merge(JsonNode list, JsonNode page) {
        tools.jackson.databind.node.ObjectNode m = list.isObject()
                ? ((tools.jackson.databind.node.ObjectNode) list).deepCopy() : Json.MAPPER.createObjectNode();
        if (page.isObject()) {
            for (var e : page.properties()) {
                if (!e.getValue().isNull() && !Json.str(e.getValue()).isBlank()) m.set(e.getKey(), e.getValue());
            }
        }
        return m;
    }
}
