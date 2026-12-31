package com.jobhunter.service;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.contacts.ContactCapture;
import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.source.RawJob;
import com.jobhunter.source.ats.AtsFeeds;
import com.jobhunter.userdata.JobMatchService;
import com.jobhunter.util.Text;

/**
 * Removes duplicates and saves the incoming jobs worth keeping in the shared catalogue, then scores the new
 * (or changed) ones for every user. Whether a job is stored at all does not depend on anybody's skills, only on its
 * place and kind (see worthStoring): every job in India, remote and open to India, or of unknown place; abroad, remote
 * jobs, jobs whose title has the platform's search words or the words of the search that found them (backlog, Find
 * jobs), and in the admin's regions (Europe, USA, ...) internships and entry-level jobs too (students are the main
 * users), so the database stays useful and small. A job that is stored
 * already is never refused (keepStoredAmong): a board that still lists it must not look as if it had dropped it.
 * Every stored job gets its kind (JobKind: region, years asked, internship / full-time / contract / part-time).
 */
@Service
public class IngestService {

    /**
     * @param matched      how many of the fetched jobs fit the admin's skills (shown on the Sources tab)
     * @param listedJobIds the stored jobs the answer named: the ones seen again and the new ones (ClosedJobService
     *                     closes a whole-board job that a complete read did not name)
     */
    public record Result(int fetched, int matched, int added, List<Job> addedJobs, Set<Long> listedJobIds) {}

    /** keepStoredAmong looks up at most this many links in one query. */
    private static final int LINKS_PER_QUERY = 500;
    /** Tracking parameters removed on every site. */
    private static final Set<String> ALWAYS_TRACKING = Set.of("fbclid", "gclid", "li_fat_id", "mc_cid", "mc_eid", "_hsenc", "_hsmi");
    /** Removed only on job portals that use them for tracking (elsewhere, e.g. ADP's cid, they identify the job). */
    private static final Set<String> PORTAL_TRACKING = Set.of(
            "trk", "trackingid", "refid", "ref", "src", "source", "lipi", "midtoken", "midsig", "eid", "otptoken",
            "ssid", "from", "alertid", "jobalert", "sid", "cid", "mid", "utm");
    /** A list view's stand-in for a place ("3 Locations", "Multiple locations", "Various"): not a real place. */
    private static final java.util.regex.Pattern NO_PLACE = java.util.regex.Pattern.compile(
            "(?i)\\s*(?:\\d{1,3}\\s+locations?|multiple(?:\\s+locations?)?|various(?:\\s+locations?)?|several\\s+locations?)\\s*");
    private static final java.util.regex.Pattern PORTAL_HOSTS = java.util.regex.Pattern.compile(
            "(?i)(^|\\.)(linkedin\\.com|indeed\\.[a-z.]+|naukri\\.com|glassdoor\\.[a-z.]+|foundit\\.in|instahyre\\.com|"
                    + "wellfound\\.com|cutshort\\.io|hirist\\.(tech|com)|iimjobs\\.com|shine\\.com|timesjobs\\.com)$");

    /** Links that point at one job, so the same link means the same job. */
    static boolean jobSpecificLink(String url) {
        String u = url.toLowerCase(Locale.ROOT);
        if (u.startsWith("mailto:")) return false;
        if (u.matches("https?://(forms\\.gle|docs\\.google\\.com/forms|chat\\.whatsapp\\.com|wa\\.me|bit\\.ly|t\\.me|telegram\\.me)/.*")) return false;
        String path = u.replaceFirst("^https?://[^/]+", "").replaceFirst("[?#].*$", "");
        return !(path.isEmpty() || path.equals("/") || path.matches("/(careers?|jobs?|join-us|work-with-us|opportunities)/?"));
    }

    private final JobRepository jobs;
    private final MatchService matcher;
    /** Saves the HR contacts named in pasted / bot posts (null when a test builds the service by hand). */
    private final ContactCapture contacts;
    /** Scores the stored jobs for every user (null when a test builds the service by hand). */
    private final JobMatchService jobMatches;
    /** The platform's search words, for jobs abroad (null when a test builds the service by hand: then none). */
    private final ProfileService profile;

    /** For tests: no contacts, no per-user scores, no search words. */
    public IngestService(JobRepository jobs, MatchService matcher) {
        this(jobs, matcher, null, null, null);
    }

    @Autowired
    public IngestService(JobRepository jobs, MatchService matcher, ContactCapture contacts, JobMatchService jobMatches,
                         ProfileService profile) {
        this.jobs = jobs;
        this.matcher = matcher;
        this.contacts = contacts;
        this.jobMatches = jobMatches;
        this.profile = profile;
    }

    /** The HR / recruiter contacts in a post you pasted or sent to your bot, for its (saved) job. Never throws. */
    private void captureContacts(Job job, RawJob r) {
        if (contacts == null || !("paste".equals(r.source()) || "telegram-bot".equals(r.source()))) return;
        try {
            contacts.capturePost(job, r.description(), r.source(), r.sourceDetail());
        } catch (RuntimeException e) {
            // a contact must never stop a job from being saved
        }
    }

    @Transactional
    public Result ingest(List<RawJob> raws) {
        int matched = 0;
        List<Job> added = new ArrayList<>();
        Set<Long> listed = new HashSet<>();
        // Stored jobs whose text changed: their scores are updated at the end (the new ones are scored too)
        Set<Job> changed = new LinkedHashSet<>();
        Long adminId = jobMatches == null ? null : jobMatches.adminId();
        List<String> searchWords = profile == null ? List.of() : profile.searchTerms();   // read once per batch
        Instant now = Instant.now();
        List<RawJob> leftOut = new ArrayList<>();
        for (RawJob r : raws) {
            if (r == null || Text.blank(r.title()) || Text.blank(r.url())) continue;
            if (!safeUrl(r.url())) continue;
            MatchService.Match m = matcher.evaluateFor(adminId, r);
            if (!worthStoring(r, m, searchWords)) {
                leftOut.add(r);
                continue;
            }
            if (m.keep()) matched++;
            String url = cleanUrl(r.url());
            Sighting seen = lookUp(r, url);
            if (seen.stored() != null) {
                if (updateSeenAgain(seen.stored(), r, url, now)) changed.add(seen.stored());
                listed.add(seen.stored().getId());
                captureContacts(seen.stored(), r);
                continue;
            }
            Job saved = jobs.save(newJob(r, m, seen.key(), url, now));
            added.add(saved);
            listed.add(saved.getId());
            captureContacts(saved, r);
        }
        changed.addAll(keepStoredAmong(leftOut, now, listed));
        if (jobMatches != null) {
            // A job added and seen again in the same batch is simply new
            added.forEach(changed::remove);
            jobMatches.scoreNewJobs(added);
            jobMatches.rescoreChangedJobs(new ArrayList<>(changed));
        }
        return new Result(raws.size(), matched, added.size(), added, listed);
    }

    /**
     * Which jobs the shared catalogue keeps, by their place (MatchService.Place):
     * <ul>
     *   <li>in India, remote and open to India or anyone, of unknown place, or added by hand: always, as before jobs
     *       abroad were kept (the Jobs page's India list);</li>
     *   <li>abroad (overseas): a remote job (a remote board's whole list, a company's remote posts), or a job whose
     *       title has every word of one of the platform's search words, e.g. "Java Developer" for "java developer";</li>
     *   <li>abroad, also a job found by a search somebody asked for (RawJob.searchTerm: the search backlog, Find jobs,
     *       Explore) whose title has every word of that search: "Senior Python Developer" in Berlin for a backlog search
     *       "python developer", although no platform search word names Python;</li>
     *   <li>in one of the admin's regions abroad (Regions: Europe, USA, Middle East, Japan, ...) also every internship
     *       and every entry-level job (at most 1 year asked, JobKind.forBeginners): students are the main users, and
     *       "Software Engineering Intern - Tokyo" names nobody's search words;</li>
     *   <li>in a region whose every job the admin keeps (Regions.keepsEveryJob: Middle East and Japan by default,
     *       where few jobs reach Job Hunter): every job, whatever its title ("Backend Engineer - Tokyo");</li>
     *   <li>any other job abroad is left out: it would only fill the database (a company in the US lists its sales and
     *       office jobs too).</li>
     * </ul>
     */
    static boolean worthStoring(RawJob r, MatchService.Match m, List<String> searchWords) {
        if (m.allowed()) return true;
        if (!Boolean.TRUE.equals(m.overseas())) return false;   // e.g. remote anywhere while application.yml says remote-ok: false
        if (m.remote() || titleHasSearchWords(r.title(), searchWords)) return true;
        if (Regions.keepsEveryJob(m.region())) return true;
        if (r.searchTerm() != null && titleHasSearchWords(r.title(), List.of(r.searchTerm()))) return true;
        return m.region() != null && JobKind.of(r, m).forBeginners();
    }

    /**
     * The jobs the rules left out that are stored already (the admin's regions or the search words changed since):
     * they are seen again like any other job, so a board that still lists them never closes them (ClosedJobService)
     * and they stay open. Found by their link, with one query for the whole batch. Returns the ones whose text changed.
     */
    private List<Job> keepStoredAmong(List<RawJob> leftOut, Instant now, Set<Long> listed) {
        Map<String, RawJob> byLink = new LinkedHashMap<>();
        for (RawJob r : leftOut) {
            String url = Text.cut(cleanUrl(r.url()), 2000);
            if (jobSpecificLink(url)) byLink.putIfAbsent(url, r);
        }
        List<Job> changed = new ArrayList<>();
        List<String> links = new ArrayList<>(byLink.keySet());
        for (int from = 0; from < links.size(); from += LINKS_PER_QUERY) {
            List<String> some = links.subList(from, Math.min(links.size(), from + LINKS_PER_QUERY));
            for (Job stored : jobs.findByUrlIn(some)) {
                RawJob r = byLink.get(stored.getUrl());
                if (r == null || !listed.add(stored.getId())) continue;
                if (updateSeenAgain(stored, r, cleanUrl(r.url()), now)) changed.add(stored);
                captureContacts(stored, r);
            }
        }
        return changed;
    }

    /** True when the title has every word of one of the search words, in any order ("Developer (Java)" for "java developer"). */
    static boolean titleHasSearchWords(String title, List<String> searchWords) {
        Set<String> titleWords = new HashSet<>(Arrays.asList(Text.norm(title).split(" ")));
        for (String term : searchWords) {
            String words = Text.norm(term);
            if (!words.isEmpty() && titleWords.containsAll(Arrays.asList(words.split(" ")))) return true;
        }
        return false;
    }

    /** The stored job an incoming one repeats (null if none), and the dedupe key it gets when it is new. */
    private record Sighting(Job stored, String key) {}

    private Sighting lookUp(RawJob r, String url) {
        String key = dedupeKey(r.company(), r.title(), r.location(), url);
        // 1) the very same posting link (only for links that point at one job)
        if (jobSpecificLink(url)) {
            Optional<Job> byLink = jobs.findFirstByUrl(Text.cut(url, 2000));
            if (byLink.isPresent()) return new Sighting(byLink.get(), key);
        }
        // 2) same company + title + place, unless both come from the same official source with different links:
        //    then they are two openings with the same title (e.g. two Amazon "SDE" postings) and stay apart
        Optional<Job> byKey = jobs.findByDedupeKey(key);
        if (byKey.isPresent() && trust(r.source()) >= 2 && r.source().equals(byKey.get().getSource())
                && !byKey.get().getUrl().equals(Text.cut(url, 2000))) {
            key = Text.cut(key + "|" + Integer.toHexString(url.hashCode()), 400);
            byKey = jobs.findByDedupeKey(key);
        }
        return new Sighting(byKey.orElse(null), key);
    }

    /**
     * A stored job seen again: its newest sighting, the fuller description, the more trustworthy link, and a real
     * new place from the same source. True when something the score reads has changed (then it is scored again).
     */
    private boolean updateSeenAgain(Job j, RawJob r, String url, Instant now) {
        j.setLastSeen(now);
        // Listed again: no longer "may be closed", and open again if it was closed. Only a source at least as
        // trustworthy as the job's own counts: a copy (an alert e-mail, a channel post) does not overrule the
        // company's own careers board, which may have closed the job while copies of it still go around
        if (trust(r.source()) >= trust(j.getSource())) j.listedAgain();
        if (!r.source().equals(j.getSource())) {
            String also = j.getAlsoSeenIn() == null ? "" : j.getAlsoSeenIn();
            if (!also.contains(r.source())) j.setAlsoSeenIn(Text.cut(also.isEmpty() ? r.source() : also + ", " + r.source(), 400));
        }
        if (j.getFoundBy() == null && r.searchTerm() != null) j.setFoundBy(Text.cut(r.searchTerm(), 100));
        boolean changed = false;
        String incoming = descriptionOf(r);
        String stored = j.getDescription() == null ? "" : j.getDescription();
        if (incoming.length() > stored.length() || gainsLines(stored, incoming)) {
            j.setDescription(Text.cut(incoming, 8000));
            changed = true;
        }
        // The company's own listing beats a copy from a paste, a channel or an alert e-mail
        if (trust(r.source()) > trust(j.getSource())) {
            // A job made from someone's application e-mail holds that e-mail's text: once the job is public, it goes
            if (ApplicationTracker.CREATED_SOURCE.equals(j.getSource())) j.setDescription(Text.cut(incoming, 8000));
            j.setUrl(Text.cut(url, 2000));
            j.setSource(r.source());
            j.setSourceDetail(Text.cut(r.sourceDetail(), 200));
            changed = true;
        }
        // A list view without a place ("", "3 Locations") keeps the stored one; a real new place from the same
        // source means the posting moved
        String place = Text.cut(Text.strip(r.location()), 300);
        if (r.source().equals(j.getSource()) && realPlace(place) && !place.equals(j.getLocation())) {
            j.setLocation(place);
            changed = true;
        }
        if (changed) {
            MatchService.Match m = matcher.evaluate(MatchService.asRawJob(j, true));   // the years asked may be in the new text
            j.setExpMin(m.expMin());
            j.setExpMax(m.expMax());
            j.setOverseas(m.overseas());       // the posting may have moved
            JobKind.of(j).applyTo(j);
        } else if (j.getJobType() == null) {
            JobKind.of(j).applyTo(j);          // stored before job kinds existed, and not reached by JobKindBackfill yet
        }
        return changed;
    }

    /**
     * A post that a person pasted or forwarded (manual: PasteService, the Telegram bot) is plain text: its lines stay
     * lines (Text.plainLines). The other sources send HTML or text: its paragraphs, list items and line breaks stay
     * lines too (Text.htmlLines), so the job page does not show one wall of text. Search and scoring read the words
     * the same either way (a line break separates words like a space).
     */
    private static String descriptionOf(RawJob r) {
        return r.manual() ? Text.plainLines(r.description()) : Text.htmlLines(r.description());
    }

    /**
     * True when the stored description is one line (stored before descriptions kept their lines) and the incoming one
     * has the same words in lines: the next refresh gives the job page its paragraphs back.
     */
    private static boolean gainsLines(String stored, String incoming) {
        return !stored.isEmpty() && stored.indexOf('\n') < 0 && incoming.indexOf('\n') >= 0
                && Text.norm(incoming).length() >= Text.norm(stored).length();
    }

    private static boolean realPlace(String location) {
        return !Text.blank(location) && !NO_PLACE.matcher(location).matches();
    }

    private static Job newJob(RawJob r, MatchService.Match m, String key, String url, Instant now) {
        Job j = new Job();
        j.setDedupeKey(key);
        j.setSource(r.source());
        j.setSourceDetail(Text.cut(r.sourceDetail(), 200));
        j.setTitle(Text.cut(Text.strip(r.title()), 300));
        j.setCompany(Text.cut(Text.strip(r.company()), 200));
        j.setLocation(Text.cut(Text.strip(r.location()), 300));
        j.setUrl(Text.cut(url, 2000));
        j.setDescription(Text.cut(descriptionOf(r), 8000));
        j.setSalaryText(Text.cut(r.salaryText(), 200));
        j.setPostedAt(r.postedAt());
        j.setFirstSeen(now);
        j.setLastSeen(now);
        j.setExpMin(m.expMin());
        j.setExpMax(m.expMax());
        j.setRemote(m.remote());
        j.setOverseas(m.overseas());
        j.setFoundBy(Text.cut(r.searchTerm(), 100));
        JobKind.of(j).applyTo(j);              // from the text as stored (plain, cut), the place and the years found
        return j;
    }

    /** Only web and e-mail links are stored, so a pasted or scraped "javascript:" link can never run. */
    static boolean safeUrl(String url) {
        String u = url.trim().toLowerCase(Locale.ROOT);
        return u.startsWith("https://") || u.startsWith("http://") || u.startsWith("mailto:");
    }

    /** Drops tracking parameters so the same job from two e-mails is recognised as one; keeps any #fragment. */
    static String cleanUrl(String url) {
        String u = url.trim();
        if (u.startsWith("mailto:")) return u;
        try {
            URI uri = URI.create(u);
            String q = uri.getRawQuery();
            if (q == null) return u;
            boolean portal = uri.getHost() != null && PORTAL_HOSTS.matcher(uri.getHost()).find();
            StringBuilder kept = new StringBuilder();
            for (String part : q.split("&")) {
                String name = part.contains("=") ? part.substring(0, part.indexOf('=')) : part;
                String n = name.toLowerCase(Locale.ROOT);
                if (n.startsWith("utm_") || ALWAYS_TRACKING.contains(n) || (portal && PORTAL_TRACKING.contains(n))) continue;
                if (kept.length() > 0) kept.append('&');
                kept.append(part);
            }
            String base = u.substring(0, u.indexOf('?'));
            String frag = uri.getRawFragment() == null ? "" : "#" + uri.getRawFragment();
            return (kept.length() == 0 ? base : base + "?" + kept) + frag;
        } catch (IllegalArgumentException e) {
            return u;
        }
    }

    /** Same company + title + first place = same job, whichever site listed it. */
    static String dedupeKey(String company, String title, String location, String url) {
        String c = companyKey(company);
        // No company (community posts): the link plus the title, so two posts sharing one generic link stay apart
        if (c.isBlank()) return Text.cut("url|" + url + "|" + Text.norm(title), 400);
        // The first real place words, filler removed: "India - Hyderabad" -> "hyderabad", "New Delhi, India" -> "new delhi",
        // "IN-KA-Bangalore" -> "ka bangalore"; so different cities never share a key
        String rest = Text.norm(location).replaceAll("\\b(india|in|ind|remote|hybrid|onsite|on site|office|wfh|work from home|"
                + "\\d+ locations?|multiple locations?)\\b", " ").trim().replaceAll("\\s+", " ");
        String[] words = rest.isEmpty() ? new String[0] : rest.split(" ");
        String place = words.length == 0 ? "" : words.length == 1 ? words[0] : words[0] + " " + words[1];
        return Text.cut(c + "|" + Text.norm(title) + "|" + place, 400);
    }

    /**
     * Job boards read through their public API: real, current postings, but copies of the companies' own listings.
     * (The companies' own job systems need no list here: they are AtsFeeds.SUPPORTED, the list the feed readers use.)
     */
    public static final Set<String> API_BOARDS = Set.of("adzuna", "jooble", "careerjet", "remotive", "remoteok",
            "himalayas", "jobicy", "4dayweek", "workingnomads", "arbeitnow", "remotejobs", "hn-hiring");

    /** How much a source's link can be trusted to be the real, current posting. */
    static int trust(String source) {
        if (source == null) return 0;
        if (AtsFeeds.supports(source)) return 3;     // the company's own job system: every system the feeds can read
        if (API_BOARDS.contains(source)) return 2;
        return 1;                                    // e-mail alerts, RSS, Telegram, paste, bot
    }

    /** Company name without legal suffixes, for matching "Visa Inc." with "Visa". */
    public static String companyKey(String company) {
        return Text.norm(company)
                .replaceAll("\\b(private|pvt|limited|ltd|inc|llc|llp|plc|corp|corporation|co|technologies|technology|"
                        + "solutions|services|software|systems|india|global|group|the)\\b", " ")
                .replaceAll("\\s+", " ").trim();
    }
}
