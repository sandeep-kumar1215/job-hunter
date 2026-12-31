package com.jobhunter.source.ats;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;

import com.jobhunter.service.MatchService;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Text;

/**
 * One company's read, as the readers in this package see it: the company name, which job links are already stored,
 * your title / place rules, a small budget of detail pages and the polite pause between requests.
 */
final class FeedContext {

    private final String company;
    private final Predicate<String> known;
    private final MatchService matcher;
    private final long pauseMs;
    private int detailsLeft;

    FeedContext(String company, Predicate<String> known, MatchService matcher, long pauseMs, int maxDetails) {
        this.company = company;
        this.known = known == null ? u -> false : known;
        this.matcher = matcher;
        this.pauseMs = pauseMs;
        this.detailsLeft = maxDetails;
    }

    String company() {
        return company;
    }

    RawJob.Builder job(String source) {
        return FeedSupport.job(source, company);
    }

    void pause() {
        Http.pause(pauseMs);
    }

    boolean known(String url) {
        return known.test(url);
    }

    boolean relevantTitle(String title) {
        return matcher != null && matcher.titleLooksRelevant(title);
    }

    /** In India, unknown, or remote-from-anywhere (when you allow remote): the same rule the matcher stores by. */
    boolean placeOk(String location) {
        return matcher == null || matcher.locationOk(location, false);
    }

    boolean isIndia(String location) {
        return matcher != null && matcher.isIndia(location);
    }

    /**
     * True, and one detail page used up, for a posting that is not stored yet and whose title looks like a developer
     * role. Detail pages are the expensive part of a read, so every reader asks here first. A page that already showed
     * a place outside your rules is not read again (see {@link #pageRead}).
     */
    boolean wantDetail(String url, String title) {
        if (detailsLeft <= 0 || known(url) || !relevantTitle(title) || foreignPlace(url) != null) return false;
        detailsLeft--;
        return true;
    }

    /**
     * As {@link #wantDetail(String, String)}, for a list that names the place already: a place outside your rules is
     * not worth a page (the job is dropped when it is stored anyway, so it would take the page budget on every refresh).
     */
    boolean wantDetail(String url, String title, String listPlace) {
        return placeOk(listPlace) && wantDetail(url, title);
    }

    // ---------------------------------------------------------------- job pages that showed a foreign place

    /**
     * Job pages read in this run of the app whose place was outside your rules, with that place. Such a job is never
     * stored, so it is never "known": without this memory a reader would spend its page budget on the same foreign
     * jobs on every refresh and never reach the ones further down its list. Bounded; the oldest entries go first.
     */
    private static final int FOREIGN_MAX = 5000;
    private static final Map<String, String> FOREIGN = Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > FOREIGN_MAX;
        }
    });

    /** The place a job page showed earlier when it was outside your rules; null otherwise. */
    String foreignPlace(String url) {
        return url == null ? null : FOREIGN.get(url);
    }

    /** After reading a job page: remembers its place when it is outside your rules (forgets it otherwise). */
    void pageRead(String url, String place) {
        if (url == null) return;
        if (matcher != null && !Text.blank(place) && !placeOk(place)) FOREIGN.put(url, place.trim());
        else FOREIGN.remove(url);
    }

    /** No more detail pages in this read (the site asked us to slow down). */
    void stopDetails() {
        detailsLeft = 0;
    }

    boolean detailsLeft() {
        return detailsLeft > 0;
    }
}
