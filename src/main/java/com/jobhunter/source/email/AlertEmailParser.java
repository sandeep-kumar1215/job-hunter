package com.jobhunter.source.email;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeFilter;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Json;
import com.jobhunter.util.Text;

/**
 * Turns job-alert e-mails (LinkedIn, Naukri, Indeed, ... and career-site alerts) into jobs.
 *
 * <p>Only links that point at one job posting become jobs. Each is stored as the public job page without tracking or
 * sign-in parameters, so the same job from two alerts is one job and two different jobs never merge. Click-tracking
 * wrappers are decoded only from what the link itself carries: nothing is ever fetched, because opening a tracking
 * link records a click and some of them sign the user in.
 *
 * <p>Every regular expression here is anchored and uses bounded, non-nested repetition, and runs on one link's path
 * or one short line (never on the whole e-mail), so a hostile 1 MB e-mail cannot make it backtrack for long.
 */
public final class AlertEmailParser {

    private AlertEmailParser() {}

    /** Sender domain -> platform. Keys with a dot match that domain and its subdomains; plain words match a brand label. */
    static final Map<String, String> SENDERS = new LinkedHashMap<>();
    static {
        String[][] s = {
            {"linkedin.com", "linkedin"}, {"naukri.com", "naukri"}, {"naukrigulf.com", "naukri"},
            {"indeed.com", "indeed"}, {"indeedmail.com", "indeed"}, {"indeedemail.com", "indeed"}, {"instahyre.com", "instahyre"},
            {"foundit.in", "foundit"}, {"monsterindia.com", "foundit"}, {"glassdoor.com", "glassdoor"},
            {"glassdoor.co.in", "glassdoor"}, {"wellfound.com", "wellfound"}, {"angel.co", "wellfound"},
            {"cutshort.io", "cutshort"}, {"hirist.tech", "hirist"}, {"hirist.com", "hirist"}, {"iimjobs.com", "iimjobs"},
            {"shine.com", "shine"}, {"timesjobs.com", "timesjobs"}, {"apna.co", "apna"}, {"internshala.com", "internshala"},
            {"unstop.com", "unstop"}, {"freshersworld.com", "freshersworld"}, {"hackerearth.com", "hackerearth"},
            {"hackerrank.com", "hackerrank"}, {"uplers.com", "uplers"}, {"turing.com", "turing"}, {"hasjob.co", "hasjob"},
            {"workindia.in", "workindia"}, {"jobhai.com", "jobhai"}, {"simplyhired", "simplyhired"},
            {"ziprecruiter", "ziprecruiter"}, {"dice.com", "dice"}, {"weworkremotely", "weworkremotely"},
            {"remoteok", "remoteok"}, {"remotive", "remotive"}, {"himalayas.app", "himalayas"},
            {"otta.com", "welcometothejungle"}, {"welcometothejungle", "welcometothejungle"},
            {"remoterocketship", "remoterocketship"}, {"salesforceben", "salesforceben"},
            {"trailhead.salesforce.com", "trailhead"}, {"trailhead", "trailhead"},
            {"salesforce.com", "salesforce"}, {"masonfrank", "masonfrank"}, {"hiring.cafe", "hiringcafe"},
            {"workingnomads", "workingnomads"}, {"builtin.com", "builtin"}, {"sforcejobs", "sforcejobs"},
            {"4dayweek.io", "4dayweek"}, {"jobicy.com", "jobicy"}, {"nodesk.co", "nodesk"}, {"jobspresso.co", "jobspresso"},
            {"levels.fyi", "levelsfyi"}, {"arc.dev", "arc"}, {"hiringcafe.com", "hiringcafe"},
            // {tenant}@myworkday.com; SAP SuccessFactors job alerts come from {name}@mail.jobs.hr.cloud.sap.com (China: sapcloud.cn).
            // Career-site platforms let links on ANY host count as jobs, so they are matched by exact domain only: a brand
            // word would also match successfactors.xyz or phenompeople.xyz, which anyone can register.
            {"myworkday.com", "workday"}, {"myworkdayjobs.com", "workday"}, {"jobs.hr.cloud.sap.com", "successfactors"},
            {"jobs.hr.sapcloud.cn", "successfactors"}, {"successfactors.com", "successfactors"}, {"successfactors.eu", "successfactors"},
            {"phenompeople.com", "phenom"}, {"phenom.com", "phenom"}, {"eightfold.ai", "eightfold"}, {"google.com", "google"},
        };
        for (String[] p : s) SENDERS.put(p[0], p[1]);
    }

    /** Exact addresses known to send job listings (the platform itself still comes from the domain only). */
    static final Map<String, String> ALERT_ADDRESSES = Map.of(
            "jobalerts-noreply@linkedin.com", "linkedin",
            "jobs-noreply@linkedin.com", "linkedin",
            "jobs-listings@linkedin.com", "linkedin",
            "donotreply@jobalert.indeed.com", "indeed",
            "donotreply@match.indeed.com", "indeed",
            "alert@indeed.com", "indeed",
            "naukrialerts@naukri.com", "naukri",
            "notify-noreply@google.com", "google");

    /** Subject lines that read like a job alert or job recommendations, from any sender. */
    static final Pattern ALERT_SUBJECT = Pattern.compile(
            "(?i)(job alert|jobs? for you|new jobs?|jobs? matching|recommended jobs?|job recommendations?|jobs? you may|"
                    + "is hiring|are hiring|new openings?|jobs? (?:near|in) |top jobs|matching your (?:profile|preferences|search)|"
                    + "\\d{1,6}\\+? (?:new )?(?:jobs|openings|roles))");

    private static final int CI = Pattern.CASE_INSENSITIVE;
    private static final int MAX_URL = 16_384;
    private static final int MAX_ANCHORS = 5_000;
    private static final int MAX_JOBS = 300;
    private static final int CARD_TEXT = 2_500;
    private static final int MAX_LINES = 500;
    /** Marks an element that holds links to two or more jobs (compared by identity: never equal to a real link). */
    private static final String MANY = new String("two or more jobs");
    /** Marks the paragraphs rebuilt from a plain-text mail: a job's card never reaches past one. */
    private static final String TEXT_PARAGRAPH = "data-jobhunter-text-paragraph";

    // ---- One job's page, matched on the link's path (hosts are compared as strings, not with patterns) ----
    private static final Pattern LINKEDIN = Pattern.compile("^/(?:comm/)?jobs/view/(?:[^/]{0,200}-)?(\\d{1,20})(?:/|$)");
    private static final Pattern INDEED_PATH = Pattern.compile(
            "^/(?:rc/clk(?:/dl)?|viewjob|m/viewjob|m/basecamp/viewjob|applystart|pagead/clk(?:/dl)?)/?$", CI);
    private static final Pattern INDEED_JK = Pattern.compile("^[0-9a-f]{8,32}$");
    private static final Pattern NAUKRI = Pattern.compile("^/(?:jd/)?job-listings-([a-z0-9-]{1,300})-(\\d{12})/?$", CI);
    private static final Pattern INSTAHYRE = Pattern.compile("^/job-(\\d{1,12})(-[a-z0-9-]{1,300})?/?$", CI);
    private static final Pattern FOUNDIT = Pattern.compile("^/job/([a-z0-9-]{1,300}-\\d{6,9})/?$", CI);
    private static final Pattern SHINE = Pattern.compile("^/jobs/([a-z0-9-]{1,200}/[a-z0-9-]{1,200}/\\d{6,9})/?$", CI);
    private static final Pattern TIMESJOBS_LOGIN = Pattern.compile("^/(?:candidate/autologin\\.html|api/auto-login)/?$", CI);
    /** Public job page. "&amp;source=srp" and the like after the id are tracking written into the path: dropped. */
    private static final Pattern TIMESJOBS_DETAIL = Pattern.compile(
            "^(/job-detail/[a-z0-9-]{1,300}-jobid-[a-z0-9+=_%-]{4,200})(?:&[^/]{0,300})?/?$", CI);
    private static final Pattern APNA = Pattern.compile("^/job/([a-z0-9-]{1,100}/[a-z0-9-]{1,300}-\\d{6,12})/?$", CI);
    private static final Pattern INTERNSHALA = Pattern.compile("^/((?:job|internship)/detail/[a-z0-9-]{1,300}\\d{10})/?$", CI);
    private static final Pattern UNSTOP = Pattern.compile("^/jobs/([a-z0-9-]{1,300}-\\d{5,9})/?$", CI);
    private static final Pattern FRESHERSWORLD = Pattern.compile("^/jobs/([a-z0-9-]{1,300}-\\d{5,9})/?$", CI);
    private static final Pattern HIRIST_IIMJOBS = Pattern.compile("^/j/([a-z0-9-]{1,300}-\\d{5,9})/?$", CI);
    private static final Pattern CUTSHORT = Pattern.compile("^/job/([A-Za-z0-9-]{1,300}-[A-Za-z0-9]{8})/?$");
    private static final Pattern WELLFOUND = Pattern.compile("^/jobs/(\\d{1,12}(?:-[a-z0-9-]{1,300})?)/?$", CI);
    private static final Pattern GLASSDOOR = Pattern.compile("^/(?:job-listing(?:/[^/]{1,300})?|partner/joblisting\\.htm)/?$", CI);
    private static final Pattern TURING = Pattern.compile("^/(?:[a-z]{2}/)?remote-developer-jobs/j/([a-z0-9-]{1,300}-\\d{3,7})/?$", CI);
    private static final Pattern HASJOB = Pattern.compile("^/([a-z0-9-]{1,63}(?:\\.[a-z0-9-]{1,63}){1,5}/[a-z0-9]{5,8})/?$", CI);
    private static final Pattern WORKDAY = Pattern.compile(
            "^/(?:[a-z]{2}-[a-z]{2}/)?([^/]{1,200}/job/(?:[^/]{1,300}/)?[^/]{1,300}_[a-z0-9-]{1,40})/?$", CI);
    // Google Careers: the job is the id; the title slug after it is optional and is dropped, so both forms are one job
    private static final Pattern GOOGLE_CAREERS = Pattern.compile(
            "^/about/careers/applications/jobs/results/(\\d{6,25})(?:-[a-z0-9-]{1,300})?/?$", CI);
    private static final Pattern GOOGLE_CAREERS_OLD = Pattern.compile("^/jobs/results/(\\d{6,25})(?:-[a-z0-9-]{1,300})?/?$", CI);
    private static final Pattern GREENHOUSE = Pattern.compile("^/([a-z0-9_-]{1,100}/jobs/\\d{1,20})/?$", CI);
    private static final Pattern LEVER_ASHBY = Pattern.compile(
            "^/([^/]{1,100}/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})(?:/(?:apply|application))?/?$", CI);
    private static final Pattern SMARTRECRUITERS = Pattern.compile("^/([a-z0-9._-]{1,100}/\\d{6,20}(?:-[^/]{1,300})?)/?$", CI);
    private static final Pattern AMAZON = Pattern.compile("^/([a-z]{2}(?:-[a-z]{2})?/jobs/\\d{1,12}(?:/[^/]{1,300})?)/?$", CI);
    // Company career sites: generic shapes, used only for mails from that system or from the site's own domain
    private static final Pattern EIGHTFOLD = Pattern.compile("^(/careers/job/\\d{9,15}(?:-[a-z0-9-]{1,300})?)/?$", CI);
    private static final Pattern SUCCESSFACTORS = Pattern.compile(
            "^(/(?:[^/]{1,100}/)?job/[^/]{1,300}/\\d{6,15}(?:-[a-z]{2,3}_[a-z]{2})?)/?$", CI);
    private static final Pattern PHENOM = Pattern.compile("^(/[a-z]{2,6}/[a-z]{2}/job/[a-z0-9_-]{1,40}(?:/[^/]{1,300})?)/?$", CI);

    // ---- Click-tracking wrappers whose target is written inside the link itself ----
    /** Amazon SES on a custom domain: /CL0/{url-encoded target}/1/{message id}/{signature}. */
    private static final Pattern SES_CLICK = Pattern.compile("^/CL0/([^/]{1,12000})/1/");
    /** Amazon SES on its own awstrack.me domain: /L0/{url-encoded target}/1/... */
    private static final Pattern SES_DEFAULT = Pattern.compile("^/L0/([^/]{1,12000})/1/");
    /** Indeed: cts.indeed.com/v3/{base64url(gzip(JSON))}/{signature}; the JSON's "u" is the target. */
    private static final Pattern INDEED_CTS = Pattern.compile("^/v3/([A-Za-z0-9_=-]{16,12000})(?:/|$)");
    /** Query parameters that carry the full destination in common redirects (Gmail, Outlook Safe Links, ...). */
    private static final List<String> REDIRECT_PARAMS = List.of(
            "url", "u", "q", "redirect", "redirect_url", "redirect_uri", "target", "dest", "destination", "session_redirect");
    /** Social, messaging and app-store links are never job postings, whatever they wrap. */
    private static final List<String> NOT_JOB_HOSTS = List.of(
            "facebook.com", "fb.com", "twitter.com", "x.com", "instagram.com", "youtube.com", "youtu.be", "pinterest.com",
            "whatsapp.com", "wa.me", "t.me", "telegram.me", "play.google.com", "apps.apple.com", "itunes.apple.com",
            "onelink.me", "app.link");
    /** Glassdoor's own country sites. The stored link keeps the site, so a look-alike (glassdoor.xyz) must not pass. */
    private static final Set<String> GLASSDOOR_SITES = Set.of(
            "glassdoor.com", "glassdoor.co.in", "glassdoor.co.uk", "glassdoor.ca", "glassdoor.com.au", "glassdoor.de", "glassdoor.fr",
            "glassdoor.ie", "glassdoor.nl", "glassdoor.be", "glassdoor.at", "glassdoor.ch", "glassdoor.es", "glassdoor.it",
            "glassdoor.com.br", "glassdoor.com.mx", "glassdoor.co.nz", "glassdoor.sg", "glassdoor.com.hk", "glassdoor.com.ar");
    private static final Set<String> GREENHOUSE_HOSTS = Set.of(
            "boards.greenhouse.io", "job-boards.greenhouse.io", "boards.eu.greenhouse.io", "job-boards.eu.greenhouse.io");
    private static final Set<String> CAREER_PLATFORMS = Set.of("successfactors", "phenom", "eightfold");
    private static final Set<String> SECOND_LEVEL = Set.of("co", "com", "net", "org", "ac", "gov", "edu", "gen", "firm", "ind", "ltd", "plc", "nic", "res");

    // ---- Lines of text around a job link ----
    private static final Pattern SEP = Pattern.compile("\\s[·•|]\\s");
    private static final Pattern NEW_LINE = Pattern.compile("\\r\\n|\\r|\\n");
    private static final Pattern SALARY = Pattern.compile("(?i)^(?:[\\u20B9$\\u20AC\\u00A3]|(?:inr|rs\\.?|usd)\\s?\\d)"
            + "|\\b(?:lpa|lacs?\\s?p\\.?a|per annum|per hour|per month|an hour|a year|a month)\\b"
            + "|/\\s?(?:yr|year|hr|hour|month)\\b");
    private static final Pattern AGE = Pattern.compile("(?i)^(?:just posted|today|yesterday|posted (?:today|yesterday|on [^\\n]{1,40})"
            + "|(?:posted |active )?\\d{1,3}\\+? ?(?:minute|min|hour|hr|day|d|week|w|month|mo)s? ago)$");
    private static final Pattern EXPERIENCE = Pattern.compile("(?i)^\\(?\\d{1,2} ?(?:-|to) ?\\d{1,2} ?(?:yrs?|years?)\\.?\\)?$");
    private static final Pattern RATING = Pattern.compile("(?i)^\\(?(?:\\d(?:\\.\\d)?|\\d[\\d,.]{0,8}k?\\+? (?:reviews?|ratings?))\\)?$");
    private static final Pattern IMAGE = Pattern.compile("(?i)^\\[image:[^\\]]{0,200}\\]$");
    /** A rating or review count at the end of a company line ("Acme 3.9 (120 Reviews)", "Acme 4.1 ★ | 2.3k reviews"). */
    private static final Pattern RATING_TAIL = Pattern.compile(
            "(?i)\\s(?:[|*\\u2605\\u2022\\u00b7]|\\d\\.\\d ?[*\\u2605]?|\\d ?[*\\u2605]|\\(?\\d[\\d,.]{0,8}k?\\+? ?(?:reviews?|ratings?)\\)?)$");
    /** Naukri's salary slot when there is no figure: never a place. */
    private static final Pattern NOT_DISCLOSED = Pattern.compile("(?i)^(?:salary:? ?)?not disclosed(?: by (?:the )?recruiter)?$");
    private static final Pattern SENTENCE = Pattern.compile("(?i)^(?:your|you|we|hi|hello|dear|this|these|here|there|our|thanks|"
            + "thank you|based on|if you|to stop|to unsubscribe|copyright)\\b");
    private static final Pattern NAUKRI_URL = Pattern.compile("^https://www\\.naukri\\.com/job-listings-([a-z0-9-]{1,300})-\\d{12}$", CI);
    private static final Pattern NAUKRI_YEARS = Pattern.compile("-\\d{1,2}-to-\\d{1,2}-years?$");

    /**
     * Words of buttons, badges, labels and footers ("View job", "Easy Apply", "3 connections", "Job type"). Not "support":
     * with it, real titles such as "IT Support", "Application Support" or "Email Support" read as buttons.
     */
    private static final Set<String> CHROME_WORDS = Set.copyOf(Arrays.asList((
            "a about account active actively ad ads ago alert alerts all alumni also am an and any app applicant applicants "
            + "application applications applied applies apply applying apps are as at back bad be been benefit benefits best "
            + "browse button by can "
            + "candidate candidates change check click company complete connection connections contact continue could day days "
            + "description detail details dismiss do don download early easily easy edit email emails employee employees "
            + "employer explore faq faqs feedback find fit fits for frequency from get go good got great has have help here hide "
            + "hiring how if in info information instant instantly interested into is it its job jobs just know latest learn "
            + "less like link links log login manage match matched matches matching may me minute minutes month months more "
            + "multiple my network new next no not notification notifications now of on one only open opt or our out page pay "
            + "pick picks policy post posted preference preferences preview previous privacy profile promoted quick quickly rate "
            + "rating ratings "
            + "read receive receiving recommendation recommendations recommended recruiting relevant remove report respond "
            + "responsive review reviews salary save saved search searches see setting settings share show sign signin similar "
            + "site so sponsored start started stop subscribe subscribed tap terms than that the their them these they "
            + "this those to today top track try type unsubscribe update updates urgently us use view viewed views want was we "
            + "website week weeks what when where which who why will with works yes you your yours").split(" ")));
    private static final Set<String> SMALL_WORDS = Set.of("and", "or", "of", "for", "in", "the", "to", "with", "at", "on", "a", "an", "by", "via");
    private static final Set<String> ACRONYMS = Set.copyOf(Arrays.asList(("ai ml ui ux qa hr it sde sdet api aws gcp sql dba erp sap "
            + "crm seo sem bi etl iot nlp llm php sre rpa vp avp svp cto ceo cfo coo ii iii iv bpo kpo mis gm agm dgm tl hrbp "
            + "gst tds mba bba bca mca saas abap fico hcm pmo b2b b2c").split(" ")));

    // ======================================================================================================
    // Senders
    // ======================================================================================================

    /**
     * The platform that sent it, judged ONLY by the sender's real e-mail domain (never the display name), so
     * "Naukri Alerts &lt;someone@evil.example&gt;" is not trusted and neither is naukri.com.evil.example.
     * Returns null for unknown senders.
     */
    public static String platformOfDomain(String senderDomain) {
        if (senderDomain == null || senderDomain.isBlank()) return null;
        String d = senderDomain.toLowerCase(Locale.ROOT).trim();
        if (d.endsWith(".")) d = d.substring(0, d.length() - 1);
        if (!validHost(d)) return null;
        String[] labels = d.split("\\.");
        for (Map.Entry<String, String> e : SENDERS.entrySet()) {
            String k = e.getKey();
            boolean match = k.indexOf('.') >= 0
                    ? d.equals(k) || d.endsWith("." + k)        // e.g. mail.linkedin.com
                    : brandAt(labels, k) >= 0;                   // e.g. remotive.com, remotive.io; not remotive.evil.example
            if (match) return e.getValue();
        }
        return null;
    }

    /** The domain part of an e-mail address ("Alerts &lt;jobs@naukri.com&gt;" -> "naukri.com"). */
    public static String domainOf(String address) {
        if (address == null) return "";
        String a = address.contains("<") ? address.substring(address.lastIndexOf('<') + 1).replace(">", "") : address;
        int at = a.lastIndexOf('@');
        return at < 0 ? "" : a.substring(at + 1).trim().toLowerCase(Locale.ROOT);
    }

    /** True for the exact addresses known to send job listings, e.g. jobalerts-noreply@linkedin.com. */
    public static boolean isKnownAlertAddress(String address) {
        if (address == null) return false;
        String a = address.contains("<") ? address.substring(address.lastIndexOf('<') + 1).replace(">", "") : address;
        a = a.trim().toLowerCase(Locale.ROOT);
        String platform = ALERT_ADDRESSES.get(a);
        return platform != null && platform.equals(platformOfDomain(domainOf(a)));
    }

    public static boolean looksLikeAlertSubject(String subject) {
        if (subject == null) return false;
        String s = subject.length() > 1_000 ? subject.substring(0, 1_000) : subject;    // a subject, not a book
        return ALERT_SUBJECT.matcher(s).find();
    }

    // ======================================================================================================
    // Jobs in one e-mail
    // ======================================================================================================

    /** Jobs found in one alert e-mail. */
    public static List<RawJob> parse(String platform, String html, Instant received) {
        return parse(platform, null, html, received);
    }

    /**
     * Jobs found in one alert e-mail. {@code senderDomain} (the real From domain) lets a company's own alert e-mails
     * link to its career site (Phenom, Eightfold or SuccessFactors pages on the company's domain); may be null.
     */
    public static List<RawJob> parse(String platform, String senderDomain, String html, Instant received) {
        if (html == null || html.isBlank()) return List.of();
        String plat = Text.blank(platform) ? "alert" : platform;
        Document doc = Jsoup.parse(html);
        plainTextBlocks(doc);
        Map<String, List<Element>> byJob = new LinkedHashMap<>();
        Map<Element, String> jobOfAnchor = new IdentityHashMap<>();
        Map<Element, String> holds = new IdentityHashMap<>();        // element -> the one job inside it, or MANY
        int scanned = 0;
        for (Element a : doc.select("a[href]")) {
            if (++scanned > MAX_ANCHORS) break;
            String url = canonical(a.attr("href"), plat, senderDomain);
            if (url == null) continue;
            List<Element> anchors = byJob.get(url);
            if (anchors == null) {
                if (byJob.size() >= MAX_JOBS) continue;
                anchors = new ArrayList<>();
                byJob.put(url, anchors);
            }
            anchors.add(a);
            jobOfAnchor.put(a, url);
            // Mark the ancestors with this job, or MANY once they hold two. An element changes at most twice and the walk
            // stops at the first one that already knows, so a deeply nested hostile mail costs its size, not size x jobs.
            for (Element e = a; e != null; e = e.parent()) {
                String held = holds.get(e);
                if (held == null) holds.put(e, url);
                else if (held == MANY || held.equals(url)) break;
                else holds.put(e, MANY);
            }
        }
        Map<Element, Integer> textLength = new IdentityHashMap<>();
        List<RawJob> out = new ArrayList<>();
        for (Map.Entry<String, List<Element>> job : byJob.entrySet()) {
            String url = job.getKey();
            // The title is the first link text that reads like one (the title link, or the first line of a card link)
            String title = "";
            Element titleAnchor = job.getValue().get(0);
            for (Element a : job.getValue()) {
                String t = firstTitle(linesOf(a));
                if (!t.isEmpty()) {
                    title = t;
                    titleAnchor = a;
                    break;
                }
            }
            Element card = cardOf(titleAnchor, holds, textLength);
            List<String> lines = linesOf(card);
            if (title.isEmpty()) title = firstTitle(lines);
            // Plain text: the first link may be the logo's ("[image: Acme] URL"); the title sits by another link of the job
            for (int k = 1; title.isEmpty() && k < Math.min(job.getValue().size(), 10); k++) {
                Element other = cardOf(job.getValue().get(k), holds, textLength);
                if (other == card) continue;
                List<String> otherLines = linesOf(other);
                title = firstTitle(otherLines);
                if (!title.isEmpty()) {
                    titleAnchor = job.getValue().get(k);
                    card = other;
                    lines = otherLines;
                }
            }
            String fromLink = naukriTitle(url, title, lines);
            if (!fromLink.isEmpty()) title = fromLink;
            if (title.isEmpty()) continue;
            int at = lines.indexOf(title);
            String[] cl = companyAndLocation(at >= 0 ? lines.subList(at + 1, lines.size()) : lines, title);
            // (Never past a plain-text paragraph: there the next lines may be the next job's title.)
            if (cl[0].isEmpty() && card.parent() != null && !inPlainText(card)) {
                // Flat layouts (several jobs in one cell, one after another): read the lines that follow the link
                List<String> after = linesAfter(titleAnchor, card.parent(), jobOfAnchor, url);
                String[] cl2 = companyAndLocation(after, title);
                if (!cl2[0].isEmpty()) {
                    cl = cl2;
                    List<String> all = new ArrayList<>(lines);
                    for (String l : after) if (!all.contains(l)) all.add(l);
                    lines = all;
                }
            }
            out.add(RawJob.of("email:" + plat).detail(plat + " alert")
                    .title(title)
                    .company(Text.cut(cl[0], 120))
                    .location(Text.cut(cl[1], 200))
                    .salary(cl[2].isEmpty() ? null : Text.cut(cl[2], 200))
                    .url(url)
                    .description(Text.cut(String.join(" · ", withoutLinks(lines)), 4000))
                    .posted(received)
                    .build());
        }
        return out;
    }

    /** The largest surrounding element that still holds only this job (a job card), within a sane size. */
    private static Element cardOf(Element a, Map<Element, String> holds, Map<Element, Integer> textLength) {
        Element best = a;
        Element p = a.parent();
        for (int i = 0; i < 14 && p != null; i++, p = p.parent()) {
            if (holds.get(p) == MANY) break;                                  // holds another job too: the card ends below
            if (textLength.computeIfAbsent(p, e -> e.text().length()) > CARD_TEXT) break;
            best = p;
            if (p.hasAttr(TEXT_PARAGRAPH)) break;                             // plain text: one paragraph at most
        }
        return best;
    }

    /**
     * Plain-text mails arrive as one {@code <pre>} whose bare URLs were made links (EmailAlertSource). Each {@code <pre>} is
     * rebuilt as paragraphs (split at blank lines) of {@code <br>}-separated lines, and every paragraph is cut after each
     * line that holds a link, with the link on a line of its own. So "Title / Company / Place / View job: URL" becomes that
     * job's card, and the title is read from those lines (never from the URL). Nothing is read past a paragraph.
     */
    private static void plainTextBlocks(Document doc) {
        for (Element pre : doc.select("pre")) {
            List<Node> nodes = new ArrayList<>(pre.childNodes());
            pre.empty();
            Element para = new Element("div").attr(TEXT_PARAGRAPH, "");
            Element part = new Element("div");
            boolean lineEmpty = true;      // nothing on the current line yet
            boolean lineHasLink = false;   // the current line holds a link: the part ends with this line
            for (Node n : nodes) {
                if (n instanceof TextNode t) {
                    String[] segs = NEW_LINE.split(t.getWholeText(), -1);
                    for (int i = 0; i < segs.length; i++) {
                        if (i > 0) {                                           // a line break
                            if (lineEmpty) {                                   // a blank line: a new paragraph
                                para = closeParagraph(pre, para, part);
                                part = new Element("div");
                            } else {
                                part.appendElement("br");
                                if (lineHasLink) {
                                    para.appendChild(part);
                                    part = new Element("div");
                                }
                            }
                            lineEmpty = true;
                            lineHasLink = false;
                        }
                        if (segs[i].isBlank()) continue;
                        if (lineHasLink) part.appendElement("br");             // text after a link: a line of its own
                        if (lineEmpty && part.childNodeSize() > 0 && IMAGE.matcher(segs[i].strip()).matches()) {
                            para.appendChild(part);                            // LinkedIn's "[image: Acme]" opens a job
                            part = new Element("div");
                        }
                        part.appendText(segs[i]);
                        lineEmpty = false;
                    }
                } else if (n instanceof Element e && "a".equals(e.normalName())) {
                    if (!lineEmpty) {                                          // "View job: URL", "Title <URL>": the link alone
                        trimBeforeLink(part);
                        part.appendElement("br");
                    }
                    part.appendChild(e);
                    lineEmpty = false;
                    lineHasLink = true;
                } else {
                    part.appendChild(n);
                    if (n instanceof Element) lineEmpty = false;
                }
            }
            closeParagraph(pre, para, part);
        }
    }

    /** True for a card made from a plain-text mail: the card itself, its part or its link sits in a rebuilt paragraph. */
    private static boolean inPlainText(Element card) {
        int up = 0;
        for (Element e = card; e != null && up < 3; e = e.parent(), up++) if (e.hasAttr(TEXT_PARAGRAPH)) return true;
        return false;
    }

    /** The lines without raw links: a link printed in the text (plain-text mails) carries tracking and sign-in tokens. */
    private static List<String> withoutLinks(List<String> lines) {
        List<String> out = new ArrayList<>(lines.size());
        for (String l : lines) if (!looksLikeUrl(l)) out.add(l);
        return out;
    }

    /** Puts the open part into the paragraph and the paragraph into the {@code <pre>} (when not empty); a new paragraph. */
    private static Element closeParagraph(Element pre, Element para, Element part) {
        if (part.childNodeSize() > 0) para.appendChild(part);
        if (para.childNodeSize() > 0) pre.appendChild(para);
        return para.childNodeSize() > 0 ? new Element("div").attr(TEXT_PARAGRAPH, "") : para;
    }

    /** Drops the separator a plain-text line puts before its link ("View job: ", "Title &lt;", "Title - "). */
    private static void trimBeforeLink(Element part) {
        if (part.childNodeSize() == 0 || !(part.childNode(part.childNodeSize() - 1) instanceof TextNode t)) return;
        String s = t.getWholeText();
        int end = s.length();
        while (end > 0 && " \t\u00a0:<([{|-\u2013\u2014\u00bb>".indexOf(s.charAt(end - 1)) >= 0) end--;
        if (end == 0) t.remove();
        else t.text(s.substring(0, end));
    }

    private static String firstTitle(List<String> lines) {
        for (String l : lines) if (isTitle(l)) return l;
        return "";
    }

    /** A line that can be a job title: short, has letters, and is not a button, badge, date, salary, link or sentence. */
    static boolean isTitle(String s) {
        if (s.length() < 2 || s.length() > 150 || !hasLetter(s)) return false;
        if (looksLikeUrl(s) || isChrome(s) || isNoise(s)) return false;
        char last = s.charAt(s.length() - 1);
        if (last == '.' || last == '?' || last == '!' || last == ':') return false;
        return !SENTENCE.matcher(s).find();
    }

    /** Company and location from the lines right after the title ("Company · Place", or one per line), plus any pay line. */
    private static String[] companyAndLocation(List<String> rest, String title) {
        String company = "", location = "", salary = "";
        boolean placed = false;
        int looked = 0;
        for (String l : rest) {
            if (++looked > 8) break;
            if (l.length() > 120 || l.equals(title) || l.startsWith(title + " ") || looksLikeUrl(l)) continue;
            if (SALARY.matcher(l).find()) {
                if (salary.isEmpty() && l.length() <= 80) salary = l;
                continue;
            }
            if (placed || !hasLetter(l) || isChrome(l) || isNoise(l) || SENTENCE.matcher(l).find()) continue;
            List<String> parts = new ArrayList<>();
            for (String p : SEP.split(l)) {
                String t = p.trim();
                if (!t.isEmpty() && hasLetter(t) && !isChrome(t)) parts.add(t);
            }
            if (parts.isEmpty()) continue;
            if (company.isEmpty()) {
                company = parts.get(0);
                if (parts.size() > 1) {
                    location = parts.get(1);
                    placed = true;
                }
            } else {
                if (looksLikeProse(parts.get(0))) continue;        // a snippet of the description ("Build and run ..."), not a place
                location = parts.get(0);
                placed = true;
            }
        }
        for (int i = 0; i < 4; i++) {                                  // "Acme 3.9 (120 Reviews)": inline rating spans
            Matcher m = RATING_TAIL.matcher(company);
            if (!m.find() || m.start() == 0) break;
            company = company.substring(0, m.start()).trim();
        }
        if (location.isEmpty()) {
            // "Company - Place" on one line (Indeed): split at the last " - " only when no line of its own gave the place
            int dash = company.lastIndexOf(" - ");
            if (dash > 0 && hasLetter(company.substring(dash + 3))) {
                location = company.substring(dash + 3).trim();
                company = company.substring(0, dash).trim();
            }
        }
        if (location.length() > 2 && location.startsWith("(") && location.endsWith(")") && location.indexOf(')') == location.length() - 1) {
            location = location.substring(1, location.length() - 1).trim();               // Naukri's "(Pune)"
        }
        return new String[] {company, location, salary};
    }

    /** Up to 8 lines that follow {@code a} inside {@code container}, stopping at the next link to another job. */
    private static List<String> linesAfter(Element a, Element container, Map<Element, String> jobOfAnchor, String job) {
        Set<String> out = new LinkedHashSet<>();
        StringBuilder cur = new StringBuilder();
        NodeTraversor.filter(new NodeFilter() {
            private boolean started;

            @Override
            public FilterResult head(Node node, int depth) {
                if (node == a) {
                    started = true;
                    return FilterResult.SKIP_CHILDREN;
                }
                if (!started) return FilterResult.CONTINUE;
                if (node instanceof Element e) {
                    String other = jobOfAnchor.get(e);
                    if (other != null && !other.equals(job)) {
                        flush(cur, out);
                        return FilterResult.STOP;
                    }
                    if (breaksLine(e)) flush(cur, out);
                    else if ("span".equals(e.normalName())) cur.append(' ');
                } else if (node instanceof TextNode t) {
                    cur.append(t.getWholeText());
                }
                return out.size() >= 8 ? FilterResult.STOP : FilterResult.CONTINUE;
            }

            @Override
            public FilterResult tail(Node node, int depth) {
                if (started && node instanceof Element e && node != a) {
                    if (breaksLine(e)) flush(cur, out);
                    else if ("span".equals(e.normalName())) cur.append(' ');
                }
                return out.size() >= 8 ? FilterResult.STOP : FilterResult.CONTINUE;
            }
        }, container);
        flush(cur, out);
        return new ArrayList<>(out);
    }

    /** Every word is a button / badge / footer word or a number ("View job", "Easy Apply", "3 connections"). */
    static boolean isChrome(String s) {
        int n = s.length();
        int i = 0;
        while (i < n) {
            while (i < n && !Character.isLetterOrDigit(s.charAt(i))) i++;
            int start = i;
            while (i < n && Character.isLetterOrDigit(s.charAt(i))) i++;
            if (i == start) break;
            String w = s.substring(start, i).toLowerCase(Locale.ROOT);
            if (w.length() > 1 && !CHROME_WORDS.contains(w) && !w.chars().allMatch(Character::isDigit)) return false;
        }
        return true;
    }

    /** Lines that describe a job but are not its title, company or place: pay, age, experience, rating, images. */
    private static boolean isNoise(String s) {
        return SALARY.matcher(s).find() || AGE.matcher(s).matches() || EXPERIENCE.matcher(s).matches()
                || RATING.matcher(s).matches() || IMAGE.matcher(s).matches() || NOT_DISCLOSED.matcher(s).matches();
    }

    /**
     * A sentence or a cut-off snippet of the description ("Build and run services for clients..."): it ends like one and
     * has lower-case words. A place list cut short ("Hyderabad/Secunderabad, Pune, Bengaluru...") has none.
     */
    private static boolean looksLikeProse(String s) {
        char last = s.charAt(s.length() - 1);
        if (last != '.' && last != '\u2026' && last != '!' && last != '?') return false;
        int lower = 0;
        for (int i = 0; i < s.length() && lower < 2; i++) {
            if (Character.isLowerCase(s.charAt(i)) && (i == 0 || s.charAt(i - 1) == ' ')) lower++;
        }
        return lower >= 2;
    }

    private static boolean looksLikeUrl(String s) {
        return s.regionMatches(true, 0, "http://", 0, 7) || s.regionMatches(true, 0, "https://", 0, 8)
                || s.regionMatches(true, 0, "www.", 0, 4) || s.contains("://");
    }

    private static boolean hasLetter(String s) {
        for (int i = 0; i < s.length(); i++) if (Character.isLetter(s.charAt(i))) return true;
        return false;
    }

    /**
     * Naukri cards often show company, experience and place but not the title. The link's slug is
     * "{title}-{company}-{place}-{min}-to-{max}-years", so the title is the part of the slug before the first card line
     * found in it. Returns "" when the card's own title already matches the slug, or nothing can be read from it.
     */
    private static String naukriTitle(String url, String title, List<String> lines) {
        Matcher m = NAUKRI_URL.matcher(url);
        if (!m.matches()) return "";
        String core = NAUKRI_YEARS.matcher(m.group(1).toLowerCase(Locale.ROOT)).replaceFirst("");
        String[] tw = slugOf(title).split("-");
        String lead = String.join("-", Arrays.copyOfRange(tw, 0, Math.min(2, tw.length)));   // "SAP ABAP Consultant (3-6 yrs.)"
        if (!lead.isEmpty() && (core + "-").startsWith(lead + "-")) return "";                // the card's own title is right
        boolean first = true;
        for (String line : lines) {
            if (line.length() > 120 || !hasLetter(line) || isNoise(line) || isChrome(line)) continue;
            // The card's first line is the company in Naukri's layout; later lines (skills, places) need 2+ words,
            // so a skill such as "Java" inside "senior-java-developer-..." cannot cut the title short
            int minWords = first ? 1 : 2;
            first = false;
            String[] words = slugOf(line).split("-");
            for (int k = words.length; k >= minWords; k--) {
                String probe = String.join("-", Arrays.copyOfRange(words, 0, k));
                if (probe.length() < 3) break;
                int at = core.indexOf("-" + probe + "-");
                if (at < 0 && core.endsWith("-" + probe)) at = core.length() - probe.length() - 1;
                if (at > 0) return slugWords(core.substring(0, at));
            }
        }
        return "";
    }

    private static String slugOf(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toLowerCase(Locale.ROOT).toCharArray()) {
            boolean keep = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
            if (keep) sb.append(c);
            else if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '-') sb.append('-');
        }
        int end = sb.length();
        while (end > 0 && sb.charAt(end - 1) == '-') end--;
        return sb.substring(0, end);
    }

    private static String slugWords(String slug) {
        StringBuilder sb = new StringBuilder();
        String[] ws = slug.split("-");
        for (int i = 0; i < ws.length; i++) {
            String w = ws[i];
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            if (sb.length() > 0 && SMALL_WORDS.contains(w)) sb.append(w);
            else if (ACRONYMS.contains(w)) sb.append(w.toUpperCase(Locale.ROOT));
            else sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }

    /** The text of an element as lines: block elements (cells, rows, paragraphs, breaks...) start a new line. */
    static List<String> linesOf(Element root) {
        Set<String> out = new LinkedHashSet<>();
        StringBuilder cur = new StringBuilder();
        NodeTraversor.traverse(new NodeVisitor() {
            @Override
            public void head(Node node, int depth) {
                if (node instanceof TextNode t) cur.append(t.getWholeText());
                else if (node instanceof Element e) edge(e);
            }

            @Override
            public void tail(Node node, int depth) {
                if (node instanceof Element e) edge(e);
            }

            private void edge(Element e) {
                if (breaksLine(e)) flush(cur, out);
                else if ("span".equals(e.normalName())) cur.append(' ');
            }
        }, root);
        flush(cur, out);
        return new ArrayList<>(out);
    }

    private static final Set<String> BLOCKS = Set.of("br", "p", "div", "tr", "td", "th", "li", "ul", "ol", "dl", "dt", "dd",
            "h1", "h2", "h3", "h4", "h5", "h6", "table", "tbody", "thead", "tfoot", "section", "article", "header", "footer",
            "nav", "aside", "main", "center", "blockquote", "pre", "hr", "address", "figure", "figcaption", "caption",
            "form", "fieldset", "button");

    private static boolean breaksLine(Element e) {
        String n = e.normalName();
        if (BLOCKS.contains(n)) return true;
        return "span".equals(n) && e.attr("style").replace(" ", "").toLowerCase(Locale.ROOT).contains("display:block");
    }

    private static void flush(StringBuilder cur, Set<String> out) {
        if (cur.length() == 0) return;
        StringBuilder s = new StringBuilder(Math.min(cur.length(), 1024));
        boolean space = false;
        for (int i = 0; i < cur.length(); i++) {
            char c = cur.charAt(i);
            if (c == '\u034f' || c == '\u200b' || c == '\u200c' || c == '\u200d' || c == '\u2060' || c == '\ufeff' || c == '\u00ad') continue;
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
                space = s.length() > 0;
            } else {
                if (space) s.append(' ');
                s.append(c);
                space = false;
            }
        }
        cur.setLength(0);
        if (s.length() > 0 && out.size() < MAX_LINES) out.add(s.toString());
    }

    // ======================================================================================================
    // Links
    // ======================================================================================================

    /** A stable link for a job, or null when the link is not a job posting. Decodes click-tracking wrappers offline. */
    public static String canonical(String href) {
        return canonical(href, null, null);
    }

    /**
     * Like {@link #canonical(String)}; career-site pages with generic shapes (SuccessFactors, Phenom, Eightfold) are
     * accepted only when the mail comes from that system ({@code platform}) or from the site's own domain.
     */
    static String canonical(String href, String platform, String senderDomain) {
        if (href == null) return null;
        String h = href.strip();
        if (h.isEmpty() || h.length() > MAX_URL) return null;
        h = asBrowsersRead(h);
        if (h.startsWith("//")) h = "https:" + h;
        for (int depth = 0; depth < 5 && h != null && h.length() <= MAX_URL; depth++) {
            Link l = Link.parse(h);
            if (l == null || notJobHost(l)) return null;
            String job = jobPage(l, careerSitesAllowed(l.host(), platform, senderDomain));
            if (job != null) return job;
            h = unwrap(l);
        }
        return null;
    }

    /**
     * The link as a browser reads it: tabs and line breaks inside it are dropped (URL standard), and a "&gt;", ")", "."
     * or similar stuck to its end is not part of it (a bare URL in plain text, written as &lt;URL&gt; or "(see URL).").
     */
    private static String asBrowsersRead(String h) {
        if (h.indexOf('\t') >= 0 || h.indexOf('\n') >= 0 || h.indexOf('\r') >= 0) {
            h = h.replace("\t", "").replace("\n", "").replace("\r", "");
        }
        int end = h.length();
        while (end > 0 && ">)].,;'\"".indexOf(h.charAt(end - 1)) >= 0) end--;
        return h.substring(0, end);
    }

    /** All patterns used on links and lines (for the regex-safety test). */
    static List<Pattern> patterns() {
        return List.of(LINKEDIN, INDEED_PATH, INDEED_JK, NAUKRI, INSTAHYRE, FOUNDIT, SHINE, TIMESJOBS_LOGIN, TIMESJOBS_DETAIL,
                APNA, INTERNSHALA, UNSTOP, FRESHERSWORLD, HIRIST_IIMJOBS, CUTSHORT, WELLFOUND, GLASSDOOR, TURING, HASJOB, WORKDAY,
                GOOGLE_CAREERS, GOOGLE_CAREERS_OLD, GREENHOUSE, LEVER_ASHBY, SMARTRECRUITERS, AMAZON, EIGHTFOLD, SUCCESSFACTORS,
                PHENOM, SES_CLICK, SES_DEFAULT, INDEED_CTS, SEP, SALARY, AGE, EXPERIENCE, RATING, IMAGE, SENTENCE, NAUKRI_URL,
                NAUKRI_YEARS, NOT_DISCLOSED, NEW_LINE, RATING_TAIL);
    }

    /** The canonical job page for a link on a known job host, or null. */
    private static String jobPage(Link l, boolean careerSites) {
        String host = l.host();
        String path = l.path();
        Matcher m;
        if (l.hostIs("linkedin.com")) {
            m = LINKEDIN.matcher(path);
            return m.lookingAt() ? "https://www.linkedin.com/jobs/view/" + m.group(1) + "/" : null;
        }
        if (brandDomain(host, "indeed") != null) {
            if (!INDEED_PATH.matcher(path).matches()) return null;
            String jk = l.param("jk");
            return jk != null && INDEED_JK.matcher(jk).matches() ? "https://in.indeed.com/viewjob?jk=" + jk : null;
        }
        if (l.hostIs("naukri.com")) {
            m = NAUKRI.matcher(path);
            return m.matches() ? "https://www.naukri.com/job-listings-" + m.group(1).toLowerCase(Locale.ROOT) + "-" + m.group(2) : null;
        }
        if (l.hostIs("instahyre.com")) {
            m = INSTAHYRE.matcher(path);
            return m.matches() ? "https://www.instahyre.com/job-" + m.group(1) + nz(m.group(2)) + "/" : null;
        }
        if (l.hostIs("foundit.in")) return page(FOUNDIT, path, "https://www.foundit.in/job/");
        if (l.hostIs("shine.com")) return page(SHINE, path, "https://www.shine.com/jobs/");
        if (l.hostIs("timesjobs.com")) {
            if (TIMESJOBS_LOGIN.matcher(path).matches()) {
                // Alert links are auto-login links (alt= signs the user in): keep only the job id, never the token
                String ad = l.param("adId");
                return ad != null && digits(ad, 1, 12)
                        ? "https://www.timesjobs.com/candidate/AutoLogin.html?target=JobAlertJobDetails&adId=" + ad : null;
            }
            return page(TIMESJOBS_DETAIL, path, "https://www.timesjobs.com");
        }
        if (l.hostIs("apna.co")) return page(APNA, path, "https://apna.co/job/");
        if (l.hostIs("internshala.com")) return page(INTERNSHALA, path, "https://internshala.com/");
        if (l.hostIs("unstop.com")) return page(UNSTOP, path, "https://unstop.com/jobs/");
        if (l.hostIs("freshersworld.com")) return page(FRESHERSWORLD, path, "https://www.freshersworld.com/jobs/");
        if (l.hostIs("hirist.tech") || l.hostIs("hirist.com")) return page(HIRIST_IIMJOBS, path, "https://www.hirist.tech/j/");
        if (l.hostIs("iimjobs.com")) return page(HIRIST_IIMJOBS, path, "https://www.iimjobs.com/j/");
        if (l.hostIs("cutshort.io")) return page(CUTSHORT, path, "https://cutshort.io/job/");
        if (l.hostIs("wellfound.com")) return page(WELLFOUND, path, "https://wellfound.com/jobs/");
        String glassdoor = brandDomain(host, "glassdoor");
        if (glassdoor != null) {
            if (!GLASSDOOR_SITES.contains(glassdoor) || !GLASSDOOR.matcher(path).matches()) return null;
            String id = l.param("jobListingId");
            if (id == null) id = l.param("jl");
            return id != null && digits(id, 10, 14) ? "https://www." + glassdoor + "/job-listing?jobListingId=" + id : null;
        }
        if (l.hostIs("turing.com")) return page(TURING, path, "https://www.turing.com/remote-developer-jobs/j/");
        if (host.equals("hasjob.co") || host.equals("www.hasjob.co")) return page(HASJOB, path, "https://hasjob.co/");
        if (l.hostIs("myworkdayjobs.com")) return page(WORKDAY, path, "https://" + host + "/");
        if (host.equals("www.google.com") || host.equals("google.com")) {
            String p = page(GOOGLE_CAREERS, path, "https://www.google.com/about/careers/applications/jobs/results/");
            if (p != null) return p;                       // otherwise fall through: may be a /url?q= redirect
        }
        if (host.equals("careers.google.com")) return page(GOOGLE_CAREERS_OLD, path, "https://www.google.com/about/careers/applications/jobs/results/");
        if (GREENHOUSE_HOSTS.contains(host)) return page(GREENHOUSE, path, "https://" + host + "/");
        if (host.equals("jobs.lever.co") || host.equals("jobs.eu.lever.co") || host.equals("jobs.ashbyhq.com")) {
            return page(LEVER_ASHBY, path, "https://" + host + "/");
        }
        if (host.equals("jobs.smartrecruiters.com")) return page(SMARTRECRUITERS, path, "https://jobs.smartrecruiters.com/");
        if (host.equals("amazon.jobs") || host.equals("www.amazon.jobs")) return page(AMAZON, path, "https://www.amazon.jobs/");
        if (careerSites || l.hostIs("eightfold.ai")) {
            m = EIGHTFOLD.matcher(path);
            if (m.matches()) {
                // Keep domain=: on shared Eightfold hosts it selects the employer
                String d = l.param("domain");
                String tenant = d == null ? "" : pctDecode(d, true).trim().toLowerCase(Locale.ROOT);
                return "https://" + host + m.group(1) + (validHost(tenant) ? "?domain=" + tenant : "");
            }
        }
        if (careerSites) {
            m = SUCCESSFACTORS.matcher(path);
            if (m.matches()) return "https://" + host + m.group(1) + "/";
            m = PHENOM.matcher(path);
            if (m.matches()) return "https://" + host + m.group(1);
        }
        return null;
    }

    private static String page(Pattern p, String path, String prefix) {
        Matcher m = p.matcher(path);
        return m.matches() ? prefix + m.group(1) : null;
    }

    private static boolean careerSitesAllowed(String host, String platform, String senderDomain) {
        if (platform != null && CAREER_PLATFORMS.contains(platform)) return true;
        if (senderDomain == null || senderDomain.isBlank()) return false;
        String d = senderDomain.trim().toLowerCase(Locale.ROOT);
        return validHost(d) && siteOf(d).equals(siteOf(host));
    }

    /** The target of a click-tracking wrapper, read from the link itself (never fetched); null when it is not one. */
    private static String unwrap(Link l) {
        Matcher m = SES_CLICK.matcher(l.path());
        if (m.lookingAt()) return httpUrl(pctDecode(m.group(1), false));
        if (l.hostIs("awstrack.me")) {
            m = SES_DEFAULT.matcher(l.path());
            if (m.lookingAt()) return httpUrl(pctDecode(m.group(1), false));
        }
        if (l.host().equals("cts.indeed.com")) return indeedTarget(l.path());
        if (l.host().equals("dl.naukri.com")) return urlParam(l, "redirect");
        if (l.hostIs("naukri.com") && l.path().regionMatches(true, 0, "/nlogin/login", 0, 13)) return urlParam(l, "URL");
        for (String p : REDIRECT_PARAMS) {
            String v = urlParam(l, p);
            if (v != null) return v;
        }
        return null;
    }

    /** Indeed's cts.indeed.com/v3/{payload}: payload = base64url(gzip(JSON)) whose "u" is the real link. */
    private static String indeedTarget(String path) {
        Matcher m = INDEED_CTS.matcher(path);
        if (!m.lookingAt()) return null;
        byte[] raw;
        try {
            raw = Base64.getUrlDecoder().decode(m.group(1));
        } catch (IllegalArgumentException e) {
            return null;
        }
        String json = raw.length > 2 && (raw[0] & 0xff) == 0x1f && (raw[1] & 0xff) == 0x8b
                ? gunzip(raw, 65_536) : new String(raw, StandardCharsets.UTF_8);
        if (json == null || !json.stripLeading().startsWith("{")) return null;
        try {
            return httpUrl(Json.str(Json.parse(json), "u"));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Gzip data inflated to at most {@code max} bytes (a bigger result is refused), or null. */
    private static String gunzip(byte[] data, int max) {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(data))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int r;
            while ((r = in.read(buf)) > 0) {
                if (out.size() + r > max) return null;
                out.write(buf, 0, r);
            }
            return out.toString(StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static String urlParam(Link l, String name) {
        String raw = l.param(name);
        return raw == null ? null : httpUrl(pctDecode(raw, true));
    }

    /** The value as an http(s) URL (decoding again while it is still percent-encoded), else null. */
    private static String httpUrl(String v) {
        String s = v == null ? null : v.strip();
        for (int i = 0; s != null && i < 3; i++) {
            if (s.regionMatches(true, 0, "https://", 0, 8) || s.regionMatches(true, 0, "http://", 0, 7)) return s;
            if (!s.regionMatches(true, 0, "http", 0, 4)) return null;          // javascript:, data:, mailto:, ...
            s = pctDecode(s, true).strip();
        }
        return null;
    }

    static String pctDecode(String s, boolean plusIsSpace) {
        if (s.indexOf('%') < 0 && !(plusIsSpace && s.indexOf('+') >= 0)) return s;
        StringBuilder sb = new StringBuilder(s.length());
        int n = s.length();
        int i = 0;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < n && hex(s.charAt(i + 1)) >= 0 && hex(s.charAt(i + 2)) >= 0) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                while (i + 2 < n && s.charAt(i) == '%' && hex(s.charAt(i + 1)) >= 0 && hex(s.charAt(i + 2)) >= 0) {
                    bytes.write(hex(s.charAt(i + 1)) << 4 | hex(s.charAt(i + 2)));
                    i += 3;
                }
                sb.append(bytes.toString(StandardCharsets.UTF_8));
            } else {
                sb.append(plusIsSpace && c == '+' ? ' ' : c);
                i++;
            }
        }
        return sb.toString();
    }

    private static int hex(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    private static boolean notJobHost(Link l) {
        for (String d : NOT_JOB_HOSTS) if (l.hostIs(d)) return true;
        return false;
    }

    private static boolean digits(String s, int min, int max) {
        if (s.length() < min || s.length() > max) return false;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) < '0' || s.charAt(i) > '9') return false;
        return true;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /** Lower-case letters, digits, dots and hyphens, at least one dot, no empty or hyphen-edged labels. */
    static boolean validHost(String h) {
        int n = h.length();
        if (n < 3 || n > 253 || h.indexOf('.') < 0) return false;
        char prev = '.';
        for (int i = 0; i < n; i++) {
            char c = h.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.';
            if (!ok) return false;
            if (c == '.' && (prev == '.' || prev == '-')) return false;
            if (c == '-' && prev == '.') return false;
            prev = c;
        }
        return prev != '.' && prev != '-';
    }

    /** Index of the label equal to {@code brand} that is followed only by a public suffix (com, io, co.in, ...), else -1. */
    private static int brandAt(String[] labels, String brand) {
        for (int i = labels.length - 2; i >= 0; i--) {
            if (labels[i].equals(brand) && publicSuffix(labels, i + 1)) return i;
        }
        return -1;
    }

    private static boolean publicSuffix(String[] labels, int from) {
        int n = labels.length - from;
        if (n == 1) return labels[from].length() >= 2 && labels[from].chars().allMatch(Character::isLetter);
        return n == 2 && SECOND_LEVEL.contains(labels[from]) && labels[from + 1].length() == 2
                && labels[from + 1].chars().allMatch(Character::isLetter);
    }

    /** "glassdoor.co.in" for www.glassdoor.co.in, or null when the host is not that brand's own domain. */
    private static String brandDomain(String host, String brand) {
        String[] labels = host.split("\\.");
        int i = brandAt(labels, brand);
        return i < 0 ? null : String.join(".", Arrays.copyOfRange(labels, i, labels.length));
    }

    /** The registrable part of a domain, roughly: "careers.adobe.com" -> "adobe.com", "jobs.tcs.co.in" -> "tcs.co.in". */
    private static String siteOf(String domain) {
        String[] l = domain.split("\\.");
        int n = l.length;
        if (n <= 2) return domain;
        boolean cc2 = l[n - 1].length() == 2 && SECOND_LEVEL.contains(l[n - 2]);
        return cc2 ? l[n - 3] + "." + l[n - 2] + "." + l[n - 1] : l[n - 2] + "." + l[n - 1];
    }

    /** Lower-case helper kept here so callers share one definition. */
    static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    /** The parts of an http(s) link that matter here. */
    private record Link(String host, String path, String query) {

        /** Null for anything but a plain http(s) URL with a valid host (user-info and backslash tricks are refused). */
        static Link parse(String url) {
            int sep = url.indexOf("://");
            if (sep != 4 && sep != 5) return null;
            String scheme = url.substring(0, sep).toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https")) return null;
            int start = sep + 3;
            int end = start;
            int n = url.length();
            while (end < n) {
                char c = url.charAt(end);
                if (c == '/' || c == '?' || c == '#') break;
                if (c == '\\' || c == '@' || c <= ' ') return null;
                end++;
            }
            String host = url.substring(start, end).toLowerCase(Locale.ROOT);
            int colon = host.indexOf(':');
            if (colon >= 0) {
                if (!digits(host.substring(colon + 1), 1, 5)) return null;
                host = host.substring(0, colon);
            }
            if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
            if (!validHost(host)) return null;
            String rest = url.substring(end);
            int hash = rest.indexOf('#');
            if (hash >= 0) rest = rest.substring(0, hash);
            int q = rest.indexOf('?');
            String path = q >= 0 ? rest.substring(0, q) : rest;
            return new Link(host, path.isEmpty() ? "/" : path, q >= 0 ? rest.substring(q + 1) : "");
        }

        boolean hostIs(String domain) {
            return host.equals(domain) || host.endsWith("." + domain);
        }

        /**
         * The raw (still encoded) value of the first query parameter with this name (any case); null when absent.
         * Looks only inside each "name=value" part, so a long query of "&amp;&amp;&amp;..." costs one pass, not one pass per part.
         */
        String param(String name) {
            int n = query.length();
            int len = name.length();
            int i = 0;
            while (i < n) {
                int amp = query.indexOf('&', i);
                if (amp < 0) amp = n;
                int s = i;
                if (query.regionMatches(true, s, "amp;", 0, 4)) s += 4;     // "&amp;" left over from double-escaped HTML
                if (amp - s > len && query.charAt(s + len) == '=' && query.regionMatches(true, s, name, 0, len)) {
                    return query.substring(s + len + 1, amp);
                }
                i = amp + 1;
            }
            return null;
        }
    }
}
