package com.jobhunter.service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;

import com.jobhunter.model.Company;
import com.jobhunter.model.DiscoveryStatus;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.source.RawJob;
import com.jobhunter.source.ats.AtsDetector;
import com.jobhunter.source.ats.AtsFeeds;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;
import com.jobhunter.util.RobotsTxt;
import com.jobhunter.util.Text;

/** "Add a company": paste its careers URL; the app finds its job system, tests the feed and starts reading it. */
@Service
public class CompanyOnboarding {

    public record Result(Company company, String atsType, boolean feedWorks, int jobsNow, String message) {}

    /** Company.discoveryNote holds at most this much. */
    private static final int MAX_DISCOVERY_NOTE = 300;

    /** Why a recognised job system is kept as a careers link only. */
    private static final java.util.Map<String, String> UNREADABLE = java.util.Map.of(
            "darwinbox", "which has no documented public job feed the app reads yet",
            "rippling", "whose job list answers the app with a Cloudflare bot check (which the app does not get around)",
            "icims", "whose job feed is for iCIMS partners only");

    /** Why a job system the app recognises but does not read stays a careers link (also for companies/CompanyDiscovery). */
    public static String unreadableReason(String type) {
        return UNREADABLE.getOrDefault(type, "which has no public feed the app can read");
    }

    private final CompanyRepository companies;
    private final AtsFeeds feeds;
    private final CompanyService companyService;

    public CompanyOnboarding(CompanyRepository companies, AtsFeeds feeds, CompanyService companyService) {
        this.companies = companies;
        this.feeds = feeds;
        this.companyService = companyService;
    }

    public Result add(String name, String careersUrl) {
        String url = careersUrl == null ? "" : careersUrl.trim();
        if (!url.matches("(?i)https?://[^\\s]+")) throw new IllegalArgumentException("Paste the full careers page address (https://...)");
        String n = Text.blank(name) ? hostName(url) : name.trim();

        // 1) the URL itself, 2) where it redirects, 3) the page: its platform (Phenom, Radancy, ...), links inside it,
        //    and systems that run on the employer's own domain (see AtsDetector.detectPage)
        Optional<AtsDetector.Detected> d = AtsDetector.detect(url);
        if (d.isEmpty()) {
            try {
                Http.Page p = Http.page(url);
                d = AtsDetector.detectPage(p.finalUrl(), p.body());
            } catch (Exception e) {
                // the page may block scripts; the company is still added as a link
            }
        }

        Company c = companies.findByName(n).orElseGet(Company::new);
        c.setName(Text.cut(n, 200));
        c.setCareersUrl(Text.cut(url, 1000));
        if (c.getLists() == null || c.getLists().isBlank()) c.setLists("added");
        c.setEnabled(true);
        String type = d.map(AtsDetector.Detected::type).orElse("none");
        c.setAtsType(type);
        c.setAtsParams(d.map(x -> Json.write(x.params())).orElse("{}"));

        boolean works = false;
        int count = 0;
        String message;
        // Endpoints that are not a documented public API are read only where the host's robots.txt allows them
        RobotsTxt.Verdict robots = AtsFeeds.supports(type) ? AtsFeeds.robotsCheck(c) : RobotsTxt.Verdict.ALLOWED;
        if (!robots.allowed()) {
            // kept with its job system: it stays a link while robots.txt disallows the feed (checked again on refreshes)
            message = "Detected " + type + ", but the robots.txt of " + robots.host() + " disallows " + robots.path()
                    + ", the address its job feed is read from, so the app does not read it. Saved as a careers link only.";
        } else if (AtsFeeds.supports(type)) {
            try {
                List<RawJob> jobs = feeds.fetch(c, u -> true); // "known" = true: no detail pages during the test
                works = true;
                count = jobs.size();
                message = "Found its " + type + " job feed with " + count + " open job(s). It will be read on every refresh."
                        + (robots.note() == null ? "" : " Note: the " + robots.note() + ".");
            } catch (Exception e) {
                message = "Detected " + type + ", but the feed did not answer (" + Text.cut(e.getMessage(), 120) + "). Saved; it will be retried.";
            }
        } else if (d.isPresent()) {
            message = "Detected " + type + ", " + unreadableReason(type) + ". Saved as a careers link.";
        } else {
            message = "No known job system found on that page. Saved as a careers link (one click from the Companies tab).";
        }
        c.setLastFetched(Instant.now());
        c.setLastCount(works ? count : null);
        // the same text a refresh would store for a disallowed feed, or for one whose robots.txt could not be checked
        c.setLastError(works ? robots.note() : !robots.allowed() ? robots.message() : message);
        // The page was looked at just now, so the company discovery does not ask for it again for 30 days
        c.setDiscoveryStatus(AtsFeeds.supports(type) ? DiscoveryStatus.DETECTED : DiscoveryStatus.LINK_ONLY);
        c.setDiscoveryNote(Text.cut(message, MAX_DISCOVERY_NOTE));
        c.setDiscoveryCheckedAt(Instant.now());
        Company saved = companies.save(c);
        companyService.reindex();
        return new Result(saved, type, works, count, message);
    }

    private static String hostName(String url) {
        String h = url.replaceFirst("(?i)https?://", "").replaceFirst("/.*", "").replaceFirst("^(www|careers|jobs)\\.", "");
        int dot = h.indexOf('.');
        String base = dot > 0 ? h.substring(0, dot) : h;
        return base.isEmpty() ? url : Character.toUpperCase(base.charAt(0)) + base.substring(1);
    }
}
