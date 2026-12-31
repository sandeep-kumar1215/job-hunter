package com.jobhunter.service;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import com.jobhunter.model.ProfileSetting.JobType;
import com.jobhunter.util.Text;

/**
 * How many years of experience a posting asks for, as a range the Jobs page's Experience filter can use
 * (Job.expMinYears / expMaxYears; null = it does not say). In this order:
 * <ol>
 *   <li>an internship asks for none: 0-0;</li>
 *   <li>years written in the title: "SDE-1 (0-2 years)" -> 0-2;</li>
 *   <li>years written in the text, as MatchService reads them for the score ("3+ years of experience" -> 3 and up,
 *       "freshers can apply" -> 0-1): what the posting says beats what its title suggests;</li>
 *   <li>the level the title names, when no number is given: "Graduate Analyst" -> 0-1, "Junior" or "Engineer I" ->
 *       0-2, "Senior" -> 4 and up, "Lead" -> 6 and up, "Principal" -> 10 and up (see TITLE_LEVELS);</li>
 *   <li>otherwise unknown.</li>
 * </ol>
 */
public final class ExperienceClassifier {

    /** A range of years: max null = no upper end ("5+ years"); both null = the posting does not say. */
    public record Years(Integer min, Integer max) {
        public static final Years UNKNOWN = new Years(null, null);
        public static final Years NONE = new Years(0, 0);
    }

    /** One level word of a title and the years it stands for. */
    private record Level(Pattern words, Years years) {}

    /**
     * Level words of titles, the most telling first: the first that fits decides ("Associate Director" is a
     * director, "Senior Engineer II" is senior). Typical years for such posts in India and abroad.
     */
    private static final List<Level> TITLE_LEVELS = List.of(
            level("assistant manager", 2, null),
            level("associate (?:product|program|project) manager", 0, 2),
            level("vice president|vp|svp|evp", 15, null),
            level("director", 12, null),
            level("head of", 10, null),
            level("principal", 10, null),
            level("staff (?:engineer|software|scientist|developer|data|machine learning|ml|product|designer)", 8, null),
            level("architect", 8, null),
            level("lead(?! generation)|tech lead|team lead|leader", 6, null),
            level("manager", 5, null),
            level("senior|sr", 4, null),
            level("(?:engineer|developer|sde|analyst|scientist|consultant|programmer|associate) (?:iii|3)", 5, null),
            level("(?:engineer|developer|sde|analyst|scientist|consultant|programmer|associate) (?:ii|2)", 2, 5),
            level("(?:engineer|developer|sde|analyst|scientist|consultant|programmer|associate) (?:i|1)", 0, 2),
            level("junior|jr", 0, 2),
            level("associate (?:software|engineer|developer|analyst|consultant|data|qa|test)", 0, 2),
            level("graduate|graduates|grad|new grad|campus|fresher|freshers|entry level|early career|"
                    + "recent graduate|working student|werkstudent|trainee", 0, 1));

    private ExperienceClassifier() {}

    /**
     * The years the posting asks for.
     *
     * @param title    its title as written
     * @param foundMin the years MatchService read in the whole posting (Match.expMin, Job.expMin), or null
     * @param foundMax the upper end it read, or null
     * @param type     its type (JobTypeClassifier): an internship asks for no years
     */
    public static Years yearsAsked(String title, Integer foundMin, Integer foundMax, JobType type) {
        if (type == JobType.INTERNSHIP) return Years.NONE;
        Integer[] inTitle = MatchService.experience(title == null ? "" : title.toLowerCase(Locale.ROOT));
        if (inTitle[0] != null) return new Years(inTitle[0], inTitle[1]);
        if (foundMin != null) return new Years(foundMin, foundMax);
        return levelOf(Text.norm(title));
    }

    /** The years the level words of a (normalised) title stand for; unknown without such words. */
    static Years levelOf(String title) {
        for (Level level : TITLE_LEVELS) {
            if (level.words().matcher(title).find()) return level.years();
        }
        return Years.UNKNOWN;
    }

    private static Level level(String words, int min, Integer max) {
        return new Level(Pattern.compile("(?<![a-z0-9])(?:" + words + ")(?![a-z0-9])"), new Years(min, max));
    }
}
