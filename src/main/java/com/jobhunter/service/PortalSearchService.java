package com.jobhunter.service;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Service;

import com.jobhunter.util.Http;

/**
 * One-click searches on portals that do not allow automated reading (LinkedIn, Naukri, Indeed, ...).
 * The app only builds the links; you open them yourself in your browser.
 */
@Service
public class PortalSearchService {

    public record Link(String portal, String term, String url) {}

    private final ProfileService profile;

    public PortalSearchService(ProfileService profile) {
        this.profile = profile;
    }

    public List<Link> links() {
        List<Link> out = new ArrayList<>();
        // the viewer's own words, not the shared words the scheduled refresh uses
        for (String term : profile.currentUserSearchTerms()) {
            String q = Http.enc(term);
            String dash = term.trim().toLowerCase().replaceAll("[^a-z0-9]+", "-");
            out.add(new Link("LinkedIn (last 24 h, entry + associate)", term,
                    "https://www.linkedin.com/jobs/search/?keywords=" + q + "&location=India&f_TPR=r86400&f_E=2%2C3&sortBy=DD"));
            out.add(new Link("Naukri (last 3 days, 2 yrs)", term,
                    "https://www.naukri.com/" + dash + "-jobs?experience=2&jobAge=3"));
            out.add(new Link("Indeed India (last 3 days)", term,
                    "https://in.indeed.com/jobs?q=" + q + "&l=India&fromage=3&sort=date"));
            out.add(new Link("Foundit", term, "https://www.foundit.in/srp/results?query=" + q + "&locations=India"));
            out.add(new Link("Instahyre", term, "https://www.instahyre.com/search-jobs/?q=" + q));
            out.add(new Link("Wellfound (startups)", term, "https://wellfound.com/jobs?query=" + q + "&location=India"));
            out.add(new Link("Cutshort", term, "https://cutshort.io/jobs?q=" + q));
            out.add(new Link("Glassdoor India", term,
                    "https://www.glassdoor.co.in/Job/jobs.htm?sc.keyword=" + q + "&locT=N&locId=115&fromAge=3"));
            out.add(new Link("Hirist (tech)", term, "https://www.hirist.tech/search/" + dash + ".html"));
            out.add(new Link("Remote Rocketship (open to India)", term, "https://www.remoterocketship.com/country/india/jobs/" + dash + "/"));
            out.add(new Link("Built In (Bengaluru)", term, "https://builtin.com/jobs/as/india/bangalore/dev-engineering/search/" + dash));
            out.add(new Link("Levels.fyi jobs (with pay)", term, "https://www.levels.fyi/jobs?searchText=" + q + "&location=India"));
            out.add(new Link("Hiring Cafe", term, "https://hiringcafe.com/?searchState=" + Http.enc("{\"searchQuery\":\"" + term.replace("\"", "") + "\"}")));
        }
        return out;
    }
}
