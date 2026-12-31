package com.jobhunter.userdata;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.jobhunter.model.JobStatus;
import com.jobhunter.model.ProfileSetting.JobType;
import com.jobhunter.search.SearchText;
import com.jobhunter.service.Regions;
import com.jobhunter.util.Text;

/**
 * The filters of the Jobs page, cleaned up and ready for the page query (JobRepository.pageForUser), which adds one
 * condition for each filter in use.
 *
 * The user's own lists (Saved, Hidden and every application stage) show everything he put there: "Match my skills",
 * the minimum score, "found within" and the India / Remote / International switch are for finding new jobs, so of()
 * switches them off for those lists (a saved job that fits no skill, was found a month ago or is abroad must not
 * vanish from Saved), and only those lists keep showing closed postings. The search text, the Location filter, the
 * Experience and Type filters and the source and company filters still apply: they are what the user is looking for
 * right now.
 *
 * A search (words typed in the search box, see SearchWords) shows every open job that has the words: the minimum
 * score and the date filter are left out, his score only sorts the jobs. A student who searches "java internship"
 * must see every Java internship, not only those that fit his skills or came this week. "Match my skills" applies to
 * a search only when the page asks for it (web/ApiController); the place switch, the Location, Experience, Type,
 * source and company filters are his own choices and still apply.
 *
 * @param status       one list only, or null for any: NEW (jobs the user has not applied to, saved or hidden),
 *                     SAVED or HIDDEN (his saved / hidden jobs), or an application stage (APPLIED ... REJECTED)
 * @param activeOnly   hide the jobs the user hid or was rejected for
 * @param relevantOnly only the jobs that fit the user's skills ("Match my skills")
 * @param since        only jobs first seen at or after this time; ANY_TIME (never null) for no date filter, which
 *                     leaves the date condition out of the page query (repo.JobPageQueryImpl)
 * @param search       the words of the search box, each with every name that finds it (SearchWords); empty for none
 * @param companies    exactly these company names (lower case), or empty for any company
 * @param where        where the jobs are (the India / Remote / region / International switch); ALL for the user's own lists
 * @param locations    the Location filter: "%name%" patterns in lower case, LIKE-escaped, one per name of the city
 *                     (userdata.CityNames: "Bangalore" gives %bengaluru% and %bangalore%); empty for any place
 * @param region       the key of the admin's region when where is REGION ("europe", service.Regions), otherwise null
 * @param experience   the Experience filter (exp=intern, 0-1, 1-3, 3-5, 5-7); ANY for every job
 * @param jobType      the Type filter (type=internship, full_time, contract, part_time); null for every type
 * @param searchDescriptions true (default): the search words are also looked for in the job descriptions; false when
 *                     the search names a company (web.ApiController): then title, company, place and matched skills only
 * @param companyPhrase the whole search text as a LIKE pattern ("%acme tech%"): the jobs of a company of that name
 *                     come first (repo.JobPageQueryImpl.orderBy); null without a search
 */
public record JobFilter(JobStatus status, boolean activeOnly, boolean relevantOnly, int minScore, String source,
                        String foundBy, Instant since, List<SearchWords.Term> search, List<String> companies,
                        boolean newestFirst, Where where, List<String> locations, String region, Experience experience,
                        JobType jobType, boolean searchDescriptions, String companyPhrase) {

    /** The dashboard sends at most this many company names (a count in the Company lists tab). */
    public static final int MAX_COMPANIES = 20;

    /** "Any time" on the Jobs page: no date filter (see since). */
    public static final Instant ANY_TIME = Instant.EPOCH;

    /**
     * Where the jobs are: the switch above the Jobs list. Job.overseas, Job.remote and Job.region tell
     * (service.MatchService decides them from the place when a job is stored).
     */
    public enum Where {
        /** In India, remote and open to India or anyone, or of unknown place: the list as it was before jobs abroad were kept. */
        INDIA,
        /** Remote jobs, whoever they are open to. */
        REMOTE,
        /** Jobs abroad, remote or not ("Berlin", "Remote (US only)"), in one of the admin's regions or not. */
        INTERNATIONAL,
        /** Every job, wherever it is. */
        ALL,
        /** The jobs of one of the admin's regions abroad (service.Regions: Europe, USA, ...); the filter's region names it. */
        REGION;

        /** The lists the switch names by their own word; REGION is named by the region's key instead. */
        private static final List<Where> NAMED = List.of(INDIA, REMOTE, INTERNATIONAL, ALL);

        /**
         * "india", "remote", "international", "all" or the key of one of the admin's regions ("europe"), in any case;
         * nothing means INDIA (the default).
         */
        public static Where of(String text) {
            if (Text.blank(text)) return INDIA;
            for (Where w : NAMED) {
                if (w.name().equalsIgnoreCase(text.trim())) return w;
            }
            if (Regions.byKey(text).isPresent()) return REGION;
            throw new IllegalArgumentException("where must be india, remote, international, all or a region: "
                    + String.join(", ", Regions.keys()));
        }
    }

    /**
     * The Experience filter of the Jobs page: the years a job asks for (Job.expMinYears / expMaxYears, see
     * service.ExperienceClassifier). A job fits a band when somebody inside the band may apply: the fewest years it
     * asks are below the band's top, and the most it asks (if it says) reach the band's bottom. So "0-1" holds the
     * jobs open to freshers (a job asking "1-3 years" is not one), "2-4 years" fits 1-3 and 3-5, "5+ years" fits 5-7
     * and not 3-5. Internships have their own choice and are in no band of years; a job that does not say how many
     * years it asks is in no band either (it shows with "any").
     */
    public enum Experience {
        ANY("any", null, null),
        INTERNSHIP("intern", 0, 0),
        YEARS_0_1("0-1", 0, 1),
        YEARS_1_3("1-3", 1, 3),
        YEARS_3_5("3-5", 3, 5),
        YEARS_5_7("5-7", 5, 7);

        private final String text;
        private final Integer minYears;
        private final Integer maxYears;

        Experience(String text, Integer minYears, Integer maxYears) {
            this.text = text;
            this.minYears = minYears;
            this.maxYears = maxYears;
        }

        /** As the page sends it: "intern", "0-1", ... "any". */
        public String text() { return text; }
        public Integer minYears() { return minYears; }
        public Integer maxYears() { return maxYears; }

        /** "intern", "0-1", "1-3", "3-5", "5-7" or "any"; nothing means ANY. */
        public static Experience of(String typed) {
            if (Text.blank(typed)) return ANY;
            for (Experience e : values()) {
                if (e.text.equalsIgnoreCase(typed.trim())) return e;
            }
            throw new IllegalArgumentException("exp must be intern, 0-1, 1-3, 3-5, 5-7 or any");
        }
    }

    /** The Type filter as the page sends it: "internship", "full_time", "contract", "part_time" ("full-time" too) or "any". */
    static JobType jobTypeOf(String typed) {
        if (Text.blank(typed) || "any".equalsIgnoreCase(typed.trim())) return null;
        String name = typed.trim().replace('-', '_').toUpperCase(Locale.ROOT);
        for (JobType type : JobType.values()) {
            if (type.name().equals(name)) return type;
        }
        throw new IllegalArgumentException("type must be internship, full_time, contract, part_time or any");
    }

    /** The switch as the page sends it back: "india", "remote", "international", "all" or the region's key. */
    public String whereKey() {
        return where == Where.REGION ? region : where.name().toLowerCase(Locale.ROOT);
    }

    /** The Type filter as the page sends it back: "internship", "full_time", ... or "any". */
    public String jobTypeKey() {
        return jobType == null ? "any" : jobType.name().toLowerCase(Locale.ROOT);
    }

    public boolean anyCompany() {
        return companies.isEmpty();
    }

    public boolean anyLocation() {
        return locations.isEmpty();
    }

    public boolean anyTime() {
        return ANY_TIME.equals(since);
    }

    /** True when the user typed words to look for (see the class comment: a search shows every job that has them). */
    public boolean isSearch() {
        return !search.isEmpty();
    }

    /** True when the text has words to look for: a search of only signs or filler words (";", "jobs") is none. */
    public static boolean isSearch(String q) {
        return SearchWords.hasWords(q);
    }

    /**
     * True for every list but the user's own ones: a closed posting (service.ClosedJobService) leaves the job lists at
     * once, but stays in Saved, Hidden and the application stages of whoever put it there.
     */
    public boolean openJobsOnly() {
        return !isOwnList(status);
    }

    /** True for the user's own lists: Saved, Hidden and the application stages (every list but NEW). */
    private static boolean isOwnList(JobStatus list) {
        return list != null && list != JobStatus.NEW;
    }

    /** As the other of(), for the India list (the default of the place switch). */
    public static JobFilter of(String status, int minScore, boolean relevantOnly, String source, String foundBy,
                               Integer days, String q, List<String> company, String sort) {
        return of(status, minScore, relevantOnly, source, foundBy, days, q, company, sort, null);
    }

    /**
     * Reads the filters as the dashboard sends them. For the user's own lists the skill, score, date and place filters
     * are left out, for a search the score and date filters (see the class comment).
     *
     * @param status ACTIVE (default view), ALL, or one list: NEW, SAVED, HIDDEN or an application stage
     * @param days   only jobs first seen in the last N days (null or 0 = any date)
     * @param q      the search box as typed: SearchWords finds its words (a "%" or "_" is a plain character)
     * @param sort   "new" for newest first, anything else for best score first
     * @param where  india (default), remote, international, all or a region's key (see Where)
     */
    public static JobFilter of(String status, int minScore, boolean relevantOnly, String source, String foundBy,
                               Integer days, String q, List<String> company, String sort, String where) {
        boolean active = "ACTIVE".equalsIgnoreCase(status);
        JobStatus one = active || "ALL".equalsIgnoreCase(status) || Text.blank(status)
                ? null : JobStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        boolean ownList = isOwnList(one);
        List<SearchWords.Term> search = SearchWords.termsOf(q);
        boolean everyMatch = ownList || !search.isEmpty();     // no score or date filter (see the class comment)
        boolean skillsOnly = relevantOnly && !ownList;
        int lowestScore = everyMatch ? 0 : Math.max(0, minScore);
        Instant since = everyMatch || days == null || days <= 0 ? ANY_TIME : Instant.now().minus(days, ChronoUnit.DAYS);
        String sourceName = Text.blank(source) ? null : source.trim();
        String foundByTerm = Text.blank(foundBy) ? null : foundBy.trim().toLowerCase(Locale.ROOT);
        Where asked = Where.of(where);                 // a wrong value is refused even where it is not used
        String region = asked == Where.REGION && !ownList ? Regions.byKey(where).map(Regions.Region::key).orElse(null) : null;
        return new JobFilter(one, active, skillsOnly, lowestScore, sourceName, foundByTerm, since, search,
                companyNames(company), "new".equalsIgnoreCase(sort), ownList ? Where.ALL : asked, List.of(),
                region, Experience.ANY, null, true, null);
    }

    /**
     * This filter with the Location filter: the jobs whose place names the typed city by any of its names
     * (CityNames.namesFor). Every list keeps it, the user's own lists too: like the search text it is his explicit
     * choice. A "%" or "_" in the text is a plain character (escaped as for the search box); empty text = any place.
     */
    public JobFilter withLocation(String typed) {
        List<String> patterns = new ArrayList<>();
        for (String name : CityNames.namesFor(typed)) patterns.add("%" + SearchText.escapeLike(name) + "%");
        return new JobFilter(status, activeOnly, relevantOnly, minScore, source, foundBy, since, search, companies,
                newestFirst, where, List.copyOf(patterns), region, experience, jobType, searchDescriptions, companyPhrase);
    }

    /**
     * This filter with the Experience filter (exp=intern, 0-1, 1-3, 3-5, 5-7 or any, see Experience). Every list
     * keeps it, like the Location filter. IllegalArgumentException for any other value.
     */
    public JobFilter withExperience(String exp) {
        return new JobFilter(status, activeOnly, relevantOnly, minScore, source, foundBy, since, search, companies,
                newestFirst, where, locations, region, Experience.of(exp), jobType, searchDescriptions, companyPhrase);
    }

    /**
     * This filter with the Type filter (type=internship, full_time, contract, part_time or any). Every list keeps it,
     * like the Location filter. IllegalArgumentException for any other value.
     */
    public JobFilter withJobType(String type) {
        return new JobFilter(status, activeOnly, relevantOnly, minScore, source, foundBy, since, search, companies,
                newestFirst, where, locations, region, experience, jobTypeOf(type), searchDescriptions, companyPhrase);
    }

    /**
     * This filter with the search words looked for in the job descriptions too (or not). By default a search looks
     * at the title, company, place and matched skills only: a long description names many things the job is not
     * about ("you will mentor interns", "work with Acme Tech's clients").
     */
    public JobFilter withDescriptions(boolean descriptions) {
        return new JobFilter(status, activeOnly, relevantOnly, minScore, source, foundBy, since, search, companies,
                newestFirst, where, locations, region, experience, jobType, descriptions, companyPhrase);
    }

    /**
     * This filter with the whole search text as a company name ("Acme Tech" gives "%acme tech%", LIKE-escaped, one
     * space between words): the jobs of a company with that name come first. Shorter than 3 characters: none.
     */
    public JobFilter withCompanyPhrase(String typed) {
        String phrase = companyPhraseOf(typed);
        String pattern = phrase == null ? null : "%" + SearchText.escapeLike(phrase) + "%";
        return new JobFilter(status, activeOnly, relevantOnly, minScore, source, foundBy, since, search, companies,
                newestFirst, where, locations, region, experience, jobType, searchDescriptions, pattern);
    }

    /** A company named in the search box has at least this many characters ("hp" is not one, "ibm" is). */
    private static final int MIN_COMPANY_PHRASE = 3;

    /** "  Acme   Tech " gives "acme tech"; null for a text of fewer than 3 characters or without a search word. */
    public static String companyPhraseOf(String typed) {
        if (Text.blank(typed) || !isSearch(typed)) return null;
        String phrase = typed.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        return phrase.length() < MIN_COMPANY_PHRASE ? null : phrase;
    }

    private static List<String> companyNames(List<String> company) {
        List<String> names = new ArrayList<>();
        if (company == null) return names;
        for (String c : company) {
            if (Text.blank(c)) continue;
            String name = c.trim().toLowerCase(Locale.ROOT);
            if (!names.contains(name) && names.size() < MAX_COMPANIES) names.add(name);
        }
        return names;
    }
}
