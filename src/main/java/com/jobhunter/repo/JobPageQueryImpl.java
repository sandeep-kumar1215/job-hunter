package com.jobhunter.repo;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.support.PageableExecutionUtils;

import com.jobhunter.model.JobStatus;
import com.jobhunter.model.ProfileSetting;
import com.jobhunter.search.SearchText;
import com.jobhunter.service.SearchTextBackfill;
import com.jobhunter.util.Text;
import com.jobhunter.userdata.JobFilter;
import com.jobhunter.userdata.JobRow;
import com.jobhunter.userdata.SearchWords;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import jakarta.persistence.TypedQuery;

/**
 * Builds the Jobs page query from the filters the user switched on: one condition per filter in use, nothing for the
 * others. The shared jobs are joined with the user's own score (JobMatch) and state (UserJob: stage, saved, hidden);
 * no row means score 0 / NEW, not saved, not hidden.
 *
 * Why not one fixed query with "(:x is null or ...)" for every filter? PostgreSQL keeps the plan of a statement that
 * runs often and, after five runs, switches to one plan for any value. With a dozen optional conditions that plan
 * guesses that almost no job matches and picks a slow way to join (measured: about twice as slow with 5,000 jobs).
 * A query with only the filters in use is planned well by H2 and PostgreSQL alike.
 *
 * Spring Data finds this class by its name (interface name + "Impl") and adds its method to JobRepository.
 */
class JobPageQueryImpl implements JobPageQuery {

    /** The jobs with this user's score and status; conditionsFor() adds the WHERE part. */
    private static final String FROM = """
             from Job j
             left join JobMatch m on m.jobId = j.id and m.userId = :userId
             left join UserJob u on u.jobId = j.id and u.userId = :userId
            """;
    private static final String SELECT_ROWS = "select new com.jobhunter.userdata.JobRow(j, m, u)";
    private static final String SELECT_COUNT = "select count(j)";
    /**
     * "Match my skills" in the lists that show jobs abroad (Remote, International, All). A job abroad is never relevant
     * (service.MatchService: it must not fill everybody's matches and alerts), so there it counts when it names one of
     * the user's skills; his minimum score still applies. A job he has no score row for names none of his skills.
     */
    private static final String RELEVANT_OR_ABROAD_WITH_SKILLS =
            "(m.relevant = true or (j.overseas = true and m.matchedSkills <> ''))";
    /** The Location filter's parameters: location0, location1, ... one per name of the city (addLocationCondition). */
    private static final String LOCATION_PARAMETER = "location";
    /** No user id: the joins with a user's score and state then find nothing (countOpenForSearch). */
    private static final Long NOBODY = -1L;

    /** The search's parameters: word0a0, word0w0, word1p0, ... per word and name (addSearchCondition). */
    private static final String SEARCH_PARAMETER = "word";
    private static final String TITLE = "j.title";
    private static final String DESCRIPTION = "j.description";
    private static final String COMPANY = "j.company";
    /** The whole search text as a company name (JobFilter.companyPhrase), for the order. */
    private static final String COMPANY_PHRASE = "companyPhrase";
    /** The texts a search word is looked for in, the most telling first; the long description comes last. */
    private static final List<String> SEARCHED_TEXTS = List.of(TITLE, COMPANY, "j.location", "m.matchedSkills", DESCRIPTION);
    /** The texts a city's names are looked for in (SearchWords.Term.places). */
    private static final List<String> PLACE_TEXTS = List.of(TITLE, COMPANY, "j.location");
    /** A space for each of SearchWords.SEPARATORS: translate() turns each sign into the space at its place. */
    private static final String SEPARATOR_SPACES = " ".repeat(SearchWords.SEPARATORS.length());
    /**
     * A whole word of the description: no letter or digit right before or after it. One regular expression per name
     * ("(^|[^a-z0-9])intern([^a-z0-9]|$)"), the same in PostgreSQL and H2: one pass over each description the trigram
     * index found, where 55 LIKE patterns took about 8 s on 15,000 jobs (measured 2026-12-29).
     */
    private static final String NOT_A_LETTER_BEFORE = "(^|[^a-z0-9])";
    private static final String NOT_A_LETTER_AFTER = "([^a-z0-9]|$)";
    /** The signs a regular expression treats as rules: a name's own sign ("c++", ".net") gets a backslash. */
    private static final String REGEX_SIGNS = "\\.^$|?*+()[]{}-";
    /**
     * Search words that name a kind of job rather than a word of the posting: they also find the jobs the app
     * classified so (service.JobTypeClassifier), whatever their title says. "intern" finds every internship; a
     * senior job whose description only says "you will mentor interns" is no longer one of them.
     */
    private static final java.util.Set<String> INTERNSHIP_WORDS = java.util.Set.of("intern", "interns", "internship",
            "internships", "trainee", "trainees", "apprentice", "apprenticeship");
    /** Title words of a job for experienced people (fixed words, part of the query text: never what was typed). */
    private static final List<String> SENIOR_TITLE_WORDS = List.of("senior", "sr", "lead", "principal", "staff",
            "manager", "head", "director", "architect", "vp");
    private static final java.util.Set<String> FRESHER_WORDS = java.util.Set.of("fresher", "freshers", "entry level",
            "fresh graduate", "fresh graduates");

    @PersistenceContext
    private EntityManager em;

    @Override
    public Page<JobRow> pageForUser(Long userId, JobFilter filter, Pageable pageable) {
        Conditions where = conditionsFor(userId, filter);
        TypedQuery<JobRow> rows = em.createQuery(SELECT_ROWS + FROM + where.text() + orderBy(filter, where), JobRow.class);
        where.bindTo(rows);
        // Only the order uses the company named by the search (the count query has no order, so no such parameter)
        if (companyFirst(filter)) rows.setParameter(COMPANY_PHRASE, filter.companyPhrase());
        if (pageable.isPaged()) {
            rows.setFirstResult((int) pageable.getOffset());
            rows.setMaxResults(pageable.getPageSize());
        }
        List<JobRow> content = rows.getResultList();
        // Spring's helper runs the count only when the rows cannot tell the total (e.g. a full first page)
        return PageableExecutionUtils.getPage(content, pageable, () -> count(where));
    }

    private long count(Conditions where) {
        TypedQuery<Long> total = em.createQuery(SELECT_COUNT + FROM + where.text(), Long.class);
        where.bindTo(total);
        return total.getSingleResult();
    }

    /**
     * The search's words in every open job of every place, as nobody in particular sees them: no user (the joins find
     * no score or state, so a private application job never counts), any list, any date.
     */
    @Override
    public long countOpenForSearch(String typed) {
        JobFilter everyOpenJob = JobFilter.of("ALL", 0, false, null, null, null, typed, null, "score", "all");
        if (!everyOpenJob.isSearch()) return 0;
        return count(conditionsFor(NOBODY, everyOpenJob));
    }

    /** True when an open job's company has this name inside ("%acme tech%", JobFilter.withCompanyPhrase). */
    @Override
    public boolean anyOpenJobAtCompany(String companyPattern) {
        if (companyPattern == null) return false;
        List<Long> found = em.createQuery("select j.id from Job j where j.closedAt is null and lower(j.company) like "
                        + ":name escape '\\'", Long.class)
                .setParameter("name", companyPattern).setMaxResults(1).getResultList();
        return !found.isEmpty();
    }

    /** The page's own conditions and "first seen after": the jobs a saved search has not shown yet. */
    @Override
    public long countNewForUser(Long userId, JobFilter filter, Instant seenAfter) {
        Conditions where = conditionsFor(userId, filter);
        where.add("j.firstSeen > :seenAfter", "seenAfter", seenAfter);
        return count(where);
    }

    /**
     * Best score first (default) or newest first; a search puts the jobs that have its words in their title first
     * (the more words, the higher), then sorts by score or date. When a filter needs a score, every row has one, so
     * the plain score column is used: the database can then read the best scores straight from the (user, score)
     * index of job_match and stop after one page. Otherwise a job without a score row counts as 0.
     */
    private static String orderBy(JobFilter f, Conditions where) {
        boolean everyRowHasAScore = f.relevantOnly() || f.minScore() > 0;
        String score = everyRowHasAScore ? "m.score" : "coalesce(m.score, 0)";
        String titleFirst = where.hasTitleTests() ? where.titleRank() + " desc, " : "";
        // Searching "Acme Tech": the jobs of Acme Tech before every other job that has the words
        if (companyFirst(f)) {
            titleFirst = "case when lower(j.company) like :" + COMPANY_PHRASE + " escape '\\' then 0 else 1 end, " + titleFirst;
        }
        // With a band of years chosen, the jobs that state fitting years come before those that state none
        if (isYearsBand(f.experience())) titleFirst += "case when j.expMinYears is null then 1 else 0 end, ";
        if (f.newestFirst()) return " order by " + titleFirst + "j.firstSeen desc, " + score + " desc, j.id desc";
        return " order by " + titleFirst + score + " desc, j.firstSeen desc, j.id desc";
    }

    /** True when a search's whole text may be a company's name: its jobs come first (orderBy). */
    private static boolean companyFirst(JobFilter f) {
        return f.isSearch() && f.companyPhrase() != null;
    }

    /** True for the Experience choices that are a band of years (not Any, not Internship). */
    private static boolean isYearsBand(JobFilter.Experience band) {
        return band != JobFilter.Experience.ANY && band != JobFilter.Experience.INTERNSHIP;
    }

    /** The WHERE part: one condition per filter in use (JobFilter has already cleaned the values up). */
    private static Conditions conditionsFor(Long userId, JobFilter f) {
        Conditions c = new Conditions(userId);
        // A job made from somebody's application e-mail ("Application at Acme") is listed only for that person
        c.add("(j.source <> 'email:application' or u.id is not null)");
        if (f.status() != null) addListCondition(c, f.status());
        if (f.activeOnly()) c.add("(u.status is null or (u.hidden = false and u.status <> com.jobhunter.model.JobStatus.REJECTED))");
        // A closed posting leaves every job list at once (service.ClosedJobService); the user's own lists (saved,
        // hidden, application stages) keep showing it
        if (f.openJobsOnly()) c.add("j.closedAt is null");
        addPlaceCondition(c, f);
        if (f.relevantOnly()) c.add(f.where() == JobFilter.Where.INDIA ? "m.relevant = true" : RELEVANT_OR_ABROAD_WITH_SKILLS);
        if (f.experience() != JobFilter.Experience.ANY) addExperienceCondition(c, f.experience());
        if (f.jobType() != null) c.add("j.jobType = :jobType", "jobType", f.jobType());
        // Scores are 0-100, so a minimum of 0 needs no condition. The plain column (no coalesce around it) lets the
        // database use the (user, score) index; a job without a score row fails the test, as a score of 0 would.
        if (f.minScore() > 0) c.add("m.score >= :minScore", "minScore", f.minScore());
        if (f.source() != null) c.add("j.source = :source", "source", f.source());
        if (f.foundBy() != null) c.add("lower(j.foundBy) = :foundBy", "foundBy", f.foundBy());
        if (!f.anyCompany()) c.add("lower(j.company) in :companies", "companies", f.companies());
        if (!f.anyLocation()) addLocationCondition(c, f.locations());
        if (!f.anyTime()) c.add("j.firstSeen >= :since", "since", f.since());
        if (f.isSearch()) addSearchCondition(c, f.search(), f.searchDescriptions());
        return c;
    }

    /**
     * The India / Remote / region / International switch (JobFilter.Where). India is the list as it was before jobs
     * abroad were kept: every job that is not clearly abroad (Job.overseas false, or null for an unknown place and for
     * the jobs stored before that column existed). No parameters, so the default view's query has none. A region is
     * one of the admin's regions abroad (Job.region, service.Regions); International is every job abroad.
     */
    private static void addPlaceCondition(Conditions c, JobFilter f) {
        switch (f.where()) {
            case INDIA -> c.add("(j.overseas is null or j.overseas = false)");
            case REMOTE -> c.add("j.remote = true");
            case REGION -> c.add("j.region = :region", "region", f.region());
            case INTERNATIONAL -> c.add("j.overseas = true");
            case ALL -> { }                    // every place: no condition
        }
    }

    /**
     * The Experience filter (JobFilter.Experience): internships, or the jobs somebody inside the band may apply for:
     * the fewest years asked are below the band's top, the most (no upper end = any) reach its bottom
     * (Job.expMinYears / expMaxYears). Internships ask for no years: they are in the Fresher (0-1) band, so "Fresher"
     * with the job type "Internship" finds them, and in no other band. A job that does not say how many years
     * it asks (expMinYears null) is in EVERY band: many postings never state it, and a student must not miss them;
     * orderBy lists them after the jobs that clearly fit the band, and the page labels them "Experience not stated".
     */
    private static void addExperienceCondition(Conditions c, JobFilter.Experience band) {
        if (band == JobFilter.Experience.INTERNSHIP) {
            c.add("j.jobType = :internship", "internship", ProfileSetting.JobType.INTERNSHIP);
            return;
        }
        String years = "(j.expMinYears is null or (j.expMinYears < :bandMax and (j.expMaxYears is null or j.expMaxYears >= :bandMin)))";
        c.bind("bandMax", band.maxYears());
        c.bind("bandMin", band.minYears());
        if (band == JobFilter.Experience.YEARS_0_1) {
            c.add(years);
            return;
        }
        c.add(years + " and (j.jobType is null or j.jobType <> :notInternship)");
        c.bind("notInternship", ProfileSetting.JobType.INTERNSHIP);
    }

    /**
     * The Location filter: the job's place names the city by any of its names, e.g. for Bengaluru
     * "(lower(j.location) like :location0 escape '\' or lower(j.location) like :location1 escape '\')" with
     * %bengaluru% and %bangalore%. The names are parameters, escaped by JobFilter.withLocation: only their number
     * shapes the query text, never what the user typed.
     */
    private static void addLocationCondition(Conditions c, List<String> patterns) {
        List<String> anyName = new ArrayList<>();
        for (int i = 0; i < patterns.size(); i++) {
            String parameter = LOCATION_PARAMETER + i;
            anyName.add("lower(j.location) like :" + parameter + " escape '\\'");
            c.bind(parameter, patterns.get(i));
        }
        c.add("(" + String.join(" or ", anyName) + ")");
    }

    // ------------------------------------------------------------------ the search box

    /**
     * The search box (userdata.SearchWords): every word must be found, each by one of its names in one of the job's
     * texts: "(lower(j.title) like :word0a0 escape '\' or ... or lower(j.description) like :word0a0 escape '\') and
     * (... :word1a0 ...)". A short name must be a whole word of the title, company, place or matched skills, a city's
     * names are looked for in the place, title and company (see SearchWords). The names are LIKE-escaped parameters:
     * only their number shapes the query text, never what the user typed. Each word's title tests are kept for the
     * order (Conditions.titleRank).
     * Once PostgreSQL has its trigram index on the descriptions (JobTextIndexes.ready), a word's description tests
     * go into a subquery of their own, "j.id in (select t0.id from Job t0 where lower(t0.description) like ...)",
     * which the index answers without reading every description (inside the OR with the other texts it could not).
     * <p>
     * A name of 4 to 6 characters (SearchWords.Term.descriptionWords) must be a whole word of the description too.
     * Its test is "(lower(j.description) like '%intern%' and (lower(j.description) like '% intern %' or ... like
     * '%(intern)%' ...))": the first part alone is what the trigram index answers (one index scan per name), the
     * word-boundary patterns (BEFORE_WORD x AFTER_WORD, and the start and end of the text) then check only the
     * descriptions it found. No translate() over the description, which no index could answer.
     */
    private static void addSearchCondition(Conditions c, List<SearchWords.Term> terms, boolean descriptions) {
        boolean descriptionIndex = JobTextIndexes.ready();
        for (int i = 0; i < terms.size(); i++) {
            String prefix = SEARCH_PARAMETER + i;
            SearchWords.Term term = terms.get(i);
            List<String> anywhere = c.bindEach(prefix + "a", patternsInside(term.anywhere()));
            List<String> wholeWords = c.bindEach(prefix + "w", patternsAlone(term.wholeWords()));
            List<String> places = c.bindEach(prefix + "p", patternsInside(term.places()));
            // The description's own words (lower(...) and a regular expression) only until Job.searchText is filled
            boolean readDescriptions = descriptions && !SearchTextBackfill.done();
            List<WordInDescription> descriptionWords = readDescriptions
                    ? bindDescriptionWords(c, prefix + "d", term.descriptionWords()) : List.of();
            List<String> tests = new ArrayList<>();
            List<String> rankTests = new ArrayList<>();
            for (String text : SEARCHED_TEXTS) {
                if (text.equals(DESCRIPTION)) continue;                     // below
                List<String> testsOfText = wordTests(text, anywhere, wholeWords, descriptionWords, places);
                if (testsOfText.isEmpty()) continue;
                if (text.equals(TITLE) || text.equals(COMPANY)) rankTests.addAll(testsOfText);
                tests.addAll(testsOfText);
            }
            // The word in the title or the company name puts the job higher: one point per word, wherever of the two
            if (!rankTests.isEmpty()) c.addTitleTest("(" + String.join(" or ", rankTests) + ")");
            // The description, unless the search names a company (web.ApiController)
            if (descriptions) {
                List<String> found = SearchTextBackfill.done() ? searchTextTests(c, i, prefix, term)
                        : descriptionTests(i, anywhere, descriptionWords, descriptionIndex);
                if (!found.isEmpty()) {
                    String inDescription = "(" + String.join(" or ", found) + ")";
                    tests.add(isKindOfJob(term) ? "(" + inDescription + " and " + notExperienced() + ")" : inDescription);
                }
            }
            addJobKindTests(c, prefix, term, tests);
            c.add("(" + String.join(" or ", tests) + ")");
        }
    }

    /**
     * The word in the description, through Job.searchText (its words in lower case between single spaces): a name of
     * 7 characters or more anywhere ("%internship%"), a name of 4 to 6 as a whole word ("% intern %"); shorter names
     * are not looked for in the description at all. A name gets the same treatment as the text (Text.norm:
     * "node.js" is "node js"). Through a subquery once the trigram index of searchText is ready, which it answers.
     * A word that names a kind of job (intern, fresher) counts there only in a job that is not clearly experienced
     * (notExperienced): "Graduate Engineer · a paid internship" is found by "intern", "Senior Java Developer · you
     * will mentor our interns" is not.
     */
    private static List<String> searchTextTests(Conditions c, int i, String prefix, SearchWords.Term term) {
        List<String> patterns = new ArrayList<>();
        for (String name : term.anywhere()) addPattern(patterns, "%", Text.norm(name), "%");
        for (String name : term.descriptionWords()) addPattern(patterns, "% ", Text.norm(name), " %");
        if (patterns.isEmpty()) return List.of();
        List<String> parameters = c.bindEach(prefix + "s", patterns);
        String alias = "t" + i;
        String text = JobTextIndexes.searchTextReady() ? alias + ".searchText" : "j.searchText";
        List<String> likes = new ArrayList<>();
        for (String parameter : parameters) likes.add(like(text, parameter));
        String test = String.join(" or ", likes);
        if (!JobTextIndexes.searchTextReady()) return List.of(test);
        return List.of("j.id in (select " + alias + ".id from Job " + alias + " where " + test + ")");
    }

    private static void addPattern(List<String> patterns, String before, String words, String after) {
        if (words.isEmpty()) return;
        String pattern = before + SearchText.escapeLike(words) + after;
        if (!patterns.contains(pattern)) patterns.add(pattern);
    }

    /**
     * The word in the description itself, until Job.searchText is filled (SearchTextBackfill): lower(description)
     * and, for a whole word, a regular expression, through the description's trigram index once it is ready.
     */
    private static List<String> descriptionTests(int i, List<String> anywhere, List<WordInDescription> descriptionWords,
                                                 boolean descriptionIndex) {
        if (descriptionIndex) {
            if (anywhere.isEmpty() && descriptionWords.isEmpty()) return List.of();
            return List.of(inDescriptions("t" + i, anywhere, descriptionWords));
        }
        return wordTests(DESCRIPTION, anywhere, List.of(), descriptionWords, List.of());
    }

    /**
     * A job that is not clearly for experienced people: it asks at most 1 year (or does not say) and its title has
     * none of the SENIOR_TITLE_WORDS (whole words, as for the short search names).
     */
    private static String notExperienced() {
        List<String> tests = new ArrayList<>();
        tests.add("(j.expMinYears is null or j.expMinYears <= 1)");
        for (String word : SENIOR_TITLE_WORDS) tests.add(wordsOf(TITLE) + " not like '% " + word + " %'");
        return "(" + String.join(" and ", tests) + ")";
    }

    /**
     * The parameters of one whole word of the description: inside ("%intern%", the test the index answers) and
     * alone (the word-boundary patterns that check what it found).
     */
    private record WordInDescription(String inside, String alone) {

        /** "(lower(j.description) like :word0d0 escape '\' and regexp_like(lower(j.description), :word0d0b) = true)". */
        String test(String description) {
            return "(" + like(description, inside) + " and function('regexp_like', " + description + ", :" + alone
                    + ") = true)";
        }
    }

    /**
     * A word that names a kind of job (INTERNSHIP_WORDS, FRESHER_WORDS) also finds the jobs of that kind, by the
     * app's own classification: an internship whose title says "Summer Analyst" is found by "internship".
     */
    private static void addJobKindTests(Conditions c, String prefix, SearchWords.Term term, List<String> tests) {
        List<String> names = namesOf(term);
        if (names.stream().anyMatch(INTERNSHIP_WORDS::contains)) {
            c.bind(prefix + "kind", ProfileSetting.JobType.INTERNSHIP);
            tests.add("j.jobType = :" + prefix + "kind");
        } else if (names.stream().anyMatch(FRESHER_WORDS::contains)) {
            tests.add("(j.expMinYears = 0 and coalesce(j.expMaxYears, 0) <= 1)");
        }
    }

    /** True for a search word that names a kind of job (INTERNSHIP_WORDS, FRESHER_WORDS) by any of its names. */
    private static boolean isKindOfJob(SearchWords.Term term) {
        return namesOf(term).stream().anyMatch(name -> INTERNSHIP_WORDS.contains(name) || FRESHER_WORDS.contains(name));
    }

    private static List<String> namesOf(SearchWords.Term term) {
        List<String> names = new ArrayList<>(term.anywhere());
        names.addAll(term.wholeWords());
        names.add(term.typed());
        return names;
    }

    /** Binds each name's patterns (patternsAsWord) as word0d0, word0d0b0, word0d0b1, ... */
    private static List<WordInDescription> bindDescriptionWords(Conditions c, String prefix, List<String> names) {
        List<WordInDescription> words = new ArrayList<>();
        for (int k = 0; k < names.size(); k++) {
            String inside = prefix + k;
            c.bind(inside, "%" + SearchText.escapeLike(names.get(k)) + "%");
            c.bind(inside + "b", wordRegex(names.get(k)));
            words.add(new WordInDescription(inside, inside + "b"));
        }
        return words;
    }

    /**
     * "j.id in (select t0.id from Job t0 where lower(t0.description) like :word0a0 escape '\' or ...)", with the
     * whole-word tests (WordInDescription) among them.
     */
    private static String inDescriptions(String alias, List<String> anywhere, List<WordInDescription> words) {
        String description = "lower(" + alias + ".description)";
        List<String> tests = new ArrayList<>();
        for (String parameter : anywhere) tests.add(like(description, parameter));
        for (WordInDescription word : words) tests.add(word.test(description));
        return "j.id in (select " + alias + ".id from Job " + alias + " where " + String.join(" or ", tests) + ")";
    }

    /**
     * The tests of one word in one of the job's texts: a short or medium name as a whole word (outside the
     * description; in it only the medium ones, WordInDescription), a city only in its place texts.
     */
    private static List<String> wordTests(String text, List<String> anywhere, List<String> wholeWords,
                                          List<WordInDescription> descriptionWords, List<String> places) {
        List<String> tests = new ArrayList<>();
        for (String parameter : anywhere) tests.add(like("lower(" + text + ")", parameter));
        if (text.equals(DESCRIPTION)) {
            for (WordInDescription word : descriptionWords) tests.add(word.test("lower(" + text + ")"));
        } else {
            for (String parameter : wholeWords) tests.add(like(wordsOf(text), parameter));
        }
        if (PLACE_TEXTS.contains(text)) {
            for (String parameter : places) tests.add(like("lower(" + text + ")", parameter));
        }
        return tests;
    }

    private static String like(String expression, String parameter) {
        return expression + " like :" + parameter + " escape '\\'";
    }

    /**
     * A text with a space at both ends and its separating signs as spaces, for the whole-word test of a short name:
     * "AI/ML Engineer" becomes " ai ml engineer ", which is "like '% ai %'". translate() is the same in H2 and PostgreSQL.
     */
    private static String wordsOf(String text) {
        return "concat(' ', translate(lower(" + text + "), '" + SearchWords.SEPARATORS + "', '" + SEPARATOR_SPACES + "'), ' ')";
    }

    /** "%name%": the name anywhere in the text, its "%" and "_" plain characters. */
    private static List<String> patternsInside(List<String> names) {
        List<String> patterns = new ArrayList<>();
        for (String name : names) patterns.add("%" + SearchText.escapeLike(name) + "%");
        return patterns;
    }

    /** A whole word of the description as a regular expression: "(^|[^a-z0-9])c\\+\\+([^a-z0-9]|$)" for c++. */
    static String wordRegex(String name) {
        StringBuilder word = new StringBuilder();
        for (char sign : name.toCharArray()) {
            if (REGEX_SIGNS.indexOf(sign) >= 0) word.append('\\');
            word.append(sign);
        }
        return NOT_A_LETTER_BEFORE + word + NOT_A_LETTER_AFTER;
    }

    /** "% name %": the name as a whole word, its separating signs written as spaces like the text's (wordsOf). */
    private static List<String> patternsAlone(List<String> names) {
        List<String> patterns = new ArrayList<>();
        for (String name : names) patterns.add("% " + SearchText.escapeLike(SearchWords.wholeWordForm(name)) + " %");
        return patterns;
    }

    /**
     * One of the user's lists. Saved and Hidden are his two flags (whatever the stage); NEW is every job he has not
     * applied to, saved or hidden; any other value is one application stage. No UserJob row = NEW, not saved, not hidden.
     */
    private static void addListCondition(Conditions c, JobStatus list) {
        switch (list) {
            case SAVED -> c.add("u.saved = true");
            case HIDDEN -> c.add("u.hidden = true");
            case NEW -> c.add("(u.status is null or (u.status = com.jobhunter.model.JobStatus.NEW"
                    + " and u.saved = false and u.hidden = false))");
            default -> c.add("u.status = :status", "status", list);
        }
    }

    /** The WHERE text and its parameter values, collected together so they always match; and the search's title tests. */
    private static final class Conditions {

        private final StringBuilder text = new StringBuilder();
        private final Map<String, Object> parameters = new LinkedHashMap<>();
        private final List<String> titleTests = new ArrayList<>();

        Conditions(Long userId) {
            parameters.put("userId", userId);      // the joins use it
        }

        void add(String condition) {
            text.append(text.isEmpty() ? " where " : " and ").append(condition);
        }

        void add(String condition, String parameter, Object value) {
            add(condition);
            bind(parameter, value);
        }

        /** A parameter of a condition that uses several (the Location filter, the search). */
        void bind(String parameter, Object value) {
            parameters.put(parameter, value);
        }

        /** Binds each value as prefix0, prefix1, ... and returns those names. */
        List<String> bindEach(String prefix, List<String> values) {
            List<String> names = new ArrayList<>();
            for (int i = 0; i < values.size(); i++) {
                names.add(prefix + i);
                bind(prefix + i, values.get(i));
            }
            return names;
        }

        /** One search word's test of the title (its parameters are bound for the WHERE already). */
        void addTitleTest(String test) {
            titleTests.add(test);
        }

        boolean hasTitleTests() {
            return !titleTests.isEmpty();
        }

        /** How many of the search's words the title has: "case when (...) then 1 else 0 end + ...". */
        String titleRank() {
            List<String> points = new ArrayList<>();
            for (String test : titleTests) points.add("case when " + test + " then 1 else 0 end");
            return "(" + String.join(" + ", points) + ")";
        }

        String text() {
            return text.toString();
        }

        void bindTo(Query query) {
            for (Map.Entry<String, Object> p : parameters.entrySet()) query.setParameter(p.getKey(), p.getValue());
        }
    }
}
