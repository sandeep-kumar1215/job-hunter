package com.jobhunter.model;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * One user's search profile: experience range, extra search terms and his job preferences ("What jobs do you want?":
 * target roles, experience level, education, words to avoid, job types). One row per user.
 * The key is the user's id. Its column keeps the name "id" from the single-user version, whose only row (id 1)
 * therefore belongs to the first user, the admin (JobsMigration handles the rare case where the admin is not 1).
 * A user who never set target roles keeps them empty: MatchService then uses application.yml's developer lists.
 */
@Entity
@Table(name = "profile_setting")
public class ProfileSetting {

    /** How much experience a user has. Each level stands for a range of years, which he can then fine-tune. */
    public enum ExperienceLevel {
        INTERNSHIP(0, 0), FRESHER(0, 1), JUNIOR(1, 3), MID(3, 6), SENIOR(6, 20);

        private final int minYears;
        private final int maxYears;

        ExperienceLevel(int minYears, int maxYears) {
            this.minYears = minYears;
            this.maxYears = maxYears;
        }

        public int minYears() { return minYears; }
        public int maxYears() { return maxYears; }
    }

    /** The kinds of job a user wants. */
    public enum JobType { FULL_TIME, INTERNSHIP, CONTRACT, PART_TIME }

    /** The id of the only row of the single-user version. */
    public static final long LEGACY_ID = 1L;
    /** List preferences are stored as text, one item after the other: "data analyst, business analyst". */
    public static final String LIST_SEPARATOR = ", ";

    @Id
    @Column(name = "id")
    private Long userId;

    private int minExperience = 0;
    private int maxExperience = 4;

    /** Extra search terms, one per line (added to the ones built from your skills). */
    @Column(length = 2000)
    private String extraSearchTerms = "";

    /** Max search terms used per refresh (keeps request volume polite). */
    private int maxSearchTerms = 6;

    /** "Match my skills": ON = search and show jobs for your skills; OFF = general search, show everything. */
    @Column(columnDefinition = "boolean default true")
    private boolean skillMode = true;

    /** Search terms used when "Match my skills" is OFF, one per line. */
    @Column(length = 2000)
    private String generalSearchTerms = "software engineer\ndeveloper";

    /** The jobs he wants, e.g. "data analyst, business analyst". Empty: application.yml's developer titles. */
    @Column(length = 700)
    private String targetRoles;

    /** Null until he picks one. Picking a level sets minExperience / maxExperience, which stay the fine setting. */
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private ExperienceLevel experienceLevel;

    /** Free text, e.g. "B.Tech CSE" or "MBA": a posting that asks for one of his degrees gets a few points. */
    @Column(length = 200)
    private String education;

    /**
     * Title words he never wants, e.g. "sales, night shift". With target roles only these leave titles out; without
     * roles they come on top of application.yml's title-exclude list (see MatchService.defaultAvoidWords).
     */
    @Column(length = 700)
    private String avoidWords;

    /** The job types he wants, e.g. "FULL_TIME, INTERNSHIP". Empty (an old row): full-time only. */
    @Column(length = 100)
    private String jobTypes = JobType.FULL_TIME.name();

    /**
     * "Where I want to work": the keys of the admin's regions abroad he wants besides India (service.Regions), e.g.
     * "europe, japan". Empty: India only. India is always included, as everybody's main list; a job in one of these
     * regions can be one of his matches (MatchService).
     */
    @Column(length = 300)
    private String wantedRegions;

    protected ProfileSetting() {
        // for JPA
    }

    public ProfileSetting(Long userId) {
        this.userId = userId;
    }

    // ------------------------------------------------------------------ preferences as lists

    /** His target roles as he typed them; empty when he has none. */
    public List<String> targetRoleList() {
        return splitList(targetRoles);
    }

    /** His words to avoid; empty when he has none. */
    public List<String> avoidWordList() {
        return splitList(avoidWords);
    }

    /** The job types he wants; full-time when the column is empty (rows from before job types existed). */
    public Set<JobType> jobTypeSet() {
        List<String> names = splitList(jobTypes);
        Set<JobType> types = EnumSet.noneOf(JobType.class);
        for (JobType type : JobType.values()) {
            if (names.contains(type.name())) types.add(type);
        }
        if (types.isEmpty()) types.add(JobType.FULL_TIME);
        return types;
    }

    /** The keys of the regions abroad he wants, in lower case ("europe"); empty for India only. */
    public List<String> wantedRegionList() {
        List<String> keys = new ArrayList<>();
        for (String key : splitList(wantedRegions)) keys.add(key.toLowerCase(Locale.ROOT));
        return keys;
    }

    /** True when he looks for internships: as his experience level or as one of his job types. */
    public boolean wantsInternships() {
        return experienceLevel == ExperienceLevel.INTERNSHIP || jobTypeSet().contains(JobType.INTERNSHIP);
    }

    /** "a, b , ,c" -> [a, b, c]. */
    private static List<String> splitList(String text) {
        List<String> items = new ArrayList<>();
        if (text == null) return items;
        for (String item : text.split(",")) {
            if (!item.isBlank()) items.add(item.trim());
        }
        return items;
    }

    // ------------------------------------------------------------------ getters and setters

    public Long getUserId() { return userId; }
    public boolean isSkillMode() { return skillMode; }
    public void setSkillMode(boolean v) { this.skillMode = v; }
    public String getGeneralSearchTerms() { return generalSearchTerms; }
    public void setGeneralSearchTerms(String v) { this.generalSearchTerms = v; }
    public int getMinExperience() { return minExperience; }
    public void setMinExperience(int v) { this.minExperience = v; }
    public int getMaxExperience() { return maxExperience; }
    public void setMaxExperience(int v) { this.maxExperience = v; }
    public String getExtraSearchTerms() { return extraSearchTerms; }
    public void setExtraSearchTerms(String v) { this.extraSearchTerms = v; }
    public int getMaxSearchTerms() { return maxSearchTerms; }
    public void setMaxSearchTerms(int v) { this.maxSearchTerms = v; }
    public String getTargetRoles() { return targetRoles; }
    public void setTargetRoles(String v) { this.targetRoles = v; }
    public ExperienceLevel getExperienceLevel() { return experienceLevel; }
    public void setExperienceLevel(ExperienceLevel v) { this.experienceLevel = v; }
    public String getEducation() { return education; }
    public void setEducation(String v) { this.education = v; }
    public String getAvoidWords() { return avoidWords; }
    public void setAvoidWords(String v) { this.avoidWords = v; }
    public String getJobTypes() { return jobTypes; }
    public void setJobTypes(String v) { this.jobTypes = v; }
    public String getWantedRegions() { return wantedRegions; }
    public void setWantedRegions(String v) { this.wantedRegions = v; }
}
