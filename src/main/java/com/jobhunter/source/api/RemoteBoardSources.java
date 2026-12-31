package com.jobhunter.source.api;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.jobhunter.config.AppProperties;
import com.jobhunter.service.ProfileService;
import com.jobhunter.source.JobSource;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;
import com.jobhunter.util.Text;

import tools.jackson.databind.JsonNode;

/**
 * Free, public remote-job boards (no key, no paid plan). Each board asks to be credited: every job links back to the
 * board's own page. Every remote job they list is stored (service.IngestService.worthStoring) and flagged abroad
 * (Job.overseas) when it is not open to India, so these boards fill the Jobs page's Remote and International lists.
 * Each reader cites its board's terms and stays well inside them: one request at a time with a pause, few per refresh.
 * Readers that take a BoardHttp get a fake one with saved answers in the tests (RemoteBoardsTest).
 */
public final class RemoteBoardSources {

    /** Search words that also get a worldwide search, on boards that are searched per word: the platform's own words come first. */
    static final int WORLDWIDE_WORDS = 5;

    private RemoteBoardSources() {}

    /** True when the text has every word of the search word ("Java developer" for "developer java"). */
    static boolean hasEveryWord(String text, String searchWord) {
        Set<String> words = new HashSet<>(Arrays.asList(Text.norm(text).split(" ")));
        String wanted = Text.norm(searchWord);
        return !wanted.isEmpty() && words.containsAll(Arrays.asList(wanted.split(" ")));
    }

    /**
     * Remotive public API. Terms (https://github.com/remotive-com/remote-jobs-api): link back to the job on Remotive and
     * name Remotive as the source; read a few times a day, about 4 at most, and never more than 2 requests a minute;
     * never pass its jobs on to other job sites. So: one read of the software jobs at most every 6 hours, and a
     * search looks through that read instead of asking Remotive again.
     */
    @Component
    public static class Remotive implements JobSource {
        static final String SOFTWARE_JOBS = "https://remotive.com/api/remote-jobs?category=software-dev";
        /** At most 4 reads a day. */
        static final Duration MIN_TIME_BETWEEN_READS = Duration.ofHours(6);

        private final BoardHttp http;
        private final Clock clock;
        private List<RawJob> lastRead = List.of();
        private Instant lastReadAt;

        @Autowired
        public Remotive() {
            this(BoardHttp.INTERNET, Clock.systemUTC());
        }

        /** For tests: a fake HTTP and a set time. */
        Remotive(BoardHttp http, Clock clock) {
            this.http = http;
            this.clock = clock;
        }

        @Override public String name() { return "remotive"; }
        @Override public String description() { return "Remotive.com remote software jobs (public API, read at most 4 times a day)"; }
        @Override public String termsNote() {
            return "Its terms forbid using its listings to collect sign-ups; switch it off before a public launch.";
        }

        /** The software jobs: read again only when the last read is 6 hours old, else the last read's jobs. */
        @Override
        public synchronized List<RawJob> fetch() throws Exception {
            Instant now = clock.instant();
            if (lastReadAt == null || !now.isBefore(lastReadAt.plus(MIN_TIME_BETWEEN_READS))) {
                lastRead = read(http.getJson(SOFTWARE_JOBS));
                lastReadAt = now;
            }
            return lastRead;
        }

        @Override public boolean searchable() { return true; }

        /** The jobs of the last read whose title or text has every word of a search word: no extra request. */
        @Override
        public List<RawJob> search(List<String> terms) throws Exception {
            List<RawJob> out = new ArrayList<>();
            for (RawJob j : fetch()) {
                for (String t : terms) {
                    if (hasEveryWord(j.title() + " " + j.description(), t)) {
                        out.add(foundBy(j, t));
                        break;
                    }
                }
            }
            return out;
        }

        /** The same job, found by this search word. */
        private static RawJob foundBy(RawJob j, String term) {
            return new RawJob(j.source(), j.sourceDetail(), j.title(), j.company(), j.location(), j.url(), j.description(),
                    j.postedAt(), j.remote(), j.salaryText(), term, j.manual());
        }

        static List<RawJob> read(JsonNode r) {
            List<RawJob> out = new ArrayList<>();
            for (JsonNode j : Json.list(r, "jobs")) {
                out.add(RawJob.of("remotive").detail("Remotive")
                        .title(Json.str(j, "title"))
                        .company(Json.str(j, "company_name"))
                        .location(Json.str(j, "candidate_required_location"))
                        .url(Json.str(j, "url"))
                        .description(Json.str(j, "description") + " " + String.join(" ", Json.list(j, "tags").stream().map(x -> x.asString("")).toList()))
                        .salary(Json.str(j, "salary"))
                        .posted(Text.parseDate(Json.str(j, "publication_date")))
                        .remote(true)
                        .build());
            }
            return out;
        }
    }

    /**
     * Remote OK public API: one request per refresh. Terms (https://remoteok.com/legal): link back to Remote OK where
     * its data is shown (every job links to its Remote OK page); the first element of the answer is that notice.
     */
    @Component
    public static class RemoteOk implements JobSource {
        @Override public String name() { return "remoteok"; }
        @Override public String description() { return "Remote OK remote jobs (public API)"; }

        @Override
        public List<RawJob> fetch() throws Exception {
            JsonNode r = Http.getJson("https://remoteok.com/api");
            List<RawJob> out = new ArrayList<>();
            for (JsonNode j : Json.list(r)) {
                if (Json.str(j, "position").isBlank()) continue; // the first element is the legal notice
                Long min = Json.num(j, "salary_min"), max = Json.num(j, "salary_max");
                out.add(RawJob.of("remoteok").detail("Remote OK")
                        .title(Json.str(j, "position"))
                        .company(Json.str(j, "company"))
                        .location(Json.str(j, "location"))
                        .url(Json.firstStr(j, "url", "apply_url"))
                        .description(Json.str(j, "description") + " " + String.join(" ", Json.list(j, "tags").stream().map(x -> x.asString("")).toList()))
                        .salary(min == null || min == 0 ? null : "$" + min + (max == null || max == 0 ? "" : "–" + max))
                        .posted(Text.parseDate(Json.str(j, "date")))
                        .remote(true)
                        .build());
            }
            return out;
        }
    }

    /**
     * Himalayas public search API. Terms (https://himalayas.app/api, and "Terms and Conditions for API Users" in
     * https://himalayas.app/terms): free for personal and commercial apps, without a key at a lower rate; credit
     * Himalayas with a link to the job (every job links to its Himalayas page, where people apply); never pass the
     * jobs on to other boards; remove expired jobs. Per search word: two pages of jobs open to people in India
     * (country=IN) and, for the first few words, one page of the newest jobs anywhere (the International list).
     */
    @Component
    public static class Himalayas implements JobSource {
        static final String SEARCH = "https://himalayas.app/jobs/api/search?sort=recent";
        static final int INDIA_PAGES = 2;
        static final int PAGE_SIZE = 20;
        static final long PAUSE_MS = 1000;

        private final ProfileService profile;
        private final BoardHttp http;
        private final long pauseMs;

        @Autowired
        public Himalayas(ProfileService profile) {
            this(profile, BoardHttp.INTERNET, PAUSE_MS);
        }

        /** For tests: a fake HTTP and no pause. */
        Himalayas(ProfileService profile, BoardHttp http, long pauseMs) {
            this.profile = profile;
            this.http = http;
            this.pauseMs = pauseMs;
        }

        @Override public String name() { return "himalayas"; }
        @Override public String description() { return "Himalayas.app remote jobs open to India, and the newest anywhere (public search API)"; }

        @Override
        public List<RawJob> fetch() throws Exception {
            return search(profile.searchTerms());
        }

        @Override public boolean searchable() { return true; }

        @Override
        public List<RawJob> search(List<String> terms) throws Exception {
            List<RawJob> out = new ArrayList<>();
            for (int i = 0; i < terms.size(); i++) {
                String t = terms.get(i);
                out.addAll(pages(SEARCH + "&country=IN&q=" + Http.enc(t), t, INDIA_PAGES));
                if (i < WORLDWIDE_WORDS) out.addAll(pages(SEARCH + "&q=" + Http.enc(t), t, 1));
            }
            return out;
        }

        /** Up to maxPages pages of one search; a short page is the last one. */
        private List<RawJob> pages(String search, String term, int maxPages) throws Exception {
            List<RawJob> out = new ArrayList<>();
            for (int page = 1; page <= maxPages; page++) {
                List<JsonNode> list = Json.list(http.getJson(search + "&page=" + page), "jobs");
                for (JsonNode j : list) out.add(job(j, term));
                Http.pause(pauseMs);
                if (list.size() < PAGE_SIZE) break;
            }
            return out;
        }

        static RawJob job(JsonNode j, String term) {
            List<String> where = Json.list(j, "locationRestrictions").stream()
                    .map(x -> x.isObject() ? Json.str(x, "name") : x.asString("")).filter(w -> !w.isBlank()).toList();
            boolean india = where.stream().anyMatch(w -> w.equalsIgnoreCase("India"));
            String location = where.isEmpty() ? "Remote (worldwide)"
                    : india ? (where.size() == 1 ? "Remote (India)" : "Remote (India + " + (where.size() - 1) + " more countries)")
                    : "Remote (" + String.join(", ", where.subList(0, Math.min(5, where.size()))) + (where.size() > 5 ? " …" : "") + ")";
            Long pub = Json.num(j, "pubDate");
            Long min = Json.num(j, "minSalary"), max = Json.num(j, "maxSalary");
            String currency = Json.str(j, "currency"), period = Json.str(j, "salaryPeriod");
            String salary = min == null || min == 0 ? null
                    : (currency.isBlank() ? "" : currency + " ") + min + (max == null || max == 0 ? "" : "–" + max) + (period.isBlank() ? "" : " / " + period);
            return RawJob.of("himalayas").detail("Himalayas").term(term)
                    .title(Json.str(j, "title").replaceFirst("^#\\d+\\s*[-–]\\s*", ""))
                    .company(Json.str(j, "companyName"))
                    .location(location)
                    .url(Json.firstStr(j, "guid", "applicationLink"))
                    .description(Json.firstStr(j, "description", "excerpt") + " "
                            + String.join(" ", Json.list(j, "categories").stream().map(x -> x.asString("").replace('-', ' ')).toList()))
                    .salary(salary)
                    .posted(pub == null ? Text.parseDate(Json.str(j, "pubDate")) : Text.epoch(pub))   // absurd: no date
                    .remote(true)
                    .build();
        }
    }

    /**
     * Jobicy public API. Terms (https://jobicy.com/jobs-rss-feed): free without a key, also in commercial projects;
     * credit Jobicy as the source and keep the links to its job pages; at most 30 requests a second (a refresh sends
     * a handful). Your skill tags (any place), then the newest engineering jobs open to APAC (India included) and the
     * newest engineering jobs anywhere (the International list).
     */
    @Component
    public static class Jobicy implements JobSource {
        static final String ENGINEERING_APAC = "https://jobicy.com/api/jobs?geo=apac&industry=engineering&count=100";
        static final String ENGINEERING_ANYWHERE = "https://jobicy.com/api/jobs?industry=engineering&count=100";

        private final AppProperties props;
        private final ProfileService profile;
        private final BoardHttp http;

        @Autowired
        public Jobicy(AppProperties props, ProfileService profile) {
            this(props, profile, BoardHttp.INTERNET);
        }

        /** For tests: a fake HTTP (props.politeDelayMs is the pause). */
        Jobicy(AppProperties props, ProfileService profile, BoardHttp http) {
            this.props = props;
            this.profile = profile;
            this.http = http;
        }

        @Override public String name() { return "jobicy"; }
        @Override public String description() { return "Jobicy remote jobs: your skill tags + engineering jobs open to APAC and anywhere (public API)"; }

        @Override
        public List<RawJob> fetch() throws Exception {
            List<RawJob> out = new ArrayList<>(byTags(profile.tags()));
            out.addAll(engineering(ENGINEERING_APAC));
            Http.pause(props.getPoliteDelayMs());
            out.addAll(engineering(ENGINEERING_ANYWHERE));
            return out;
        }

        private List<RawJob> engineering(String url) throws Exception {
            List<RawJob> out = new ArrayList<>();
            for (JsonNode j : Json.list(http.getJson(url), "jobs")) out.add(job(j, null));
            return out;
        }

        @Override public boolean searchable() { return true; }

        /** Jobicy takes single-word tags: "spring boot developer" -> "spring-boot". */
        @Override
        public List<RawJob> search(List<String> terms) throws Exception {
            List<String> tags = new ArrayList<>();
            for (String t : terms) {
                String tag = t.toLowerCase().replace(" developer", "").replace(" engineer", "").trim().replaceAll("[^a-z0-9]+", "-");
                if (!tag.isBlank() && !tags.contains(tag)) tags.add(tag);
            }
            return byTags(tags);
        }

        private List<RawJob> byTags(List<String> tagList) throws Exception {
            List<RawJob> out = new ArrayList<>();
            for (String tag : tagList) {
                JsonNode r = http.getJson("https://jobicy.com/api/v2/remote-jobs?count=50&tag=" + Http.enc(tag));
                for (JsonNode j : Json.list(r, "jobs")) out.add(job(j, tag));
                Http.pause(props.getPoliteDelayMs());
            }
            return out;
        }

        static RawJob job(JsonNode j, String term) {
            return RawJob.of("jobicy").detail("Jobicy")
                    .title(Json.str(j, "jobTitle"))
                    .company(Json.str(j, "companyName"))
                    .location(Json.str(j, "jobGeo"))
                    .url(Json.str(j, "url"))
                    .description(Json.firstStr(j, "jobDescription", "jobExcerpt"))
                    .posted(Text.parseDate(Json.str(j, "pubDate")))
                    .remote(true)
                    .term(term)
                    .build();
        }
    }

    /**
     * 4dayweek.io public API v2: jobs with a shorter or flexible week. Terms (https://4dayweek.io/developers): free
     * without a key, link back to 4dayweek.io (every job links to its page there); at most 60 requests a minute per
     * address. Per search word: jobs in India (office, hybrid or remote) and, for the first few words, remote jobs
     * anywhere (the International list).
     */
    @Component
    public static class FourDayWeek implements JobSource {
        static final String JOBS = "https://4dayweek.io/api/v2/jobs?limit=50&page=1";
        static final long PAUSE_MS = 1100;          // under 60 requests a minute

        private final ProfileService profile;
        private final BoardHttp http;
        private final long pauseMs;

        @Autowired
        public FourDayWeek(ProfileService profile) {
            this(profile, BoardHttp.INTERNET, PAUSE_MS);
        }

        /** For tests: a fake HTTP and no pause. */
        FourDayWeek(ProfileService profile, BoardHttp http, long pauseMs) {
            this.profile = profile;
            this.http = http;
            this.pauseMs = pauseMs;
        }

        @Override public String name() { return "4dayweek"; }
        @Override public String description() { return "4dayweek.io jobs in India, and remote ones anywhere (public API)"; }

        @Override
        public List<RawJob> fetch() throws Exception {
            return search(profile.searchTerms());
        }

        @Override public boolean searchable() { return true; }

        @Override
        public List<RawJob> search(List<String> terms) throws Exception {
            List<RawJob> out = new ArrayList<>();
            for (int i = 0; i < terms.size(); i++) {
                String t = terms.get(i);
                out.addAll(jobs(JOBS + "&country=India&q=" + Http.enc(t), t));
                if (i < WORLDWIDE_WORDS) out.addAll(jobs(JOBS + "&work_arrangement=remote&q=" + Http.enc(t), t));
            }
            return out;
        }

        private List<RawJob> jobs(String url, String term) throws Exception {
            List<RawJob> out = new ArrayList<>();
            for (JsonNode j : Json.list(http.getJson(url), "data")) out.add(job(j, term));
            Http.pause(pauseMs);
            return out;
        }

        static RawJob job(JsonNode j, String term) {
            String arrangement = Json.str(j, "work_arrangement");
            List<String> places = new ArrayList<>();
            for (JsonNode l : Json.list(j, "locations")) {
                String city = Json.str(l, "city"), country = Json.str(l, "country");
                String place = city.isBlank() ? country : city + (country.isBlank() ? "" : ", " + country);
                if (!place.isBlank() && !places.contains(place)) places.add(place);
            }
            String where = String.join(" / ", places.subList(0, Math.min(4, places.size())));
            List<String> tech = new ArrayList<>();
            for (String key : List.of("skills", "stack", "tools"))
                for (JsonNode x : Json.list(j, key)) tech.add(Json.str(x, "name"));
            return RawJob.of("4dayweek").detail("4dayweek.io").term(term)
                    .title(Json.str(j, "title"))
                    .company(Json.str(j.path("company"), "name"))
                    .location(("remote".equalsIgnoreCase(arrangement) ? "Remote" + (where.isBlank() ? "" : " (" + where + ")") : where)
                            + (arrangement.isBlank() || "remote".equalsIgnoreCase(arrangement) ? "" : " · " + arrangement))
                    .url(Json.str(j, "url"))
                    .description(Json.str(j, "description") + (tech.isEmpty() ? "" : " Skills: " + String.join(", ", tech)))
                    .posted(Text.parseDate(Json.str(j, "posted_at")))
                    .remote("remote".equalsIgnoreCase(arrangement))
                    .build();
        }
    }

    /**
     * Working Nomads public feed of the newest remote jobs (development category only): one request per refresh.
     * The board publishes no API terms; its robots.txt (https://www.workingnomads.com/robots.txt) allows every path.
     */
    @Component
    public static class WorkingNomads implements JobSource {
        @Override public String name() { return "workingnomads"; }
        @Override public String description() { return "Working Nomads newest remote development jobs (public feed)"; }

        @Override
        public List<RawJob> fetch() throws Exception {
            JsonNode r = Http.getJson("https://www.workingnomads.com/api/exposed_jobs/");
            List<RawJob> out = new ArrayList<>();
            for (JsonNode j : Json.list(r)) {
                String category = Json.str(j, "category_name");
                if (!category.isBlank() && !category.toLowerCase().matches(".*(develop|engineer|programm|software|qa|test|devops|system).*")) continue;
                out.add(RawJob.of("workingnomads").detail("Working Nomads")
                        .title(Json.str(j, "title"))
                        .company(Json.str(j, "company_name"))
                        .location("Remote (" + (Json.str(j, "location").isBlank() ? "anywhere" : Json.str(j, "location")) + ")")
                        .url(Json.str(j, "url"))
                        .description(Json.str(j, "description") + " " + Json.str(j, "tags"))
                        .posted(Text.parseDate(Json.str(j, "pub_date")))
                        .remote(true)
                        .build());
            }
            return out;
        }
    }

    /**
     * Arbeitnow job board API (https://www.arbeitnow.com/blog/job-board-api): free, no key or sign-up (commercial use
     * only by arrangement). Mostly jobs in Germany and remote jobs: a remote one is always kept, an office job abroad
     * only when its title has the platform's search words (IngestService.worthStoring). Two requests per refresh:
     * the jobs that offer visa sponsorship (for people moving abroad; their text says so), then the newest jobs.
     */
    @Component
    public static class Arbeitnow implements JobSource {
        static final String JOBS = "https://www.arbeitnow.com/api/job-board-api";
        static final String WITH_VISA = JOBS + "?visa_sponsorship=true";
        static final String VISA_NOTE = "Visa sponsorship offered (Arbeitnow).";

        private final AppProperties props;
        private final BoardHttp http;

        @Autowired
        public Arbeitnow(AppProperties props) {
            this(props, BoardHttp.INTERNET);
        }

        /** For tests: a fake HTTP (props.politeDelayMs is the pause). */
        Arbeitnow(AppProperties props, BoardHttp http) {
            this.props = props;
            this.http = http;
        }

        @Override public String name() { return "arbeitnow"; }
        @Override public String description() { return "Arbeitnow job board API: remote jobs, and jobs in Europe (visa sponsorship marked)"; }
        @Override public String termsNote() {
            return "Commercial use only by arrangement with Arbeitnow: ask them, or switch it off, before a paid or public launch.";
        }

        /** The visa ones first: a job in both answers is then stored with its visa note. */
        @Override
        public List<RawJob> fetch() throws Exception {
            List<RawJob> out = new ArrayList<>(read(http.getJson(WITH_VISA), true));
            Http.pause(props.getPoliteDelayMs());
            out.addAll(read(http.getJson(JOBS), false));
            return out;
        }

        static List<RawJob> read(JsonNode r, boolean visa) {
            List<RawJob> out = new ArrayList<>();
            for (JsonNode j : Json.list(r, "data")) {
                Long created = Json.num(j, "created_at");
                boolean remote = Json.bool(j, "remote");
                out.add(RawJob.of("arbeitnow").detail("Arbeitnow")
                        .title(Json.str(j, "title"))
                        .company(Json.str(j, "company_name"))
                        .location(remote ? "Remote (" + Json.str(j, "location") + ")" : Json.str(j, "location"))
                        .url(Json.str(j, "url"))
                        .description(Json.str(j, "description") + (visa ? " " + VISA_NOTE : ""))
                        .posted(Text.epoch(created))     // an absurd number is no date, not a lost read
                        .remote(remote)
                        .build());
            }
            return out;
        }
    }

    /**
     * RemoteJobs.org public API v1 (new source). Terms (https://remotejobs.org/developers/api and
     * https://remotejobs.org/terms): free, no key or sign-up; a visible link back to RemoteJobs.org with the job's
     * application link kept (every job links to its RemoteJobs.org page); under 200 requests an hour per address, and
     * cache the answers. One search per word (newest first, at most 50 jobs), a pause between: a refresh sends at most
     * 10 requests.
     */
    @Component
    public static class RemoteJobsOrg implements JobSource {
        static final String SEARCH = "https://remotejobs.org/api/v1/jobs?sort=recent&limit=50&q=";
        static final long PAUSE_MS = 1500;
        /** At most this many search words per refresh or explore: few requests, and every remote job found is stored. */
        static final int MAX_WORDS = 10;

        private final ProfileService profile;
        private final BoardHttp http;
        private final long pauseMs;

        @Autowired
        public RemoteJobsOrg(ProfileService profile) {
            this(profile, BoardHttp.INTERNET, PAUSE_MS);
        }

        /** For tests: a fake HTTP and no pause. */
        RemoteJobsOrg(ProfileService profile, BoardHttp http, long pauseMs) {
            this.profile = profile;
            this.http = http;
            this.pauseMs = pauseMs;
        }

        @Override public String name() { return "remotejobs"; }
        @Override public String description() { return "RemoteJobs.org remote jobs, worldwide and open to India (public API)"; }

        @Override
        public List<RawJob> fetch() throws Exception {
            return search(profile.searchTerms());
        }

        @Override public boolean searchable() { return true; }

        @Override
        public List<RawJob> search(List<String> terms) throws Exception {
            List<RawJob> out = new ArrayList<>();
            for (String t : terms.subList(0, Math.min(MAX_WORDS, terms.size()))) {
                for (JsonNode j : Json.list(http.getJson(SEARCH + Http.enc(t)), "data")) out.add(job(j, t));
                Http.pause(pauseMs);
            }
            return out;
        }

        static RawJob job(JsonNode j, String term) {
            String arrangement = Json.str(j, "location_normalization", "work_arrangement");
            String location = Json.str(j, "location");
            boolean remote = "remote".equalsIgnoreCase(arrangement)
                    || (arrangement.isBlank() && location.toLowerCase().contains("remote"));
            List<String> countries = Json.list(j, "location_normalization", "allowed_countries").stream()
                    .map(x -> x.asString("").trim()).filter(c -> !c.isBlank()).toList();
            String salary = Json.str(j, "salary_text");
            return RawJob.of("remotejobs").detail("RemoteJobs.org").term(term)
                    .title(Json.str(j, "title"))
                    .company(Json.firstStr(j, "company.name", "company_name"))
                    .location(place(location, countries, remote))
                    .url(Json.firstStr(j, "url", "apply_url"))
                    .description(Json.str(j, "description"))
                    .salary(salary.isBlank() ? null : salary)
                    .posted(Text.parseDate(Json.str(j, "posted_at")))
                    .remote(remote)
                    .build();
        }

        /**
         * The place as the matcher reads it: for a remote job the countries it is open to (ISO codes: "Remote (India)",
         * "Remote (India + 2 more countries)", "Remote (US, CA)"), else the board's own text ("Remote (Worldwide)",
         * "Berlin, Germany"). A bare "Remote" says nothing about who may apply: the matcher treats it as unknown.
         */
        static String place(String location, List<String> countries, boolean remote) {
            if (!remote || countries.isEmpty()) return location.isBlank() && remote ? "Remote" : location;
            if (countries.stream().anyMatch(c -> c.equalsIgnoreCase("IN"))) {
                return countries.size() == 1 ? "Remote (India)" : "Remote (India + " + (countries.size() - 1) + " more countries)";
            }
            return "Remote (" + String.join(", ", countries.subList(0, Math.min(5, countries.size())))
                    + (countries.size() > 5 ? " …" : "") + ")";
        }
    }
}
