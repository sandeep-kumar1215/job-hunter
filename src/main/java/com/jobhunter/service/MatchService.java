package com.jobhunter.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.jobhunter.config.AppProperties;
import com.jobhunter.model.Job;
import com.jobhunter.model.ProfileSetting;
import com.jobhunter.model.ProfileSetting.ExperienceLevel;
import com.jobhunter.model.ProfileSetting.JobType;
import com.jobhunter.model.Skill;
import com.jobhunter.repo.ProfileSettingRepository;
import com.jobhunter.repo.SkillRepository;
import com.jobhunter.source.RawJob;
import com.jobhunter.userdata.CityNames;
import com.jobhunter.util.Text;

/**
 * Rule-based relevance scoring (no AI), personal for every user. A job's score (0-100) adds up:
 * <ul>
 *   <li>title: +30 when it names one of your target roles or core skills, +12 for a weaker role word, -15 otherwise;
 *       -10 for a "Senior" title below mid level; -15 when it names a technology that is not yours</li>
 *   <li>skills: the points of your skills found in it (one in the title counts 1.5 times), at most 40</li>
 *   <li>experience: +15 when the years asked fit your range, -5 for one year more, -35 for more than that,
 *       -10 when it asks fewer years than the level you chose</li>
 *   <li>place: +10 India, +5 remote from anywhere; +5 when posted in the last 3 days</li>
 *   <li>your wishes: +10 an internship you want, +5 a contract or part-time job you want, +5 a degree you have</li>
 * </ul>
 * A job is relevant ("Match my skills") when its title is not excluded, its place is allowed, it scores at least
 * store-min-score, and it shows evidence: one of your skills, or one of your roles without a stack that is not yours.
 * application.yml's title lists are the admin's developer profile. A user without target roles gets them (title-include,
 * title-generic and title-exclude; his own words to avoid are added to title-exclude), so the admin scores exactly as
 * before. A user who names his own roles chose his field: only his own words to avoid leave titles out (the developer
 * list would hide a recruiter's "Technical Recruiter"). A role fits a title that has all its words, in any order
 * ("Mechanical Engineer" fits "Engineer - Mechanical"). Rules are built per user, cached, and forgotten when he changes
 * his skills or preferences. Where a job is (India, remote, abroad: see place) is global; India's places are
 * application.yml's india-places and the cities of the Location filter (Admin → Settings → Cities). A job abroad is
 * relevant only for a user who picked its region under "Where I want to work" (service.Regions: Europe, USA, ...);
 * for everybody else it stays out of the matches, counts and alerts. It is scored like any other job (no points for
 * India) and shows when the user picks Remote, a region, International or All on the Jobs page (repo.JobPageQueryImpl).
 */
@Service
public class MatchService {

    /** Jobs a person added (paste, Telegram bot, an application from an e-mail) are always kept, whatever their score. */
    public static final Set<String> MANUAL_SOURCES = Set.of("paste", "telegram-bot", "email:application");
    /**
     * Names of one technology. A user who has one of them has them all: "SFDC" in a title is no other stack for a user
     * who wrote "Salesforce", nor "Java" for one who wrote "Spring Boot" (on normalised text ".NET" reads "net").
     */
    private static final List<Set<String>> SAME_STACK = List.of(
            Set.of("salesforce", "sfdc", "apex", "lwc", "lightning web component", "lightning web components", "soql"),
            Set.of("java", "spring", "spring boot"),
            Set.of("node", "nodejs", "node js"),
            Set.of("net", "c#", "asp net"));
    /** The words of an internship title. application.yml lists them under title-exclude; the internship rule decides. */
    public static final Set<String> INTERNSHIP_WORDS = Set.of("intern", "internship");
    /**
     * The senior posts of application.yml's title-exclude list. The admin is junior, so his list leaves them out; from
     * mid level up they stay in and the years a posting asks decide (a senior developer wants "Lead Java Developer").
     */
    public static final Set<String> SENIOR_POST_WORDS = Set.of("lead", "principal", "architect", "staff engineer",
            "staff software", "manager", "director", "head of", "vice president", "vp");

    // Points of the score (see the class comment)
    private static final int TITLE_FIT_POINTS = 30;
    private static final int TITLE_WORD_POINTS = 12;
    private static final int TITLE_MISS_PENALTY = 15;
    private static final int SENIOR_TITLE_PENALTY = 10;
    private static final int OTHER_STACK_PENALTY = 15;
    private static final int MAX_SKILL_POINTS = 40;
    /** Without a core skill, generic skills (SQL, Docker, REST) are weak evidence and count at most this. */
    private static final int WEAK_SKILL_POINTS = 8;
    private static final int MIN_SKILL_WEIGHT = 1;
    private static final int MAX_SKILL_WEIGHT = 25;
    /** A job found by a search for a title that fits, when its text names none of your skills. */
    private static final int SEARCH_HIT_POINTS = 5;
    private static final int EXPERIENCE_FIT_POINTS = 15;
    private static final int ONE_YEAR_OVER_PENALTY = 5;
    private static final int FAR_OVER_PENALTY = 35;
    private static final int TOO_JUNIOR_PENALTY = 10;
    private static final int INDIA_POINTS = 10;
    private static final int REMOTE_POINTS = 5;
    private static final int FRESH_POINTS = 5;
    private static final int FRESH_DAYS = 3;
    private static final int INTERNSHIP_POINTS = 10;
    private static final int JOB_TYPE_POINTS = 5;
    private static final int DEGREE_POINTS = 5;
    private static final int MAX_SCORE = 100;
    /** Only the start of a long description is read: the facts that matter are at the top. */
    private static final int MAX_BODY_CHARS = 12000;
    /** A role word ("analyst" of "data analyst") needs at least this many letters ("ii" or "2" are no roles). */
    private static final int MIN_ROLE_WORD_LETTERS = 3;

    /**
     * @param overseas true when the place is clearly outside India, false in India or for a remote job open to India
     *                 or anyone, null when the place is unknown (stored as Job.overseas)
     * @param keep     relevant to the user's skills and title rules (what "Match my skills" shows); for a job abroad
     *                 only when he wants its region, so jobs abroad stay out of everybody else's matches and alerts
     * @param allowed  worth storing for the India list: in India, remote-from-anywhere, or location unknown (or added
     *                 by hand). IngestService keeps some jobs abroad as well (see IngestService.worthStoring)
     * @param region   the key of the admin's region a job abroad is in ("europe", see Regions.regionOf), or null
     */
    public record Match(int score, List<String> skills, Integer expMin, Integer expMax,
                        boolean india, boolean remote, Boolean overseas, boolean keep, boolean allowed, String reason,
                        String region) {}

    /** One skill as the matcher sees it. */
    public record SkillDef(String name, int weight, boolean core, List<String> aliases) {

        /** A stored skill; its aliases are kept comma separated ("springboot, spring-boot"). */
        public static SkillDef of(Skill s) {
            List<String> aliases = new ArrayList<>();
            if (s.getAliases() != null) {
                for (String a : s.getAliases().split(",")) if (!a.isBlank()) aliases.add(a.trim());
            }
            return new SkillDef(s.getName(), s.getWeight(), s.isCore(), aliases);
        }
    }

    /** One user's rules: built once from his skills and preferences, then used for every job. */
    private record Rules(SkillRules skills, TitleRules titles, WishRules wishes) {}

    /** His skills: a pattern and points per skill, and "core" (his core skills: strong evidence). */
    private record SkillRules(Map<String, Pattern> patterns, Map<String, Integer> weights, List<Pattern> core) {}

    /**
     * Which titles fit him: strong and weaker title words, the excluded titles (see exclusions) and the technologies
     * that are not his.
     */
    private record TitleRules(List<Pattern> strong, List<Pattern> weaker, List<Pattern> excluded, List<Pattern> otherStacks) {}

    /**
     * His experience range and the wishes that add points: level, internships, job types, degrees; and the regions
     * abroad he wants to work in (keys of Regions), whose jobs can be relevant for him.
     */
    private record WishRules(int minExp, int maxExp, ExperienceLevel level, boolean wantsInternships,
                             List<Pattern> jobTypeWords, List<Degree> degrees, Set<String> regions) {

        /** "Senior" titles suit people from mid level up; they cost points below that (and without a level). */
        boolean seniorTitlesFit() {
            return isMidLevelOrAbove(level);
        }
    }

    /**
     * What the job feeds ask before reading a posting's page (titleLooksRelevant): built from every user. version: the
     * catalogueVersion it was built at; once a user changed something since then, it is built again.
     */
    private record Catalogue(List<Pattern> titles, List<Pattern> targetRoles, boolean internshipsWanted, long version) {}

    /** A posting's texts, normalised once: title and body for word matches, the raw lower-case body for the years. */
    private record Posting(String title, String body, String bodyRaw, String location) {}

    /**
     * Where a job is: in India, remote, remote from anywhere; rejected = not a place for the India list (the job is
     * then not relevant); overseas = clearly abroad (true), in India or open to anyone (false), unknown (null).
     */
    private record Place(boolean india, boolean remote, boolean remoteAnywhere, boolean rejected, Boolean overseas) {}

    /** The user's skills found in a posting and the points they give. */
    private record SkillHits(List<String> found, int points) {}

    /**
     * The city names of the Location filter (Admin → Settings → Cities), normalised, as Indian places: the admin who
     * adds "Kanpur" there makes Kanpur's jobs Indian. A name that is a place of one of his regions abroad ("Dubai")
     * stays in that region. Built for one cities list and one regions list (both are replaced as a whole, never
     * changed in place, so a new list is noticed by its identity).
     */
    private record CityPlaces(List<CityNames.City> cities, RegionClassifier regions, Set<String> names, int longest) {}

    private final AppProperties.Profile profile;
    /** Null when a test builds the matcher by hand: then every user gets the application.yml rules. */
    private final SkillRepository skills;
    private final ProfileSettingRepository settings;
    private final List<Pattern> generic = new ArrayList<>();
    /** application.yml's title-exclude words without the internship words: what the job feeds skip (titleLooksRelevant). */
    private final List<Pattern> defaultExclusions = new ArrayList<>();
    /** The Indian places of application.yml, normalised ("new delhi"); see namesIndianPlace. */
    private final Set<String> indiaPlaces = new HashSet<>();
    /** The longest place name, in words ("navi mumbai" = 2). */
    private int longestPlaceWords = 1;
    /** The Location filter's city names as Indian places (see cityPlaces); null = build them on first use. */
    private volatile CityPlaces cityPlaces;
    private final List<Pattern> anywhere = new ArrayList<>();
    /**
     * Words of application.yml's title-include and core-skills lists that name a technology ("java", "salesforce"),
     * not a role ("software engineer"): they count for a user only when he has that skill.
     */
    private final Set<String> stackWords = new HashSet<>();
    /** application.yml's other-languages and core-skills: for a user without that skill, "another stack". */
    private final Set<String> stackNames = new LinkedHashSet<>();
    /** The application.yml profile alone: for scoring without a user (and before the first account exists). */
    private final Rules defaultRules;
    /** Each user's rules, built on first use. */
    private final Map<Long, Rules> rulesByUser = new ConcurrentHashMap<>();
    /** Title words of the whole catalogue (every user's roles and core skills); null = build again. */
    private volatile Catalogue catalogue;
    /**
     * Counts the changes of users' skills and preferences. A catalogue built from data read before a change is never
     * used after it (a build still reading while the change came in would otherwise stay in use until the next change).
     */
    private final AtomicLong catalogueVersion = new AtomicLong();

    private static final Pattern SENIOR = word("senior|sr");
    private static final Pattern INTERNSHIP = word(String.join("|", INTERNSHIP_WORDS));
    private static final Pattern REMOTE = word("remote|work from home|wfh|work from anywhere");
    /** Remote words and filler; what is left after removing them is the real place (if any). */
    private static final Pattern REMOTE_FILLER = word("remote|work from home|wfh|work from anywhere|fully|100|only|first|friendly|"
            + "full time|part time|permanent|contract|hybrid|anywhere in|based|job|location|locations");
    /** Workday and others write these instead of a place: the real place is unknown, not foreign. */
    private static final Pattern PLACEHOLDER = Pattern.compile("^(?:\\d+ locations?|multiple(?: locations?)?|various(?: locations?)?|"
            + "several locations?|many locations?|pan india|across india)$");
    private static final Pattern FRESHER = Pattern.compile("\\b(fresher|freshers|entry level|entry-level|new grad|graduate trainee)\\b");
    /**
     * Salesforce products and team names that contain excluded words ("Sales Cloud", "Marketing Cloud", "Lead to Cash"):
     * blanked out before the exclusion test so a Salesforce developer job is never dropped for them.
     */
    private static final Pattern PRODUCT_PHRASES = Pattern.compile("\\b(?:sales|marketing|service|commerce|experience|data|health|"
            + "financial services|nonprofit|education|manufacturing|field service) cloud\\b|\\blead to cash\\b|\\bquote to cash\\b|"
            + "\\bsales (?:systems|technology|tech|platform|operations|ops|engineering|apps|applications)\\b|\\bsalesforce\\b");
    /** "Oracle APEX" is a different product from Salesforce Apex. */
    private static final Pattern ORACLE_APEX = Pattern.compile("\\boracle\\s+apex\\b");
    /** "Senior Data Analyst" is the role "data analyst": the experience level decides how senior. */
    private static final Pattern SENIORITY_PREFIX = Pattern.compile("^(?:senior|sr|junior|jr) ");
    /** How a title says it is a contract or a part-time job (full-time is what most postings are without saying). */
    private static final Map<JobType, Pattern> JOB_TYPE_WORDS = Map.of(
            JobType.CONTRACT, word("contract|contractual|freelance|freelancer|c2h"),
            JobType.PART_TIME, word("part time"));

    // Experience: bounded quantifiers and a left guard (no "2.5" -> "5"), fractions allowed
    private static final String N = "(?<![\\d.])(\\d{1,2})(?:\\.\\d+)?";
    private static final String Y = "\\s{0,3}(?:years?|yrs?)(?:'|’)?";
    private static final Pattern EXP_RANGE = Pattern.compile(N + "\\s{0,3}\\+?(?:" + Y + ")?\\s{0,3}(?:-|–|—|to)\\s{0,3}" + N + "\\s{0,3}\\+?" + Y);
    private static final Pattern EXP_LABEL = Pattern.compile("\\b(?:experience|exp)\\.?\\s{0,3}(?:required|req\\.?|needed)?\\s{0,3}[:\\-–]\\s{0,3}"
            + N + "\\s{0,3}(?:(?:-|–|to)\\s{0,3}" + N + "\\s{0,3})?\\+?" + Y);
    private static final Pattern EXP_MIN = Pattern.compile("\\b(?:minimum|min\\.?|at least|atleast)\\s{0,3}(?:of\\s{0,3})?" + N + "\\s{0,3}\\+?" + Y);
    private static final Pattern EXP_UPTO = Pattern.compile("\\bup ?to\\s{0,3}" + N + Y);
    private static final Pattern EXP_PLUS = Pattern.compile(N + "\\s{0,3}\\+" + Y);
    private static final Pattern EXP_PLAIN = Pattern.compile(N + "\\s{0,3}\\+?\\s{0,3}(?:or more\\s{1,3})?" + Y
            + "\\s{0,3}(?:of\\s{1,3})?(?:[a-z/+#.-]{1,20}\\s{1,3}){0,3}?(?:experience|exp\\b)");
    /** Numbers right after these words are company age or an age limit, not required experience. */
    private static final Pattern NOT_EXPERIENCE_BEFORE = Pattern.compile("(?:\\bage\\b|founded|since|for over|over the (?:last|past)|"
            + "in business|history|serving|established|legacy|decades?|company|clients? for|trusted by|warranty|old)\\W{0,12}[\\w ]{0,14}$");

    /**
     * Degrees a user may list under education, and how job postings write them (on normalised text "B.Tech" reads
     * "b tech"). A posting that asks for one of his degrees gets a few points; a missing degree never costs any.
     */
    private enum Degree {
        BTECH("b ?tech|b e|bachelor ?s? of (?:technology|engineering)", "be"),
        MTECH("m ?tech|m e|master ?s? of (?:technology|engineering)", "me"),
        BCA("bca|bachelor ?s? of computer applications?", null),
        MCA("mca|master ?s? of computer applications?", null),
        BSC("b ?sc|bachelor ?s? of science", null),
        MSC("m ?sc|master ?s? of science", null),
        BCOM("b ?com|bachelor ?s? of commerce", null),
        MCOM("m ?com|master ?s? of commerce", null),
        BBA("bba|bachelor ?s? of business administration", null),
        MBA("mba|pgdm|master ?s? of business administration", null),
        BA("b a|bachelor ?s? of arts", "ba"),
        MA("m a|master ?s? of arts", "ma"),
        PHD("ph ?d|doctorate", null),
        DIPLOMA("diploma", null),
        CA("chartered accountant", "ca"),
        LLB("llb|bachelor ?s? of laws?", null),
        MBBS("mbbs", null),
        BPHARM("b ?pharm|bachelor ?s? of pharmacy", null),
        BDES("b ?des|bachelor ?s? of design", null);

        /** How a posting asks for the degree. */
        private final Pattern inPosting;
        /** How the user may write it: as postings do, or as a bare short word ("BE", "MA") too common to look for in a posting. */
        private final Pattern inEducation;

        Degree(String postingWords, String bareWord) {
            this.inPosting = word(postingWords);
            this.inEducation = bareWord == null ? inPosting : word(postingWords + "|" + bareWord);
        }

        /** The degrees named in a user's education text: "B.Tech CSE, MBA" -> [BTECH, MBA]. */
        static List<Degree> listedIn(String education) {
            List<Degree> found = new ArrayList<>();
            String text = Text.norm(education);
            if (text.isEmpty()) return found;
            for (Degree d : values()) {
                if (d.inEducation.matcher(text).find()) found.add(d);
            }
            return found;
        }
    }

    /** For tests: application.yml rules for everybody, no database. */
    public MatchService(AppProperties props) {
        this(props, null, null);
    }

    @Autowired
    public MatchService(AppProperties props, SkillRepository skills, ProfileSettingRepository settings) {
        this.profile = props.getProfile();
        this.skills = skills;
        this.settings = settings;
        for (String s : profile.getTitleGeneric()) generic.add(word(Pattern.quote(Text.norm(s))));
        for (String w : defaultAvoidWords(profile.getTitleExclude(), null)) defaultExclusions.add(word(Pattern.quote(w)));
        for (String p : profile.getIndiaPlaces()) {
            String[] placeWords = words(Text.norm(p));
            if (placeWords.length == 0) continue;
            indiaPlaces.add(String.join(" ", placeWords));
            longestPlaceWords = Math.max(longestPlaceWords, placeWords.length);
        }
        for (String w : profile.getRemoteAnywhereWords()) anywhere.add(word(Pattern.quote(Text.norm(w))));
        for (String s : profile.getSkills().keySet()) stackWords.add(Text.norm(s));
        for (String s : profile.getCoreSkills()) stackWords.add(Text.norm(s));
        for (String s : profile.getOtherLanguages()) stackNames.add(Text.norm(s));
        for (String s : profile.getCoreSkills()) stackNames.add(Text.norm(s));
        this.defaultRules = buildRules(defaultSkillDefs(), noPreferences());
    }

    /** The skills of application.yml, as the matcher sees them (core = listed under core-skills). */
    private List<SkillDef> defaultSkillDefs() {
        List<SkillDef> defs = new ArrayList<>();
        for (Map.Entry<String, Integer> e : profile.getSkills().entrySet()) {
            boolean core = profile.getCoreSkills().stream().anyMatch(c -> Text.norm(c).equals(Text.norm(e.getKey())));
            defs.add(new SkillDef(e.getKey(), e.getValue(), core, List.of()));
        }
        return defs;
    }

    /** The profile of a user who never saved one: application.yml's experience range and no preferences. */
    private ProfileSetting noPreferences() {
        ProfileSetting none = new ProfileSetting(null);
        none.setMinExperience(profile.getMinExperience());
        none.setMaxExperience(profile.getMaxExperience());
        return none;
    }

    private static Pattern word(String inner) {
        return Pattern.compile("(?<![a-z0-9])(?:" + inner + ")(?![a-z0-9])");
    }

    /** "spring boot" also matches "springboot" / "spring-boot"; "java" never matches "javascript". */
    private static Pattern skillPattern(String key) {
        if (key.equals("java")) return Pattern.compile("(?<![a-z0-9])java(?![a-z0-9])(?!\\s{0,3}script)");
        String inner = String.join("\\s?", Arrays.stream(key.split(" ")).map(Pattern::quote).toList());
        return Pattern.compile("(?<![a-z0-9])" + inner + "(?![a-z0-9])");
    }

    private static boolean any(List<Pattern> ps, String text) {
        for (Pattern p : ps) if (p.matcher(text).find()) return true;
        return false;
    }

    // ------------------------------------------------------------------ rules per user

    /** The rules of one user (null = no user: the application.yml rules). Built from the database on first use. */
    private Rules rulesFor(Long userId) {
        if (userId == null || skills == null) return defaultRules;
        // computeIfAbsent, not get + put: a forgetUser() that comes while the rules are being read waits for them and
        // then removes them. With get + put, rules read just before a skill change could stay cached after it.
        return rulesByUser.computeIfAbsent(userId, this::loadRules);
    }

    private Rules loadRules(Long userId) {
        List<SkillDef> defs = new ArrayList<>();
        for (Skill s : skills.findByUserIdOrderByWeightDescNameAsc(userId)) defs.add(SkillDef.of(s));
        ProfileSetting prefs = settings.findById(userId).orElseGet(this::noPreferences);
        return buildRules(defs, prefs);
    }

    /** Call after a user's skills or preferences changed: his rules are built again on next use. */
    public void forgetUser(Long userId) {
        if (userId != null) rulesByUser.remove(userId);
        catalogueVersion.incrementAndGet();
        catalogue = null;
    }

    /** One user's rules from his skills and preferences. */
    private Rules buildRules(List<SkillDef> userSkills, ProfileSetting prefs) {
        Map<String, Pattern> patterns = new LinkedHashMap<>();
        Map<String, Integer> weights = new LinkedHashMap<>();
        List<Pattern> coreSkills = new ArrayList<>();     // each spelling of each core skill
        Set<String> spellings = new HashSet<>();          // each spelling of each of his skills
        Set<String> coreSpellings = new HashSet<>();      // each spelling of each of his core skills
        for (SkillDef s : userSkills) {
            String key = Text.norm(s.name());
            if (key.isBlank()) continue;
            List<String> spellingsOfSkill = new ArrayList<>();
            spellingsOfSkill.add(key);
            for (String a : s.aliases()) if (!Text.norm(a).isBlank()) spellingsOfSkill.add(Text.norm(a));
            spellings.addAll(spellingsOfSkill);
            patterns.put(key, Pattern.compile(String.join("|", spellingsOfSkill.stream().map(sp -> skillPattern(sp).pattern()).toList())));
            weights.put(key, Math.max(MIN_SKILL_WEIGHT, Math.min(MAX_SKILL_WEIGHT, s.weight())));
            if (s.core()) {
                coreSpellings.addAll(spellingsOfSkill);
                for (String sp : spellingsOfSkill) coreSkills.add(skillPattern(sp));
            }
        }
        // The other names of a core technology of his are core too ("SFDC" for "Salesforce"), except the names he has
        // as a skill of their own: that skill's own core setting stays (so the admin's seeded skills score as before)
        for (String sp : withSameStack(coreSpellings)) {
            if (!spellings.contains(sp)) coreSkills.add(skillPattern(sp));
        }
        Set<String> stacks = withSameStack(spellings);   // his technologies by all their names ("salesforce": "sfdc" too)
        // Strong evidence: his core skills, and application.yml's core technologies that he has as any skill
        List<Pattern> core = new ArrayList<>(coreSkills);
        for (String c : profile.getCoreSkills()) {
            if (stacks.contains(Text.norm(c))) core.add(word(Pattern.quote(Text.norm(c))));
        }
        SkillRules skillRules = new SkillRules(patterns, weights, core);
        return new Rules(skillRules, titleRules(coreSkills, stacks, prefs), wishRules(prefs));
    }

    /** His spellings and the other names of the same technologies (SAME_STACK): "salesforce" adds "sfdc", "apex", ... */
    private static Set<String> withSameStack(Set<String> spellings) {
        Set<String> out = new HashSet<>(spellings);
        for (Set<String> names : SAME_STACK) {
            for (String name : names) {
                if (spellings.contains(name)) {
                    out.addAll(names);
                    break;
                }
            }
        }
        return out;
    }

    /**
     * His title rules. With target roles, the roles are his strong title words and their main words ("analyst") the
     * weaker ones. Without, application.yml's developer titles are (a technology word only when it is his skill).
     * spellings: his skills with the other names of the same technologies (withSameStack).
     */
    private TitleRules titleRules(List<Pattern> coreSkills, Set<String> spellings, ProfileSetting prefs) {
        List<String> roles = roleNames(prefs.targetRoleList());
        List<Pattern> rolePatterns = new ArrayList<>();
        for (String role : roles) rolePatterns.add(allWordsOf(role));
        List<Pattern> strong = new ArrayList<>();
        List<Pattern> weaker = new ArrayList<>();
        if (roles.isEmpty()) {
            for (String s : profile.getTitleInclude()) {
                if (countsFor(Text.norm(s), spellings)) strong.add(word(Pattern.quote(Text.norm(s))));
            }
            weaker.addAll(generic);
        } else {
            strong.addAll(rolePatterns);
            for (String role : roles) {
                String main = roleWord(role);
                if (main != null) weaker.add(word(Pattern.quote(main)));
            }
        }
        strong.addAll(coreSkills);   // a core skill in the title is a strong title ("Golang Developer" once you add Golang)
        return new TitleRules(strong, weaker, exclusions(prefs, roles, spellings), otherStacks(spellings, roles));
    }

    /** A role word ("backend") counts for everybody; a technology word ("java") only for a user who has that skill. */
    private boolean countsFor(String titleWord, Set<String> spellingsOfUser) {
        return !stackWords.contains(titleWord) || spellingsOfUser.contains(titleWord);
    }

    /**
     * A title that has every word of the role, in any order: "Mechanical Engineer" fits "Graduate Engineer Trainee -
     * Mechanical" and "HR Executive" fits "Executive - HR". One lookahead per word: ^(?=.*mechanical)(?=.*engineer).
     */
    private static Pattern allWordsOf(String role) {
        StringBuilder regex = new StringBuilder("^");
        for (String w : role.split(" ")) regex.append("(?=.*").append(word(Pattern.quote(w)).pattern()).append(')');
        return Pattern.compile(regex.toString());
    }

    /** Target roles as the matcher compares them: normalised, without "Senior" / "Junior" in front, each once. */
    private static List<String> roleNames(List<String> targetRoles) {
        Set<String> names = new LinkedHashSet<>();
        for (String role : targetRoles) {
            String name = SENIORITY_PREFIX.matcher(Text.norm(role)).replaceFirst("");
            if (!name.isBlank()) names.add(name);
        }
        return new ArrayList<>(names);
    }

    /**
     * The main word of a role, its last real word: "analyst" of "data analyst", "engineer" of "software engineer ii"
     * and of "software engineer intern" (the internship rule judges "intern"; as a role word it fits "Marketing Intern").
     */
    private static String roleWord(String role) {
        String[] roleWords = role.split(" ");
        for (int i = roleWords.length - 1; i >= 0; i--) {
            String w = roleWords[i];
            if (INTERNSHIP_WORDS.contains(w)) continue;
            if (w.length() >= MIN_ROLE_WORD_LETTERS && w.chars().allMatch(Character::isLetter)) return w;
        }
        return null;
    }

    /**
     * The titles he never wants: his own words to avoid, and application.yml's title-exclude list while he has no
     * target roles. That list is the admin's developer list: for a user who named his field it would hide his own jobs
     * ("recruiter" for a recruiter, "mechanical" for a mechanical engineer). His own words come on top of it, never in
     * its place: a developer who avoids "night shift" must not get "Sales Engineer" and "Lead" posts for that.
     */
    private List<Pattern> exclusions(ProfileSetting prefs, List<String> roles, Set<String> spellings) {
        List<String> words = new ArrayList<>();
        for (String w : prefs.avoidWordList()) words.add(Text.norm(w));
        if (roles.isEmpty()) {
            for (String w : defaultAvoidWords(profile.getTitleExclude(), prefs.getExperienceLevel())) {
                if (!spellings.contains(w)) words.add(w);   // never one of his own skills ("Sales")
            }
        }
        List<Pattern> out = new ArrayList<>();
        for (String w : words) {
            if (!w.isBlank()) out.add(word(Pattern.quote(w)));
        }
        return out;
    }

    /**
     * application.yml's title-exclude words that leave titles out for a user without target roles, at his level (the
     * Skills tab shows the same list; his own words to avoid come on top). The internship words have their own rule,
     * and from mid level up the senior posts stay in.
     */
    public static List<String> defaultAvoidWords(List<String> titleExclude, ExperienceLevel level) {
        List<String> words = new ArrayList<>();
        for (String w : titleExclude) {
            String k = Text.norm(w);
            if (k.isBlank() || INTERNSHIP_WORDS.contains(k)) continue;
            if (isMidLevelOrAbove(level) && SENIOR_POST_WORDS.contains(k)) continue;
            words.add(k);
        }
        return words;
    }

    /** Mid and senior people: "Senior" titles and senior posts suit them; below that (or without a level) they do not. */
    private static boolean isMidLevelOrAbove(ExperienceLevel level) {
        return level == ExperienceLevel.MID || level == ExperienceLevel.SENIOR;
    }

    /**
     * application.yml's technologies that are neither his (spellings: his skills and the other names of the same
     * technologies) nor named in his target roles ("python developer").
     */
    private List<Pattern> otherStacks(Set<String> spellings, List<String> roles) {
        List<Pattern> out = new ArrayList<>();
        for (String stack : stackNames) {
            if (!spellings.contains(stack) && !inAnyRole(stack, roles)) out.add(word(Pattern.quote(stack)));
        }
        return out;
    }

    private static boolean inAnyRole(String words, List<String> roles) {
        for (String role : roles) {
            if ((" " + role + " ").contains(" " + words + " ")) return true;
        }
        return false;
    }

    /** His experience range (the fine setting) and the wishes of his preferences. */
    private static WishRules wishRules(ProfileSetting prefs) {
        int minExp = Math.max(0, prefs.getMinExperience());
        int maxExp = Math.max(minExp, prefs.getMaxExperience());
        List<Pattern> jobTypeWords = new ArrayList<>();
        for (JobType type : prefs.jobTypeSet()) {
            Pattern typeWords = JOB_TYPE_WORDS.get(type);
            if (typeWords != null) jobTypeWords.add(typeWords);
        }
        return new WishRules(minExp, maxExp, prefs.getExperienceLevel(), prefs.wantsInternships(), jobTypeWords,
                Degree.listedIn(prefs.getEducation()), Set.copyOf(prefs.wantedRegionList()));
    }

    // ------------------------------------------------------------------ the catalogue (every user at once)

    /** Title words that fit anybody: application.yml's list, every user's core skills and every user's target roles. */
    private Catalogue catalogue() {
        long version = catalogueVersion.get();   // read before the database: a change made while reading is noticed
        Catalogue cached = catalogue;
        if (cached != null && cached.version() == version) return cached;
        List<Pattern> titles = new ArrayList<>(defaultRules.titles().strong());
        titles.addAll(coreSkillsOfEveryUser());
        Map<String, Pattern> roles = new LinkedHashMap<>();
        boolean internshipsWanted = false;
        if (settings != null) {
            for (ProfileSetting ps : settings.findAll()) {
                for (String role : roleNames(ps.targetRoleList())) roles.putIfAbsent(role, allWordsOf(role));
                internshipsWanted = internshipsWanted || ps.wantsInternships();
            }
        }
        Catalogue built = new Catalogue(titles, new ArrayList<>(roles.values()), internshipsWanted, version);
        catalogue = built;
        return built;
    }

    /** The core skills of every user, each spelling once. */
    private List<Pattern> coreSkillsOfEveryUser() {
        Map<String, Pattern> bySpelling = new LinkedHashMap<>();
        if (skills == null) return new ArrayList<>();
        for (Skill s : skills.findByCoreTrue()) {
            List<String> spellingsOfSkill = new ArrayList<>(SkillDef.of(s).aliases());
            spellingsOfSkill.add(s.getName());
            for (String spelling : spellingsOfSkill) {
                String key = Text.norm(spelling);
                if (!key.isBlank()) bySpelling.putIfAbsent(key, skillPattern(key));
            }
        }
        return new ArrayList<>(bySpelling.values());
    }

    /**
     * True when a title alone looks like a job somebody wants (the job feeds use it to decide which postings' pages
     * to read): a role a user asked for, a title word of application.yml, or a core skill of any user.
     */
    public boolean titleLooksRelevant(String title) {
        String t = prepare(Text.norm(title));
        Catalogue c = catalogue();
        if (INTERNSHIP.matcher(t).find() && !c.internshipsWanted()) return false;   // nobody asked for internships
        if (any(c.targetRoles(), t)) return true;                                    // somebody asked for this role
        return (any(c.titles(), t) || any(generic, t)) && !any(defaultExclusions, withoutProductNames(t));
    }

    // ------------------------------------------------------------------ global rules (no user)

    /** The words of a normalised text ("c++" and "c#" count as separators here, as in a whole-word match). */
    private static String[] words(String normText) {
        return normText.isBlank() ? new String[0] : normText.split("[^a-z0-9]+");
    }

    /**
     * True when the normalised text names an Indian place as whole words: one of application.yml's india-places or a
     * city of the Location filter. The text's words, and runs of up to the longest place name of them, are looked up
     * in sets: on a long job description that is many times faster than one regular expression per place.
     */
    private boolean namesIndianPlace(String normText) {
        CityPlaces cities = cityPlaces();
        int longest = Math.max(longestPlaceWords, cities.longest());
        String[] words = words(normText);
        for (int i = 0; i < words.length; i++) {
            if (words[i].isEmpty()) continue;
            StringBuilder phrase = new StringBuilder(words[i]);
            if (isIndianPlace(phrase.toString(), cities)) return true;
            for (int n = 1; n < longest && i + n < words.length; n++) {
                phrase.append(' ').append(words[i + n]);
                if (isIndianPlace(phrase.toString(), cities)) return true;
            }
        }
        return false;
    }

    private boolean isIndianPlace(String phrase, CityPlaces cities) {
        return indiaPlaces.contains(phrase) || cities.names().contains(phrase);
    }

    /** The Location filter's cities as Indian places, built again when the admin changed the cities or the regions. */
    private CityPlaces cityPlaces() {
        List<CityNames.City> cities = CityNames.cities();
        RegionClassifier regions = Regions.classifier();
        CityPlaces built = cityPlaces;
        if (built != null && built.cities() == cities && built.regions() == regions) return built;
        Set<String> names = new HashSet<>();
        int longest = 1;
        for (CityNames.City city : cities) {
            for (String name : city.names()) {
                String place = String.join(" ", words(Text.norm(name)));
                if (place.isEmpty() || regions.isPlace(place)) continue;
                names.add(place);
                longest = Math.max(longest, place.split(" ").length);
            }
        }
        built = new CityPlaces(cities, regions, Set.copyOf(names), longest);
        cityPlaces = built;
        return built;
    }

    /** True when the location text names India, a state or an Indian city. */
    public boolean isIndia(String location) {
        return namesIndianPlace(Text.norm(location));
    }

    /** What is left of a location after removing remote words and filler ("Remote / WFH" -> ""). */
    private static String placePart(String normLoc) {
        return REMOTE_FILLER.matcher(normLoc).replaceAll(" ").replaceAll("\\s+", " ").trim();
    }

    /** True when the location is in India, unknown, or remote-from-anywhere (when remote is allowed). */
    public boolean locationOk(String location, boolean remoteFlag) {
        String loc = Text.norm(location);
        if (namesIndianPlace(loc)) return true;
        if (loc.isBlank() || PLACEHOLDER.matcher(loc).matches()) return true;
        boolean remote = remoteFlag || REMOTE.matcher(loc).find();
        String rest = placePart(loc);
        return profile.isRemoteOk() && remote && (rest.isBlank() || any(anywhere, rest));
    }

    /** Oracle APEX is not Salesforce Apex: make it one token so neither the title word nor the skill fires. */
    private static String prepare(String normText) {
        return ORACLE_APEX.matcher(normText).replaceAll("oracleapex");
    }

    /** Exclusion words are tested with Salesforce product / team names ("Sales Cloud") blanked out. */
    private static String withoutProductNames(String normTitle) {
        return PRODUCT_PHRASES.matcher(normTitle).replaceAll(" ");
    }

    // ------------------------------------------------------------------ scoring

    /** Scores with the application.yml rules (no user): enough for what does not depend on anybody's skills. */
    public Match evaluate(RawJob j) {
        return evaluate(defaultRules, j);
    }

    /** Scores the job for one user, with his skills and preferences. */
    public Match evaluateFor(Long userId, RawJob j) {
        return evaluate(rulesFor(userId), j);
    }

    /**
     * Scores many jobs for one user, in the same order. Scoring is pure computation (no shared state, no database),
     * so the jobs are spread over all processor cores: a user's whole list is re-scored several times faster.
     */
    public List<Match> evaluateAllFor(Long userId, List<RawJob> jobs) {
        Rules r = rulesFor(userId);   // loaded once, before the work is spread out
        return jobs.parallelStream().map(j -> evaluate(r, j)).toList();
    }

    /**
     * A stored job as the matcher reads it. A job from paste, the bot or an e-mailed application is "added by hand"
     * (always kept) only for the user who added it; for everybody else it is scored like any other job.
     */
    public static RawJob asRawJob(Job j, boolean addedByThisUser) {
        return RawJob.of(j.getSource())
                .title(j.getTitle()).company(j.getCompany()).location(j.getLocation()).url(j.getUrl())
                .description(j.getDescription()).posted(j.getPostedAt()).remote(j.isRemote())
                .manual(addedByThisUser && MANUAL_SOURCES.contains(j.getSource()))
                .build();
    }

    private Match evaluate(Rules r, RawJob j) {
        Posting p = posting(j);
        List<String> why = new ArrayList<>();
        Place place = place(p, j.remote());
        boolean titleStrong = any(r.titles().strong(), p.title());
        boolean titleWord = !titleStrong && any(r.titles().weaker(), p.title());
        boolean internship = INTERNSHIP.matcher(p.title()).find();
        boolean titleBad = excluded(r.titles(), p.title()) || (internship && !r.wishes().wantsInternships());
        SkillHits hits = skillHits(r.skills(), p);
        Integer[] exp = experience(p.title() + " " + p.bodyRaw());

        int score = titlePoints(r, p.title(), titleStrong, titleWord, why);
        score += hits.points();
        if (!hits.found().isEmpty()) why.add("skills: " + String.join(", ", hits.found()));
        if (hits.found().isEmpty() && (titleStrong || titleWord) && j.searchTerm() != null) score += SEARCH_HIT_POINTS;
        score += experiencePoints(r.wishes(), exp[0], exp[1], why);
        score += placePoints(place, why);
        if (j.postedAt() != null && Duration.between(j.postedAt(), Instant.now()).toDays() <= FRESH_DAYS) score += FRESH_POINTS;
        score += wishPoints(r.wishes(), p, internship, why);
        score = Math.max(0, Math.min(MAX_SCORE, score));

        // Evidence: one of his skills, or a title that fits him in a posting that names no stack he lacks
        boolean evidence = !hits.found().isEmpty() || (titleStrong && !namesOtherStack(r.titles(), p));
        // A job abroad can be one of his matches when he wants to work in its region ("Where I want to work")
        String region = Regions.regionOf(j.location(), place.overseas());
        boolean wantedRegion = region != null && r.wishes().regions().contains(region);
        if (wantedRegion) why.add("in a region you want");
        boolean keep = relevant(j, score, titleBad, place.rejected() && !wantedRegion, evidence, why);
        boolean allowed = j.manual() || !place.rejected();
        return new Match(score, hits.found(), exp[0], exp[1], place.india(), place.remote(), place.overseas(), keep, allowed,
                String.join("; ", why), region);
    }

    /** The texts of a posting, normalised once for all the rules. */
    private static Posting posting(RawJob j) {
        String bodyRaw = Text.strip(j.description()).toLowerCase(Locale.ROOT);
        if (bodyRaw.length() > MAX_BODY_CHARS) bodyRaw = bodyRaw.substring(0, MAX_BODY_CHARS);
        return new Posting(prepare(Text.norm(j.title())), prepare(Text.norm(bodyRaw)), bodyRaw, Text.norm(j.location()));
    }

    /** Where the job is. A post without a place may name it in its text ("Location: Pune"). */
    private Place place(Posting p, boolean remoteFlag) {
        String loc = p.location();
        boolean india = namesIndianPlace(loc);
        boolean remote = remoteFlag || REMOTE.matcher(loc).find() || REMOTE.matcher(p.title()).find();
        String rest = placePart(loc);
        boolean unknown = loc.isBlank() || rest.isBlank() || PLACEHOLDER.matcher(loc).matches();
        boolean remoteAnywhere = remote && (rest.isBlank() || any(anywhere, rest));
        if (!india && unknown && namesIndianPlace(p.body())) india = true;
        boolean rejected = !india && !(profile.isRemoteOk() && remoteAnywhere) && !unknown;
        return new Place(india, remote, remoteAnywhere, rejected, overseas(india, unknown, remoteAnywhere));
    }

    /**
     * Clearly abroad (true): a real place that names no Indian place and is not open to anyone anywhere ("Berlin",
     * "London (hybrid)", "Remote (US only)"). Not abroad (false): India, or remote and open to anyone ("Remote
     * (worldwide)"). Unknown (null): no real place ("", "Remote", "3 Locations").
     */
    private static Boolean overseas(boolean india, boolean unknown, boolean remoteAnywhere) {
        if (india) return Boolean.FALSE;
        if (unknown) return null;
        return remoteAnywhere ? Boolean.FALSE : Boolean.TRUE;
    }

    /** Excluded titles (see exclusions), tested with Salesforce product names blanked out. */
    private static boolean excluded(TitleRules t, String title) {
        return any(t.excluded(), withoutProductNames(title));
    }

    /**
     * True when the posting names a technology that is not his ("Software Engineer - Java" for a Python user). Its text
     * counts only in a developer job (a title with a word of application.yml's title lists): a lecturer post asking
     * for "UGC NET" or a recruiter hiring Java developers names no stack of its own.
     */
    private boolean namesOtherStack(TitleRules t, Posting p) {
        if (any(t.otherStacks(), p.title())) return true;
        return isDeveloperTitle(p.title()) && any(t.otherStacks(), p.body());
    }

    /** A developer job by application.yml's title words, the ones the admin's defaults use ("engineer", "backend", "sde"). */
    private boolean isDeveloperTitle(String title) {
        return any(defaultRules.titles().strong(), title) || any(generic, title);
    }

    /** Title points: one of his roles (strong), a weaker role word, or neither; minus a senior level or another stack. */
    private static int titlePoints(Rules r, String title, boolean strong, boolean roleWord, List<String> why) {
        int points;
        if (strong) {
            points = TITLE_FIT_POINTS;
            why.add("title fits");
        } else if (roleWord) {
            points = TITLE_WORD_POINTS;
            why.add("weaker title word");
        } else {
            points = -TITLE_MISS_PENALTY;
            why.add("title does not fit");
        }
        if (SENIOR.matcher(title).find() && !r.wishes().seniorTitlesFit()) {
            points -= SENIOR_TITLE_PENALTY;
            why.add("senior title");
        }
        if (any(r.titles().otherStacks(), title) && !any(r.skills().core(), title)) {
            points -= OTHER_STACK_PENALTY;
            why.add("title names another stack");
        }
        return points;
    }

    /** His skills found in the posting: each skill's points, one and a half times when it is in the title. */
    private static SkillHits skillHits(SkillRules s, Posting p) {
        List<String> found = new ArrayList<>();
        int points = 0;
        for (Map.Entry<String, Pattern> e : s.patterns().entrySet()) {
            boolean inTitle = e.getValue().matcher(p.title()).find();
            if (inTitle || e.getValue().matcher(p.body()).find()) {
                int w = s.weights().getOrDefault(e.getKey(), 0);
                found.add(e.getKey());
                points += inTitle ? w + w / 2 : w;
            }
        }
        if (found.contains("spring boot")) found.remove("spring");   // one skill to show, not two
        boolean coreAnywhere = any(s.core(), p.title()) || any(s.core(), p.body());
        if (!coreAnywhere) points = Math.min(points, WEAK_SKILL_POINTS);
        return new SkillHits(found, Math.min(points, MAX_SKILL_POINTS));
    }

    /** Do the years the posting asks for fit his range? Above it costs points; far below the level he chose too. */
    private static int experiencePoints(WishRules w, Integer expMin, Integer expMax, List<String> why) {
        if (expMin == null) return 0;
        if (expMin <= w.maxExp() && (expMax == null || expMax >= w.minExp())) {
            why.add("experience " + expLabel(expMin, expMax) + " fits");
            return EXPERIENCE_FIT_POINTS;
        }
        if (expMin > w.maxExp()) {
            why.add("asks " + expLabel(expMin, expMax));
            return expMin == w.maxExp() + 1 ? -ONE_YEAR_OVER_PENALTY : -FAR_OVER_PENALTY;
        }
        // What is left asks fewer years than his minimum: that costs points only once he chose a level
        if (w.level() == null) return 0;
        why.add("asks only " + expLabel(expMin, expMax));
        return -TOO_JUNIOR_PENALTY;
    }

    private static int placePoints(Place place, List<String> why) {
        if (place.india()) {
            why.add("India");
            return INDIA_POINTS;
        }
        if (place.remoteAnywhere()) {
            why.add("remote");
            return REMOTE_POINTS;
        }
        return 0;
    }

    /** Points for what his preferences ask: an internship he wants, a job type he wants, a degree he has. */
    private static int wishPoints(WishRules w, Posting p, boolean internship, List<String> why) {
        int points = 0;
        if (internship && w.wantsInternships()) {
            points += INTERNSHIP_POINTS;
            why.add("internship you want");
        }
        if (any(w.jobTypeWords(), p.title())) {
            points += JOB_TYPE_POINTS;
            why.add("job type you want");
        }
        for (Degree d : w.degrees()) {
            if (d.inPosting.matcher(p.title()).find() || d.inPosting.matcher(p.body()).find()) {
                points += DEGREE_POINTS;   // one degree is enough: a posting asking for two does not count twice
                why.add("asks your degree");
                break;
            }
        }
        return points;
    }

    /** "Match my skills": a job added by hand always; otherwise not excluded, an allowed place, evidence, enough points. */
    private boolean relevant(RawJob j, int score, boolean titleBad, boolean placeRejected, boolean evidence, List<String> why) {
        if (j.manual()) return true;
        if (titleBad) {
            why.add("excluded title");
            return false;
        }
        if (placeRejected) {
            why.add("outside India / not remote-anywhere (listed under Remote, its region or International)");
            return false;
        }
        if (!evidence) {
            why.add("none of your skills, or a stack that is not yours");
            return false;
        }
        return score >= profile.getStoreMinScore();
    }

    private static String expLabel(Integer min, Integer max) {
        return max == null ? min + "+ yrs" : min + "–" + max + " yrs";
    }

    /** A candidate number of years found in the text, and whether "experience" is close to it. */
    private record ExpHit(int pos, Integer min, Integer max, boolean nearExperience) {}

    /**
     * Finds the years of experience a posting asks for: [min, max], either may be null.
     * All candidates are collected; ones that describe company age / age limits are skipped; one near the word
     * "experience" wins, otherwise the first.
     */
    static Integer[] experience(String lower) {
        String t = lower == null ? "" : lower;
        List<ExpHit> hits = new ArrayList<>();
        collect(t, EXP_LABEL, hits, true);
        collect(t, EXP_RANGE, hits, false);
        collect(t, EXP_MIN, hits, false);
        collect(t, EXP_PLUS, hits, false);
        collect(t, EXP_PLAIN, hits, false);
        Matcher up = EXP_UPTO.matcher(t);
        while (up.find()) {
            int b = Integer.parseInt(up.group(1));
            if (b <= 30 && !companyAge(t, up.start())) hits.add(new ExpHit(up.start(), 0, b, near(t, up.start(), up.end())));
        }
        ExpHit best = null;
        for (ExpHit h : hits) {
            if (best == null
                    || (h.nearExperience() && !best.nearExperience())
                    || (h.nearExperience() == best.nearExperience() && h.pos() < best.pos())) {
                best = h;
            }
        }
        if (best != null) return new Integer[] {best.min(), best.max()};
        if (FRESHER.matcher(t).find()) return new Integer[] {0, 1};
        return new Integer[] {null, null};
    }

    private static void collect(String t, Pattern p, List<ExpHit> out, boolean labelled) {
        Matcher m = p.matcher(t);
        while (m.find()) {
            if (companyAge(t, m.start())) continue;
            int a = Integer.parseInt(m.group(1));
            Integer b = null;
            if (m.groupCount() >= 2 && m.group(2) != null) b = Integer.parseInt(m.group(2));
            if (a > 25 || (b != null && (b < a || b > 30))) continue;
            out.add(new ExpHit(m.start(), a, b, labelled || near(t, m.start(), m.end())));
        }
    }

    private static boolean companyAge(String t, int start) {
        String before = t.substring(Math.max(0, start - 40), start);
        return NOT_EXPERIENCE_BEFORE.matcher(before).find();
    }

    private static boolean near(String t, int start, int end) {
        String around = t.substring(Math.max(0, start - 40), Math.min(t.length(), end + 40));
        return around.contains("experience") || around.contains(" exp") || around.contains("exp.");
    }
}
