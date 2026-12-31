package com.jobhunter.admin;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.model.AppSetting;
import com.jobhunter.repo.AppSettingRepository;
import com.jobhunter.service.SettingsStore;
import com.jobhunter.userdata.CityNames;
import com.jobhunter.util.NameLines;

/**
 * The parts of the site the admin words himself in Admin → Settings, without a code change:
 * <ul>
 *   <li>Site texts: the app name and tagline (header, tab titles, footer, sign-in pages), the landing page's headline
 *       and sub-line (SiteTexts);</li>
 *   <li>Suggestions for job seekers: the "Pick your skills" chips of the Jobs page ("Spring Boot = springboot,
 *       spring-boot": a skill and its other names) and the target role ideas of the Profile page, one per line;</li>
 *   <li>Cities: the Jobs page's Location filter, one city per line with its other names (userdata.CityNames).</li>
 * </ul>
 * Each is one AppSetting row ("site.app-name", "site.skills", "site.cities", ...). An empty box, or one that says just
 * what the default says, saves nothing: the default applies, so a later default change reaches it too.
 * Everything is checked before it is saved, and the message names the box and the line. Every page needs the texts,
 * so they are kept for a minute (a save replaces them at once); the cities are handed to CityNames, which the
 * Location filter reads from memory.
 */
@Service
public class SiteSettingsService {

    /** How long the texts and lists are reused before they are read again; a save replaces them at once. */
    static final Duration KEPT_FOR = Duration.ofMinutes(1);

    static final String APP_NAME = "site.app-name";
    static final String TAGLINE = "site.tagline";
    static final String HEADLINE = "site.headline";
    static final String SUBLINE = "site.subline";
    static final String SKILLS = "site.skills";
    static final String ROLES = "site.roles";
    static final String CITIES = "site.cities";
    private static final List<String> ALL_SETTINGS = List.of(APP_NAME, TAGLINE, HEADLINE, SUBLINE, SKILLS, ROLES, CITIES);
    /** The longest list one setting holds: model/AppSetting keeps at most 2000 characters (about 60 cities). */
    static final int MAX_LIST_LENGTH = 2000;

    /** A skill chip: a name and up to 8 other names of up to 40 characters, as POST /api/skills keeps them. */
    static final NameLines.Rules SKILL_RULES = new NameLines.Rules("skill", "skills", 60, 40, 8,
            Pattern.compile("[^,]+"), "letters, digits, spaces and signs like + # . / - (no commas)");
    /** A target role: up to 60 characters, as the job preferences keep them (service/ProfileService). */
    static final NameLines.Rules ROLE_RULES = new NameLines.Rules("role", "roles", 60, 60, 0,
            Pattern.compile("[^,]+"), "letters, digits, spaces and signs (no commas)");

    /** The chips of "Pick your skills" before the admin changes them. */
    public static final String DEFAULT_SKILLS = String.join("\n",
            "Java", "Spring Boot = springboot, spring-boot", "Salesforce = sfdc", "Apex", "LWC = lightning web component",
            "Python", "JavaScript", "TypeScript", "React = reactjs, react.js", "Angular", "Node.js = nodejs", "SQL",
            "Data analyst = data analysis, power bi, tableau", "Testing = qa, tester, quality assurance, sdet, selenium",
            "DevOps = ci/cd, jenkins, kubernetes", "AWS", "C++ = cpp", "C# = .net, dotnet, asp.net", "Android = kotlin",
            "Golang", "Machine learning = ml");

    /** The target role ideas of the Profile page before the admin changes them. */
    public static final String DEFAULT_ROLES = String.join("\n",
            "Software Engineer", "Java Developer", "Python Developer", "Frontend Developer", "Full Stack Developer",
            "Salesforce Developer", "QA Engineer", "DevOps Engineer", "Data Analyst", "Data Engineer", "Business Analyst",
            "Product Manager", "UI UX Designer", "Digital Marketing Executive", "Sales Executive", "Accountant",
            "HR Executive", "Customer Support Executive", "Mechanical Engineer", "Civil Engineer", "Teacher");

    /** One skill chip: its name and its other names ("springboot, spring-boot"), as POST /api/skills takes them. */
    public record SkillIdea(String name, String aliases) {}

    /** What everybody may read (GET /api/site/settings): the texts, the suggestions and the cities. Nothing else. */
    public record PublicSettings(String appName, String tagline, String headline, String subline,
                                 List<SkillIdea> skills, List<String> roles, List<String> cities) {}

    /**
     * The admin's form (GET and PUT /api/admin/site-settings): the texts and the three lists as in use (one item per
     * line), their defaults (an emptied box goes back to them) and the limits of every box.
     */
    public record AdminView(SiteTexts texts, SiteTexts defaults, String skills, String roles, String cities,
                            String defaultSkills, String defaultRoles, String defaultCities, Map<String, Integer> limits) {}

    /** Everything as read at one moment: the texts in use and the lists, as text and as items. */
    private record Snapshot(SiteTexts texts, String skillsText, String rolesText, String citiesText,
                            List<SkillIdea> skills, List<String> roles, Instant readAt) {}

    private final AppSettingRepository settingRepo;
    private final SettingsStore settings;
    private volatile Snapshot kept;

    public SiteSettingsService(AppSettingRepository settingRepo, SettingsStore settings) {
        this.settingRepo = settingRepo;
        this.settings = settings;
    }

    /**
     * At start-up the Location filter gets the admin's saved cities (until then it has the default list). A database
     * that cannot be read now never stops the start: the defaults stay until the next page reads everything again.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void useSavedCities() {
        try {
            kept = read();
        } catch (RuntimeException e) {
            kept = null;
        }
    }

    // ------------------------------------------------------------------ reading

    /** The texts every page shows. Read again at most once a minute. */
    public SiteTexts texts() {
        return snapshot().texts();
    }

    /**
     * Like texts(), but never fails: a page must show even when the database cannot be read (an error page may be
     * there for that very reason). It then shows the default texts.
     */
    public SiteTexts textsOrDefaults() {
        try {
            return texts();
        } catch (RuntimeException e) {
            return SiteTexts.DEFAULTS;
        }
    }

    /** The texts, the skill chips, the role ideas and the city names, for everybody. */
    public PublicSettings publicSettings() {
        Snapshot now = snapshot();
        SiteTexts texts = now.texts();
        return new PublicSettings(texts.appName(), texts.tagline(), texts.headline(), texts.subline(), now.skills(),
                now.roles(), CityNames.cityNames());
    }

    /** The admin's form: everything as in use, the defaults and the limits. */
    public AdminView adminView() {
        Snapshot now = snapshot();
        SiteTexts defaults = new SiteTexts(SiteTexts.DEFAULT_APP_NAME, SiteTexts.DEFAULT_TAGLINE,
                SiteTexts.DEFAULT_HEADLINE, SiteTexts.defaultSubline(now.texts().appName()));
        Map<String, Integer> limits = Map.of("appName", SiteTexts.MAX_APP_NAME, "tagline", SiteTexts.MAX_TAGLINE,
                "headline", SiteTexts.MAX_HEADLINE, "subline", SiteTexts.MAX_SUBLINE, "skills", SKILL_RULES.maxLines(),
                "roles", ROLE_RULES.maxLines(), "cities", CityNames.RULES.maxLines(), "lineLength", CityNames.MAX_TYPED_LENGTH,
                "listLength", MAX_LIST_LENGTH);
        return new AdminView(now.texts(), defaults, now.skillsText(), now.rolesText(), now.citiesText(), DEFAULT_SKILLS,
                DEFAULT_ROLES, CityNames.DEFAULT_LINES, limits);
    }

    // ------------------------------------------------------------------ changing

    /**
     * Saves the four texts; an empty one goes back to its default. The default sub-line names the app, so a sub-line
     * that is still the default for the old name counts as the default too (it then names the new one).
     */
    @Transactional
    public AdminView changeTexts(SiteTexts typed) {
        SiteTexts asTyped = typed == null ? new SiteTexts(null, null, null, null) : typed;
        String oldName = texts().appName();
        String appName = checkedText(asTyped.appName(), "App name", SiteTexts.MAX_APP_NAME, SiteTexts.DEFAULT_APP_NAME);
        String tagline = checkedText(asTyped.tagline(), "Tagline", SiteTexts.MAX_TAGLINE, SiteTexts.DEFAULT_TAGLINE);
        String headline = checkedText(asTyped.headline(), "Headline", SiteTexts.MAX_HEADLINE, SiteTexts.DEFAULT_HEADLINE);
        String newName = appName == null ? SiteTexts.DEFAULT_APP_NAME : appName;
        String subline = checkedText(asTyped.subline(), "Sub-line", SiteTexts.MAX_SUBLINE, SiteTexts.defaultSubline(newName));
        if (SiteTexts.defaultSubline(oldName).equals(subline)) subline = null;
        settings.set(APP_NAME, appName);
        settings.set(TAGLINE, tagline);
        settings.set(HEADLINE, headline);
        settings.set(SUBLINE, subline);
        kept = read();
        return adminView();
    }

    /** Saves the skill chips and the role ideas, one per line; an empty box goes back to the default list. */
    @Transactional
    public AdminView changeSuggestions(String skills, String roles) {
        String skillsText = checkedList(skills, SKILL_RULES, DEFAULT_SKILLS, "Skills");
        String rolesText = checkedList(roles, ROLE_RULES, DEFAULT_ROLES, "Target roles");
        settings.set(SKILLS, skillsText);
        settings.set(ROLES, rolesText);
        kept = read();
        return adminView();
    }

    /** Saves the cities of the Location filter, one per line; the filter uses them at once. Empty = the default list. */
    @Transactional
    public AdminView changeCities(String cities) {
        settings.set(CITIES, checkedList(cities, CityNames.RULES, CityNames.DEFAULT_LINES, "Cities"));
        kept = read();
        return adminView();
    }

    // ------------------------------------------------------------------ the checks

    /** The text tidied up, null when empty or the same as the default; IllegalArgumentException when too long. */
    static String checkedText(String typed, String label, int maxLength, String defaultText) {
        String text = NameLines.tidy(typed);
        if (text.length() > maxLength) {
            throw new IllegalArgumentException(label + " is too long: at most " + maxLength + " characters");
        }
        return text.isEmpty() || text.equals(defaultText) ? null : text;
    }

    /**
     * The list as it is saved (one item per line, tidied), null when the box is empty or holds the default list;
     * IllegalArgumentException naming the box and the line when one breaks a rule.
     */
    static String checkedList(String typed, NameLines.Rules rules, String defaultText, String box) {
        if (NameLines.tidy(typed).isEmpty()) return null;
        String text;
        try {
            text = NameLines.textOf(NameLines.parse(typed, rules));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(box + " · " + e.getMessage(), e);
        }
        if (text.length() > MAX_LIST_LENGTH) {
            throw new IllegalArgumentException(box + " · the list is too long: at most " + MAX_LIST_LENGTH
                    + " characters in all, now " + text.length() + ". Remove some lines or other names.");
        }
        return text.equals(defaultText) ? null : text;
    }

    // ------------------------------------------------------------------ the saved values

    private Snapshot snapshot() {
        Snapshot now = kept;
        if (now != null && now.readAt().plus(KEPT_FOR).isAfter(Instant.now())) return now;
        now = read();
        kept = now;
        return now;
    }

    /** Everything in one query; a value edited by hand in the database that breaks a rule counts as empty. */
    private Snapshot read() {
        Map<String, String> stored = new HashMap<>();
        for (AppSetting setting : settingRepo.findAllById(ALL_SETTINGS)) stored.put(setting.getName(), setting.getValue());
        SiteTexts texts = SiteTexts.withDefaults(storedText(stored, APP_NAME, SiteTexts.MAX_APP_NAME),
                storedText(stored, TAGLINE, SiteTexts.MAX_TAGLINE), storedText(stored, HEADLINE, SiteTexts.MAX_HEADLINE),
                storedText(stored, SUBLINE, SiteTexts.MAX_SUBLINE));
        List<NameLines.Line> skillLines = storedList(stored.get(SKILLS), SKILL_RULES, DEFAULT_SKILLS);
        List<NameLines.Line> roleLines = storedList(stored.get(ROLES), ROLE_RULES, DEFAULT_ROLES);
        List<NameLines.Line> cityLines = storedList(stored.get(CITIES), CityNames.RULES, CityNames.DEFAULT_LINES);
        String citiesText = NameLines.textOf(cityLines);
        CityNames.use(CityNames.parse(citiesText));
        List<SkillIdea> skills = new ArrayList<>();
        for (NameLines.Line line : skillLines) skills.add(new SkillIdea(line.name(), String.join(", ", line.others())));
        List<String> roles = new ArrayList<>();
        for (NameLines.Line line : roleLines) roles.add(line.name());
        return new Snapshot(texts, NameLines.textOf(skillLines), NameLines.textOf(roleLines), citiesText,
                List.copyOf(skills), List.copyOf(roles), Instant.now());
    }

    private static String storedText(Map<String, String> stored, String name, int maxLength) {
        String text = NameLines.tidy(stored.get(name));
        return text.isEmpty() || text.length() > maxLength ? null : text;
    }

    private static List<NameLines.Line> storedList(String stored, NameLines.Rules rules, String defaultText) {
        if (stored != null && !stored.isBlank()) {
            try {
                return NameLines.parse(stored, rules);
            } catch (IllegalArgumentException e) {
                // edited by hand and wrong: the default list applies until the admin saves a right one
            }
        }
        return NameLines.parse(defaultText, rules);
    }
}
