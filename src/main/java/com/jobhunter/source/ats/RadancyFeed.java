package com.jobhunter.source.ats;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;
import com.jobhunter.util.Text;

import tools.jackson.databind.JsonNode;

/**
 * Radancy (TalentBrew) career sites, e.g. careers.unitedhealthgroup.com (Optum) and jobs.intuit.com. Their robots.txt
 * blocks the search pages (/search-jobs/) but allows the sitemap and the job pages, so the app reads the sitemap,
 * where every job is a link /job/{city}/{title}/{org}/{id}, keeps the ones whose city passes your place rules, and
 * reads the JobPosting data of a few new promising ones. Everything else comes from the link itself.
 * <p>
 * Params: {@code host} (the careers host, e.g. "jobs.intuit.com"; "token" is read as a fallback).
 */
final class RadancyFeed {

    static final String SOURCE = "radancy";

    private static final Pattern LOC = Pattern.compile("<loc>\\s*(https://[^<\\s]+)\\s*</loc>");
    private static final Pattern SITEMAP = Pattern.compile("<sitemap>\\s*<loc>\\s*(https://[^<\\s]+)\\s*</loc>");
    /** /job/{city}/{title}/{org}/{id}, on some sites after a language segment: careers.amgen.com/en/job/hyderabad/... */
    private static final Pattern JOB = Pattern.compile(
            "^https://([^/]+)/(?:[A-Za-z]{2}(?:[-_][A-Za-z]{2})?/)?job/([^/?#]+)/([^/?#]+)/(\\d+)/(\\d+)/?$");
    private static final int MAX_CHILD_SITEMAPS = 3;

    private RadancyFeed() {}

    /** One job link of the sitemap. */
    record Entry(String url, String city, String titleSlug, long id) {
        String cityName() {
            return FeedSupport.unslug(city);
        }

        String title() {
            return FeedSupport.unslug(titleSlug);
        }
    }

    /** Job links on this host, newest first (the ids grow over time). */
    static List<Entry> parseSitemap(String xml, String host) {
        Map<String, Entry> out = new LinkedHashMap<>();
        Matcher m = LOC.matcher(xml == null ? "" : xml);
        while (m.find()) {
            String url = m.group(1).replace("&amp;", "&");
            Matcher j = JOB.matcher(url);
            if (!j.matches() || !j.group(1).equalsIgnoreCase(host)) continue;
            try {
                out.putIfAbsent(url, new Entry(url, j.group(2), j.group(3), Long.parseLong(j.group(5))));
            } catch (NumberFormatException e) {
                // an id too long for a number is not a job link we know
            }
        }
        List<Entry> list = new ArrayList<>(out.values());
        list.sort(Comparator.comparingLong(Entry::id).reversed());
        return list;
    }

    /** A sitemap index instead of a list: its child sitemaps on the same host. */
    static List<String> childSitemaps(String xml, String host) {
        List<String> out = new ArrayList<>();
        Matcher m = SITEMAP.matcher(xml == null ? "" : xml);
        while (m.find()) {
            String url = m.group(1).replace("&amp;", "&");
            if (FeedSupport.host(url).equals(host)) out.add(url);
        }
        return out;
    }

    /** What the link alone says: the title from its words and the city (with India added for Indian cities). */
    static RawJob.Builder fromLink(Entry e, String company, boolean india) {
        return FeedSupport.job(SOURCE, company)
                .title(e.title())
                .location(india ? FeedSupport.join(", ", e.cityName(), "India") : e.cityName())
                .url(e.url());
    }

    static RawJob.Builder fromPage(Entry e, String company, boolean india, JobPostingLd.Posting d) {
        RawJob.Builder b = fromLink(e, company, india);
        if (!Text.blank(d.title())) b.title(d.title());
        if (!Text.blank(d.location())) b.location(d.location());
        return b.description(d.description()).posted(d.posted()).remote(d.remote());
    }

    static List<RawJob> read(FeedContext cx, JsonNode p) throws Exception {
        String host = FeedSupport.host(Json.firstStr(p, "host", "token"));
        FeedSupport.require(host);
        String xml = Http.get("https://" + host + "/sitemap.xml", FeedSupport.ACCEPT_XML);
        List<Entry> entries = new ArrayList<>(parseSitemap(xml, host));
        if (entries.isEmpty()) {
            for (String child : childSitemaps(xml, host).stream().limit(MAX_CHILD_SITEMAPS).toList()) {
                cx.pause();
                try {
                    entries.addAll(parseSitemap(Http.get(child, FeedSupport.ACCEPT_XML), host));
                } catch (java.io.IOException e) {
                    if (entries.isEmpty()) throw e;   // nothing read yet: this company's error
                    break;                            // keep the jobs of the child sitemaps read so far
                }
            }
            entries.sort(Comparator.comparingLong(Entry::id).reversed());
        }
        List<RawJob> out = new ArrayList<>();
        boolean slowDown = false;
        for (Pick pick : plan(entries, cx)) {
            Entry e = pick.entry();
            if (!pick.readPage()) {
                out.add(fromLink(e, cx.company(), pick.india()).build());
                continue;
            }
            if (slowDown) continue;            // the site asked us to slow down: these come with a later refresh
            Optional<JobPostingLd.Posting> d;
            try {
                d = JobPostingLd.read(Http.get(e.url(), FeedSupport.ACCEPT_HTML));
            } catch (Http.HttpStatusException ex) {
                slowDown = ex.status() == 429;
                continue;                      // a closed (404) or refused page: nothing to store
            } catch (Exception ex) {
                continue;                      // slow or broken: tried again next refresh, the other jobs still count
            } finally {
                cx.pause();
            }
            d.ifPresent(posting -> cx.pageRead(e.url(), posting.location()));  // a foreign place: not read again
            out.add((d.isPresent() ? fromPage(e, cx.company(), pick.india(), d.get()) : fromLink(e, cx.company(), pick.india())).build());
        }
        return out;
    }

    /** One sitemap job to return: read its page, or use what the link says. */
    record Pick(Entry entry, boolean india, boolean readPage) {}

    /**
     * Which sitemap jobs to return, and whose page to read. The city in the link is all that is known before reading
     * a page, so it is tested against your place rules first ("indianapolis" is not India). Stored jobs and
     * non-developer titles need no page: the link alone keeps a stored job fresh. A new promising job over this
     * read's page budget is left out, so it comes complete with a later refresh instead of half-filled now. A job
     * whose page showed a place outside your rules in an earlier refresh is left out as well (it is never stored, and
     * FeedContext.wantDetail does not read such a page again).
     */
    static List<Pick> plan(List<Entry> entries, FeedContext cx) {
        List<Pick> out = new ArrayList<>();
        for (Entry e : entries) {
            String city = e.cityName();
            if (!cx.placeOk(city)) continue;
            boolean india = cx.isIndia(city);
            if (cx.known(e.url()) || !cx.relevantTitle(e.title())) {
                out.add(new Pick(e, india, false));
            } else if (cx.wantDetail(e.url(), e.title())) {
                out.add(new Pick(e, india, true));
            }
        }
        return out;
    }
}
