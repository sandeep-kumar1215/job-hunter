package com.jobhunter.companies;

import java.time.Instant;
import java.util.List;

import com.jobhunter.model.Company;
import com.jobhunter.source.ats.AtsFeeds;
import com.jobhunter.util.Text;

/**
 * How many companies the app really reads, for Admin → Companies and the admin's Overview, e.g. "Companies: 1240 total
 * · 310 with a job reader · 520 link only · 380 waiting". Every company is in exactly one group, so the groups add up
 * to the total:
 * <ul>
 * <li>withReader: switched on, with a job system the app reads: every refresh reads its jobs;</li>
 * <li>waiting: switched on, no reader yet, and the discovery will look at its careers page (CompanyDiscovery.isDue);</li>
 * <li>linkOnly: switched on and checked, but no job system the app reads: its careers page is a link;</li>
 * <li>withoutCareersPage: switched on, no reader and no careers page: nothing to look at;</li>
 * <li>switchedOff: the Read switch is off (or an import stopped reading it).</li>
 * </ul>
 *
 * @param summary the line both pages show
 */
public record CompanyCoverage(int total, int withReader, int linkOnly, int waiting, int withoutCareersPage,
                              int switchedOff, String summary) {

    /** Counts the companies; now decides which ones are due for the discovery. */
    public static CompanyCoverage of(List<Company> companies, Instant now) {
        int withReader = 0, linkOnly = 0, waiting = 0, withoutPage = 0, off = 0;
        for (Company c : companies) {
            if (!c.isEnabled()) {
                off++;
            } else if (AtsFeeds.supports(c.getAtsType())) {
                withReader++;
            } else if (Text.blank(c.getCareersUrl())) {
                withoutPage++;
            } else if (CompanyDiscovery.isDue(c, now)) {
                waiting++;
            } else {
                linkOnly++;
            }
        }
        return new CompanyCoverage(companies.size(), withReader, linkOnly, waiting, withoutPage, off,
                summary(companies.size(), withReader, linkOnly, waiting, withoutPage, off));
    }

    /** "Companies: 372 total · 160 with a job reader · 80 link only · 120 waiting · 12 without a careers page". */
    static String summary(int total, int withReader, int linkOnly, int waiting, int withoutPage, int off) {
        StringBuilder line = new StringBuilder("Companies: ").append(total).append(" total · ")
                .append(withReader).append(" with a job reader · ")
                .append(linkOnly).append(" link only · ")
                .append(waiting).append(" waiting");
        if (withoutPage > 0) line.append(" · ").append(withoutPage).append(" without a careers page");
        if (off > 0) line.append(" · ").append(off).append(" switched off");
        return line.toString();
    }
}
