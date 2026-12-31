package com.jobhunter.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.config.AppProperties;
import com.jobhunter.model.ProfileSetting;
import com.jobhunter.model.ProfileSetting.ExperienceLevel;
import com.jobhunter.model.ProfileSetting.JobType;
import com.jobhunter.model.Skill;
import com.jobhunter.repo.ProfileSettingRepository;
import com.jobhunter.repo.SkillRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserService;
import com.jobhunter.security.CurrentUser;
import com.jobhunter.userdata.ProfileChangedEvent;
import com.jobhunter.util.Text;

/**
 * Each user's skills, search profile and job preferences (Skills tab). A change publishes ProfileChangedEvent, so that
 * user's jobs are re-scored in the background. The refresh searches with the admin's words plus the target roles and
 * skills most users share (see searchTerms()), so the catalogue also collects jobs for visitors in other fields.
 */
@Service
public class ProfileService {

    public record SkillInput(String name, Integer weight, Boolean core, Boolean searchable, String aliases) {}

    public record ProfileInput(Integer minExperience, Integer maxExperience, String extraSearchTerms, Integer maxSearchTerms,
                               Boolean skillMode, String generalSearchTerms) {}

    /**
     * "What jobs do you want?" as the page sends it; null = keep as it is. targetRoles and avoidWords are comma
     * separated ("data analyst, business analyst"); experienceLevel "" removes the level; jobTypes are JobType names;
     * regions are the keys of "Where I want to work" ("europe", "japan"; India is always included).
     */
    public record PreferencesInput(String targetRoles, String experienceLevel, String education, String avoidWords,
                                   List<String> jobTypes, List<String> regions) {

        /** Without "Where I want to work": the regions stay as they are. */
        public PreferencesInput(String targetRoles, String experienceLevel, String education, String avoidWords,
                                List<String> jobTypes) {
            this(targetRoles, experienceLevel, education, avoidWords, jobTypes, null);
        }
    }

    /** One experience level and the years it stands for (the page shows "Fresher · 0–1 years"). */
    public record LevelOption(String name, int minYears, int maxYears) {}

    /** One choice of "Where I want to work": India (always on) or one of the admin's regions abroad (Regions). */
    public record RegionOption(String key, String label) {}

    /**
     * A user's preferences as the page shows them, with his experience range (the fine setting), the application.yml
     * exclusions that apply at his level while he has no target roles (MatchService.defaultAvoidWords; his own words to
     * avoid come on top), rescoring: true in the answer to a save, whose re-score has just started in the background,
     * and "Where I want to work": his regions (India first, always) and the choices.
     */
    public record PreferencesView(String targetRoles, String experienceLevel, String education, String avoidWords,
                                  List<String> jobTypes, int minExperience, int maxExperience, List<LevelOption> levels,
                                  List<String> defaultAvoidWords, boolean rescoring, List<String> regions,
                                  List<RegionOption> regionOptions) {}

    /** Most skills one user may have: every skill is checked against every job, so each one costs scoring time. */
    public static final int MAX_SKILLS = 50;
    /** At most this many search words that users share are added to the admin's own for the refresh. */
    public static final int MAX_SHARED_TERMS = 15;
    private static final int MAX_SKILL_NAME = 60;
    private static final int MIN_WEIGHT = 1;
    private static final int MAX_WEIGHT = 25;
    private static final int DEFAULT_WEIGHT = 10;
    private static final int MAX_TERMS_TEXT = 2000;
    private static final int MAX_TERM_LENGTH = 60;
    private static final int MAX_TARGET_ROLES = 10;
    private static final int MAX_ROLE_LENGTH = 60;
    private static final int MAX_AVOID_WORDS = 15;
    private static final int MAX_AVOID_WORD_LENGTH = 40;
    private static final int MAX_EDUCATION_LENGTH = 200;
    /** Longest text of target roles or words to avoid that is read at all (the limits above allow about 650). */
    private static final int MAX_LIST_TEXT = 2000;
    /** Control characters (a NUL byte makes PostgreSQL refuse the row): replaced by a space in what users type. */
    private static final String CONTROL_CHARACTERS = "\\p{Cntrl}";
    /** Searched for when a user has no words at all. */
    private static final String DEFAULT_TERM = "software engineer";
    /**
     * The refresh asks for its search words once per company: they are counted again after this long, or at once
     * after a change made here.
     */
    private static final Duration SHARED_TERMS_MAX_AGE = Duration.ofMinutes(5);
    /** Skills of application.yml that also become search terms when they are seeded. */
    private static final Set<String> SEARCHABLE_DEFAULTS = Set.of("java", "spring boot", "salesforce", "apex", "microservices");

    /** The refresh's search words and when they were counted. */
    private record CountedTerms(List<String> terms, Instant countedAt) {}

    private final SkillRepository skills;
    private final ProfileSettingRepository settings;
    private final AppProperties props;
    private final CurrentUser currentUser;
    private final AppUserService users;
    private final ApplicationEventPublisher events;
    /** Null = count again on the next refresh request. */
    private volatile CountedTerms refreshTerms;

    public ProfileService(SkillRepository skills, ProfileSettingRepository settings, AppProperties props,
                          CurrentUser currentUser, AppUserService users, ApplicationEventPublisher events) {
        this.skills = skills;
        this.settings = settings;
        this.props = props;
        this.currentUser = currentUser;
        this.users = users;
        this.events = events;
    }

    // ------------------------------------------------------------------ reading

    /** The user's skills, strongest first. Before the first account exists (null): the application.yml skills. */
    public List<Skill> list(Long userId) {
        if (userId == null) return defaultSkills();
        return skills.findByUserIdOrderByWeightDescNameAsc(userId);
    }

    /** The skills of whoever is asking (in a background job: the admin's). */
    public List<Skill> list() {
        return list(currentUser.idOrAdmin());
    }

    public boolean hasSkills(Long userId) {
        return userId != null && skills.existsByUserId(userId);
    }

    /** The user's profile; a user who never saved one gets the application.yml defaults. */
    public ProfileSetting setting(Long userId) {
        return settings.findById(userId).orElseGet(() -> defaultSetting(userId));
    }

    private ProfileSetting defaultSetting(Long userId) {
        ProfileSetting ps = new ProfileSetting(userId);
        ps.setMinExperience(props.getProfile().getMinExperience());
        ps.setMaxExperience(props.getProfile().getMaxExperience());
        return ps;
    }

    public boolean skillMode(Long userId) {
        return userId == null || setting(userId).isSkillMode();
    }

    /** The user's job preferences ("What jobs do you want?"); NoSuchElementException for an id nobody has. */
    public PreferencesView preferences(Long userId) {
        if (users.findById(userId).isEmpty()) throw new NoSuchElementException("No user with id " + userId);
        return view(setting(userId), false);
    }

    // ------------------------------------------------------------------ changing skills and profile

    @Transactional
    public Skill add(Long userId, SkillInput in) {
        String name = in.name() == null ? "" : in.name().trim();
        String key = Text.norm(name);
        if (key.isBlank() || key.length() > MAX_SKILL_NAME) {
            throw new IllegalArgumentException("Give the skill a name (up to " + MAX_SKILL_NAME + " characters)");
        }
        Skill s = skills.findByUserIdAndKeyName(userId, key).orElse(null);
        if (s == null) {
            if (skills.countByUserId(userId) >= MAX_SKILLS) {
                throw new IllegalArgumentException("You already have " + MAX_SKILLS + " skills: remove one before adding another");
            }
            s = new Skill();
        }
        s.setUserId(userId);
        s.setName(Text.cut(name, 80));
        s.setKeyName(key);
        s.setWeight(clamp(in.weight() == null ? DEFAULT_WEIGHT : in.weight(), MIN_WEIGHT, MAX_WEIGHT));
        s.setCore(in.core() != null ? in.core() : true);
        s.setSearchable(in.searchable() != null ? in.searchable() : true);
        s.setAliases(cleanAliases(in.aliases()));
        if (s.getCreatedAt() == null) s.setCreatedAt(Instant.now());
        Skill saved = skills.save(s);
        profileChanged(userId);
        return saved;
    }

    /** Changes one of the user's own skills; another user's skill id is "not found". */
    @Transactional
    public Optional<Skill> update(Long userId, Long skillId, SkillInput in) {
        Optional<Skill> found = skills.findByIdAndUserId(skillId, userId);
        if (found.isEmpty()) return found;
        Skill s = found.get();
        if (in.weight() != null) s.setWeight(clamp(in.weight(), MIN_WEIGHT, MAX_WEIGHT));
        if (in.core() != null) s.setCore(in.core());
        if (in.searchable() != null) s.setSearchable(in.searchable());
        if (in.aliases() != null) s.setAliases(cleanAliases(in.aliases()));
        skills.save(s);
        profileChanged(userId);
        return found;
    }

    /** Removes one of the user's own skills; false when he has no skill with that id. */
    @Transactional
    public boolean delete(Long userId, Long skillId) {
        Optional<Skill> found = skills.findByIdAndUserId(skillId, userId);
        if (found.isEmpty()) return false;
        skills.delete(found.get());
        profileChanged(userId);
        return true;
    }

    /** Saves the user's profile. Only a new experience range changes his scores (and starts a re-score). */
    @Transactional
    public ProfileSetting updateProfile(Long userId, ProfileInput in) {
        ProfileSetting ps = setting(userId);
        int minBefore = ps.getMinExperience();
        int maxBefore = ps.getMaxExperience();
        if (in.minExperience() != null) ps.setMinExperience(clamp(in.minExperience(), 0, 30));
        if (in.maxExperience() != null) ps.setMaxExperience(clamp(in.maxExperience(), 0, 40));
        if (ps.getMaxExperience() < ps.getMinExperience()) ps.setMaxExperience(ps.getMinExperience());
        if (in.extraSearchTerms() != null) ps.setExtraSearchTerms(Text.cut(in.extraSearchTerms(), MAX_TERMS_TEXT));
        if (in.maxSearchTerms() != null) ps.setMaxSearchTerms(clamp(in.maxSearchTerms(), 1, 12));
        if (in.skillMode() != null) ps.setSkillMode(in.skillMode());
        if (in.generalSearchTerms() != null) ps.setGeneralSearchTerms(Text.cut(in.generalSearchTerms(), MAX_TERMS_TEXT));
        ProfileSetting saved = settings.save(ps);
        refreshTerms = null;   // his search words may have changed
        if (saved.getMinExperience() != minBefore || saved.getMaxExperience() != maxBefore) {
            events.publishEvent(new ProfileChangedEvent(userId));
        }
        return saved;
    }

    /** Gives the user the skills of application.yml (the admin of a new installation). Returns how many. */
    @Transactional
    public int seedDefaultSkills(Long userId) {
        List<Skill> defaults = defaultSkills();
        for (Skill s : defaults) {
            s.setUserId(userId);
            skills.save(s);
        }
        profileChanged(userId);
        return defaults.size();
    }

    /** After a change of a user's skills or preferences: his jobs are re-scored, the shared search words counted again. */
    private void profileChanged(Long userId) {
        refreshTerms = null;
        events.publishEvent(new ProfileChangedEvent(userId));
    }

    /** The skills of application.yml as (unsaved) Skill rows. */
    private List<Skill> defaultSkills() {
        AppProperties.Profile p = props.getProfile();
        Set<String> core = new LinkedHashSet<>();
        for (String c : p.getCoreSkills()) core.add(Text.norm(c));
        Set<String> seen = new LinkedHashSet<>();
        List<Skill> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : p.getSkills().entrySet()) {
            String key = Text.norm(e.getKey());
            if (key.isBlank() || !seen.add(key)) continue;
            Skill s = new Skill();
            s.setName(pretty(e.getKey()));
            s.setKeyName(key);
            s.setWeight(e.getValue());
            s.setCore(core.contains(key));
            s.setSearchable(SEARCHABLE_DEFAULTS.contains(key));
            if (key.equals("spring boot")) s.setAliases("springboot, spring-boot");
            if (key.equals("lwc")) s.setAliases("lightning web component");
            s.setCreatedAt(Instant.now());
            out.add(s);
        }
        return out;
    }

    private static String pretty(String key) {
        String k = key.trim();
        return switch (k.toLowerCase(Locale.ROOT)) {
            case "sql", "aws", "lwc", "soql", "sfdc", "jpa" -> k.toUpperCase(Locale.ROOT);
            case "rest api" -> "REST API";
            case "junit" -> "JUnit";
            default -> String.join(" ", Arrays.stream(k.split(" "))      // "spring boot" -> "Spring Boot"
                    .map(w -> w.isEmpty() ? w : Character.toUpperCase(w.charAt(0)) + w.substring(1)).toList());
        };
    }

    // ------------------------------------------------------------------ job preferences

    /**
     * Saves the user's job preferences. Each of them changes his scores, so saving always re-scores his jobs (in the
     * background). Choosing another experience level sets his experience range to that level's years.
     */
    @Transactional
    public PreferencesView updatePreferences(Long userId, PreferencesInput in) {
        if (users.findById(userId).isEmpty()) throw new NoSuchElementException("No user with id " + userId);
        ProfileSetting ps = setting(userId);
        if (in.targetRoles() != null) {
            ps.setTargetRoles(cleanList(in.targetRoles(), MAX_TARGET_ROLES, MAX_ROLE_LENGTH, "target roles"));
        }
        if (in.avoidWords() != null) {
            ps.setAvoidWords(cleanList(in.avoidWords(), MAX_AVOID_WORDS, MAX_AVOID_WORD_LENGTH, "words to avoid"));
        }
        if (in.education() != null) ps.setEducation(cleanEducation(in.education()));
        if (in.experienceLevel() != null) chooseLevel(ps, parseLevel(in.experienceLevel()));
        if (in.jobTypes() != null) ps.setJobTypes(cleanJobTypes(in.jobTypes()));
        if (in.regions() != null) ps.setWantedRegions(cleanRegions(in.regions()));
        ProfileSetting saved = settings.save(ps);
        profileChanged(userId);
        return view(saved, true);
    }

    /** A new level sets the experience range to its years. The same level again keeps a range he fine-tuned. */
    private static void chooseLevel(ProfileSetting ps, ExperienceLevel level) {
        if (level == ps.getExperienceLevel()) return;
        ps.setExperienceLevel(level);
        if (level == null) return;
        ps.setMinExperience(level.minYears());
        ps.setMaxExperience(level.maxYears());
    }

    /** "mid" -> MID; "" -> no level; anything else is refused with the choices. */
    private static ExperienceLevel parseLevel(String text) {
        String name = text.trim().toUpperCase(Locale.ROOT);
        if (name.isEmpty()) return null;
        for (ExperienceLevel level : ExperienceLevel.values()) {
            if (level.name().equals(name)) return level;
        }
        throw new IllegalArgumentException("Unknown experience level \"" + text.trim() + "\": use one of "
                + Arrays.toString(ExperienceLevel.values()));
    }

    /** ["full_time", "INTERNSHIP"] -> "FULL_TIME, INTERNSHIP"; at least one is needed. */
    private static String cleanJobTypes(List<String> names) {
        Set<JobType> types = EnumSet.noneOf(JobType.class);
        for (String name : names) {
            if (name == null || name.isBlank()) continue;
            types.add(parseJobType(name));
        }
        if (types.isEmpty()) throw new IllegalArgumentException("Pick at least one job type, e.g. FULL_TIME");
        List<String> stored = new ArrayList<>();
        for (JobType type : types) stored.add(type.name());
        return String.join(ProfileSetting.LIST_SEPARATOR, stored);
    }

    /**
     * ["europe", " JAPAN "] -> "europe, japan": the keys of the admin's regions, each once, in his order. India is
     * always included, so it is not stored; null when none is left (India only). Unknown keys are refused with the
     * choices.
     */
    private static String cleanRegions(List<String> keys) {
        Set<String> wanted = new HashSet<>();
        for (String key : keys) {
            if (key == null || key.isBlank() || Regions.INDIA_KEY.equalsIgnoreCase(key.trim())) continue;
            Regions.Region region = Regions.byKey(key).orElseThrow(() -> new IllegalArgumentException(
                    "Unknown region \"" + Text.cut(key.trim(), 40) + "\": pick from " + regionChoices()));
            wanted.add(region.key());
        }
        List<String> stored = new ArrayList<>();
        for (Regions.Region region : Regions.list()) {
            if (wanted.contains(region.key())) stored.add(region.key());
        }
        return stored.isEmpty() ? null : String.join(ProfileSetting.LIST_SEPARATOR, stored);
    }

    /** "India, Europe, USA, Middle East, Japan" */
    private static String regionChoices() {
        List<String> names = new ArrayList<>();
        for (RegionOption option : regionOptions()) names.add(option.label());
        return String.join(", ", names);
    }

    /** The choices of "Where I want to work": India first, then the admin's regions in his order. */
    private static List<RegionOption> regionOptions() {
        List<RegionOption> options = new ArrayList<>();
        options.add(new RegionOption(Regions.INDIA_KEY, Regions.INDIA_LABEL));
        for (Regions.Region region : Regions.list()) options.add(new RegionOption(region.key(), region.label()));
        return options;
    }

    /** His regions as the page shows them: India first (always), then the ones he picked that still exist. */
    private static List<String> regionsOf(ProfileSetting ps) {
        List<String> keys = new ArrayList<>();
        keys.add(Regions.INDIA_KEY);
        List<String> picked = ps.wantedRegionList();
        for (Regions.Region region : Regions.list()) {
            if (picked.contains(region.key())) keys.add(region.key());
        }
        return keys;
    }

    private static JobType parseJobType(String text) {
        String name = text.trim().toUpperCase(Locale.ROOT);
        for (JobType type : JobType.values()) {
            if (type.name().equals(name)) return type;
        }
        throw new IllegalArgumentException("Unknown job type \"" + text.trim() + "\": use one of " + Arrays.toString(JobType.values()));
    }

    /**
     * "Data Analyst,  data analyst , BA" -> "Data Analyst, BA": trimmed, each item once (in any case), within the
     * limits. An item without a letter or digit ("+", "!!") is dropped: it would match parts of other words. Null when
     * nothing is left (the user removed them all).
     */
    private static String cleanList(String text, int maxItems, int maxLength, String what) {
        if (text.length() > MAX_LIST_TEXT) {
            throw new IllegalArgumentException("Up to " + maxItems + " " + what + " of up to " + maxLength + " characters each");
        }
        Map<String, String> items = new LinkedHashMap<>();   // normalised -> as he typed it
        for (String part : text.split("[,\\n]")) {
            String item = part.replaceAll(CONTROL_CHARACTERS, " ").trim().replaceAll("\\s+", " ");
            String key = Text.norm(item);
            if (!key.matches(".*[a-z0-9].*")) continue;
            if (item.length() > maxLength) {
                throw new IllegalArgumentException("Each of your " + what + " can have up to " + maxLength
                        + " characters: shorten \"" + Text.cut(item, 30) + "\"");
            }
            items.putIfAbsent(key, item);
            if (items.size() > maxItems) {
                throw new IllegalArgumentException("Up to " + maxItems + " " + what + ": remove some before adding more");
            }
        }
        return items.isEmpty() ? null : String.join(ProfileSetting.LIST_SEPARATOR, items.values());
    }

    private static String cleanEducation(String text) {
        String education = text.replaceAll(CONTROL_CHARACTERS, " ").trim().replaceAll("\\s+", " ");
        if (education.length() > MAX_EDUCATION_LENGTH) {
            throw new IllegalArgumentException("Education can have up to " + MAX_EDUCATION_LENGTH + " characters, e.g. \"B.Tech CSE, MBA\"");
        }
        return education.isEmpty() ? null : education;
    }

    private PreferencesView view(ProfileSetting ps, boolean rescoring) {
        List<String> types = new ArrayList<>();
        for (JobType type : ps.jobTypeSet()) types.add(type.name());
        List<LevelOption> levels = new ArrayList<>();
        for (ExperienceLevel level : ExperienceLevel.values()) {
            levels.add(new LevelOption(level.name(), level.minYears(), level.maxYears()));
        }
        String level = ps.getExperienceLevel() == null ? "" : ps.getExperienceLevel().name();
        List<String> defaultAvoidWords = MatchService.defaultAvoidWords(props.getProfile().getTitleExclude(), ps.getExperienceLevel());
        return new PreferencesView(orEmpty(ps.getTargetRoles()), level, orEmpty(ps.getEducation()), orEmpty(ps.getAvoidWords()),
                types, ps.getMinExperience(), ps.getMaxExperience(), levels, defaultAvoidWords, rescoring, regionsOf(ps),
                regionOptions());
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    // ------------------------------------------------------------------ search terms

    /**
     * The words the refresh searches with (keyword sources, and company systems that take a search): the admin's own
     * words first, then up to MAX_SHARED_TERMS words that most users share (their target roles, or "<skill> developer").
     * So the catalogue also collects jobs for visitors whose field differs from the admin's.
     * Before the first account exists: application.yml's search-terms.
     */
    public List<String> searchTerms() {
        CountedTerms cached = refreshTerms;
        if (cached != null && cached.countedAt().plus(SHARED_TERMS_MAX_AGE).isAfter(Instant.now())) return cached.terms();
        List<String> terms = countRefreshTerms();
        refreshTerms = new CountedTerms(terms, Instant.now());
        return terms;
    }

    private List<String> countRefreshTerms() {
        AppUser admin = users.admin();
        List<String> terms = new ArrayList<>(admin == null ? props.getSearchTerms() : searchTerms(admin.getId()));
        Set<String> known = new HashSet<>();
        for (String term : terms) known.add(Text.norm(term));
        int added = 0;
        for (String shared : sharedTerms()) {
            if (added == MAX_SHARED_TERMS) break;
            if (known.add(Text.norm(shared))) {
                terms.add(shared);
                added++;
            }
        }
        return List.copyOf(terms);
    }

    /**
     * The words of every enabled user, the ones most users share first (then alphabetical, so the order is stable).
     * Two database reads for all users together, not two per user.
     */
    private List<String> sharedTerms() {
        Map<Long, List<Skill>> skillsByUser = new HashMap<>();
        for (Skill s : skills.findAll()) {
            if (s.getUserId() != null) skillsByUser.computeIfAbsent(s.getUserId(), id -> new ArrayList<>()).add(s);
        }
        Map<Long, ProfileSetting> settingByUser = new HashMap<>();
        for (ProfileSetting ps : settings.findAll()) settingByUser.put(ps.getUserId(), ps);
        Map<String, Integer> usersPerTerm = new HashMap<>();
        Map<String, String> spellingOf = new HashMap<>();
        for (AppUser user : users.listUsers()) {
            if (!user.isEnabled()) continue;
            ProfileSetting ps = settingByUser.getOrDefault(user.getId(), defaultSetting(user.getId()));
            for (String term : wantedTerms(ps, skillsByUser.getOrDefault(user.getId(), List.of()))) {
                String key = Text.norm(term);
                usersPerTerm.merge(key, 1, Integer::sum);
                spellingOf.putIfAbsent(key, term);
            }
        }
        List<String> keys = new ArrayList<>(usersPerTerm.keySet());
        keys.sort((a, b) -> {
            int byUsers = Integer.compare(usersPerTerm.get(b), usersPerTerm.get(a));   // most users first
            return byUsers != 0 ? byUsers : a.compareTo(b);
        });
        List<String> out = new ArrayList<>();
        for (String key : keys) out.add(spellingOf.get(key));
        return out;
    }

    /** One user's words for the shared list, each once: his target roles, or "<skill> developer" for his search skills. */
    private static Collection<String> wantedTerms(ProfileSetting ps, List<Skill> userSkills) {
        Map<String, String> terms = new LinkedHashMap<>();   // normalised -> as written
        for (String role : ps.targetRoleList()) terms.putIfAbsent(Text.norm(role), role);
        if (terms.isEmpty()) {
            for (Skill s : userSkills) {
                if (!s.isSearchable()) continue;
                String term = termFor(s.getName());
                terms.putIfAbsent(Text.norm(term), term);
            }
        }
        terms.remove("");
        return terms.values();
    }

    /** The search words of whoever is asking (in a background job: the admin's), e.g. for the portal links. */
    public List<String> currentUserSearchTerms() {
        return searchTerms(currentUser.idOrAdmin());
    }

    /**
     * One user's own search words (his Skills tab shows them): his target roles and extra terms, plus "<skill> developer"
     * for his search skills while he has no target roles. With "Match my skills" off: his general terms only.
     */
    public List<String> searchTerms(Long userId) {
        if (userId == null) return props.getSearchTerms();
        ProfileSetting ps = setting(userId);
        LinkedHashSet<String> terms = new LinkedHashSet<>();
        if (!ps.isSkillMode()) {
            // General search: the general terms only (skills are not used to search or filter)
            addLines(terms, ps.getGeneralSearchTerms());
        } else {
            List<String> roles = ps.targetRoleList();
            terms.addAll(roles);
            addLines(terms, ps.getExtraSearchTerms());
            if (roles.isEmpty()) {   // with roles, skills only score jobs: "Excel developer" is no job title
                for (Skill s : list(userId)) {
                    if (s.isSearchable()) terms.add(termFor(s.getName()));
                }
            }
        }
        if (terms.isEmpty()) terms.add(DEFAULT_TERM);
        List<String> out = new ArrayList<>(terms);
        return out.size() > ps.getMaxSearchTerms() ? out.subList(0, ps.getMaxSearchTerms()) : out;
    }

    private static void addLines(LinkedHashSet<String> into, String text) {
        if (text == null) return;
        for (String line : text.split("[\\r\\n,]+")) {
            String t = line.trim();
            if (!t.isEmpty() && t.length() <= MAX_TERM_LENGTH) into.add(t);
        }
    }

    /** "Java" -> "Java developer"; "Software Engineer" stays as it is. */
    public static String termFor(String skill) {
        String s = skill.trim();
        String l = s.toLowerCase(Locale.ROOT);
        return l.contains("developer") || l.contains("engineer") || l.contains("sde") ? s : s + " developer";
    }

    /** Words for sources that take single-word tags (Jobicy), from the skills of whoever is asking. */
    public List<String> tags() {
        List<String> out = new ArrayList<>();
        for (Skill s : list()) {
            if (s.isSearchable() && out.size() < 4) out.add(s.getKeyName().replace(' ', '-'));
        }
        if (out.isEmpty()) out.add("backend");
        return out;
    }

    private static String cleanAliases(String raw) {
        if (raw == null) return null;
        String joined = String.join(", ", Arrays.stream(raw.split(",")).map(String::trim)
                .filter(a -> !a.isEmpty() && a.length() <= 40).limit(8).toList());
        return joined.isEmpty() ? null : joined;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
