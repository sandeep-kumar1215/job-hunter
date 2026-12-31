package com.jobhunter.source.ats;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;
import com.jobhunter.util.Text;

import tools.jackson.databind.JsonNode;

/**
 * Avature career portals ({tenant}.avature.net or the employer's domain, e.g. jobs.lenovo.com): the RSS feed the
 * portal's own search page advertises, /{locale}/{portal}/SearchJobs/feed/?search={word}. The feed has titles,
 * links and dates but no place, so promising jobs get their JobDetail page read for place and description.
 * robots.txt on these portals allows the portal paths and blocks only "qtvc=" links (checked on jobs.lenovo.com and
 * jobs.siemens.com). The feed always gives the first 20 matches, oldest first (jobOffset is ignored), so narrow
 * search words find more than broad ones.
 * <p>
 * Params: {@code host} (e.g. "jobs.siemens.com"), {@code portal} (the path part before /SearchJobs, e.g.
 * "externaljobs"; "token" is read as a fallback) and optional {@code locale} ("en_US" when missing).
 */
final class AvatureFeed {

    static final String SOURCE = "avature";
    private static final int PER_FEED = 20;

    private AvatureFeed() {}

    record Portal(String host, String locale, String portal) {
        String feed(String term) {
            return "https://" + host + "/" + locale + "/" + portal + "/SearchJobs/feed/?search=" + Http.enc(term)
                    + "&jobRecordsPerPage=" + PER_FEED;
        }
    }

    static Portal portal(JsonNode p) {
        String locale = Json.str(p, "locale");
        return new Portal(FeedSupport.host(Json.str(p, "host")), locale.matches("[a-z]{2}_[A-Z]{2}") ? locale : "en_US",
                FeedSupport.token(Json.firstStr(p, "portal", "token")));
    }

    /**
     * Feed items as jobs. Only links on the portal's own host (or its avature.net host) are kept, because promising
     * ones get their page read: a feed cannot send the app anywhere else. The query is dropped: a JobDetail link names
     * the job by its path, and robots.txt on these portals forbids the "qtvc=" tracking links.
     */
    static List<RawJob.Builder> parseFeed(String xml, String host, String company, String term) {
        List<RawJob.Builder> out = new ArrayList<>();
        for (Element item : FeedSupport.xml(xml).select("item")) {
            String link = FeedSupport.childText(item, "link").replaceFirst("[?#].*$", "");
            String title = FeedSupport.childText(item, "title");
            if (!link.startsWith("https://") || title.isBlank() || !onPortal(link, host)) continue;
            out.add(FeedSupport.job(SOURCE, company)
                    .title(title)
                    .url(link)
                    .description(FeedSupport.childText(item, "description"))
                    .posted(FeedSupport.date(FeedSupport.childText(item, "pubDate")))
                    .term(term));
        }
        return out;
    }

    private static boolean onPortal(String link, String host) {
        String h = FeedSupport.host(link);
        return !h.isEmpty() && (h.equals(host) || h.endsWith(".avature.net"));
    }

    record Detail(String location, String description, String date) {}

    /**
     * A JobDetail page: labelled fields ("City:", "Country/Region:", "Date:") and unlabelled blocks of text; the place
     * is built from the labelled place fields and the description from the long text blocks.
     */
    static Detail parseJobPage(String html) {
        Document doc = FeedSupport.html(html, "");
        String city = "", region = "", country = "", location = "", date = "";
        StringBuilder desc = new StringBuilder();
        for (Element f : doc.select(".article__content__view__field")) {
            String label = FeedSupport.text(f.selectFirst(".article__content__view__field__label")).toLowerCase(Locale.ROOT)
                    .replace(":", "").trim();
            Element value = f.selectFirst(".article__content__view__field__value");
            String v = FeedSupport.text(value);
            if (v.isBlank()) continue;
            if (label.isBlank()) {
                if (v.length() > 200) desc.append(value.html()).append('\n');
            } else if (label.equals("city")) {
                city = v;
            } else if (label.contains("country")) {
                country = v;
            } else if (label.equals("state") || label.equals("region") || label.contains("province")) {
                region = v;
            } else if (label.contains("location") && location.isBlank()) {
                location = v;
            } else if (label.equals("date") || label.contains("posted")) {
                date = v;
            }
        }
        String place = FeedSupport.join(", ", city, region, country);
        return new Detail(place.isBlank() ? location : place, desc.toString().trim(), date);
    }

    static List<RawJob> read(FeedContext cx, JsonNode p, List<String> terms) throws Exception {
        Portal portal = portal(p);
        FeedSupport.require(portal.host(), portal.portal());
        Map<String, RawJob.Builder> found = FeedSupport.searchEach(cx, terms, b -> b.build().url(),
                term -> parseFeed(Http.get(portal.feed(term), FeedSupport.ACCEPT_XML), portal.host(), cx.company(), term));
        List<RawJob> out = new ArrayList<>();
        boolean slowDown = false;
        for (Pick pick : plan(found.values(), cx)) {
            RawJob.Builder b = pick.job();
            RawJob draft = b.build();
            if (!pick.readPage()) {
                out.add(draft);
                continue;
            }
            if (slowDown) continue;            // the site asked us to slow down: these come with a later refresh
            try {
                Detail d = parseJobPage(Http.get(draft.url(), FeedSupport.ACCEPT_HTML));
                withPage(b, d);
                cx.pageRead(draft.url(), d.location());     // a foreign place: not read again on the next refresh
                out.add(b.build());
            } catch (Http.HttpStatusException ex) {
                slowDown = ex.status() == 429; // a closed (404) or refused page: nothing to store
            } catch (Exception ex) {
                // slow or broken: tried again next refresh, the other jobs still count
            } finally {
                cx.pause();
            }
        }
        return out;
    }

    /**
     * What a JobDetail page adds: place, description and its own date. The page's date ("Date:", "Posted since:") is
     * the one applicants see and wins over the feed's pubDate, which can be years older (jobs.siemens.com: the feed
     * says "03 Feb 2021" for a job whose page says "Posted since 15-Oct-2026").
     */
    static RawJob.Builder withPage(RawJob.Builder b, Detail d) {
        if (!d.location().isBlank()) b.location(d.location());
        if (!d.description().isBlank()) b.description(d.description());
        java.time.Instant pageDate = Text.blank(d.date()) ? null : FeedSupport.date(d.date());
        if (pageDate != null) b.posted(pageDate);
        return b;
    }

    /** One feed job to return: read its page first, or return it as the feed has it. */
    record Pick(RawJob.Builder job, boolean readPage) {}

    /**
     * Which feed jobs to return, and whose page to read. The feed names no place, and a stored job's page is not read
     * again, so a new promising job is only returned with its page read: one over this read's page budget is left
     * out and comes complete with a later refresh, instead of being stored for good without a place (which would
     * also slip past the India rule as an unknown place). Stored jobs and non-developer titles need no page. A job
     * whose page showed a place outside your rules in an earlier refresh comes with that place, without its page:
     * otherwise the same foreign jobs at the top of the feed would take the page budget on every refresh.
     */
    static List<Pick> plan(java.util.Collection<RawJob.Builder> found, FeedContext cx) {
        List<Pick> out = new ArrayList<>();
        for (RawJob.Builder b : found) {
            RawJob draft = b.build();
            String foreign = cx.foreignPlace(draft.url());
            if (cx.known(draft.url()) || !cx.relevantTitle(draft.title())) {
                out.add(new Pick(b, false));
            } else if (foreign != null) {
                out.add(new Pick(b.location(foreign), false));
            } else if (cx.wantDetail(draft.url(), draft.title())) {
                out.add(new Pick(b, true));
            }
        }
        return out;
    }
}
