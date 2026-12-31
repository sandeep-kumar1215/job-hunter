package com.jobhunter.service;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.jobhunter.model.ProfileSetting.JobType;
import com.jobhunter.util.Text;

/**
 * What type of job a posting is: an internship, a contract, a part-time or (what most postings are without saying so)
 * a full-time job. The title decides first ("Software Engineering Intern", "Contract Java Developer"), then a label in
 * the text ("Employment type: Internship"), then a few phrases that only such postings use ("6 months internship",
 * "on a contract basis"). The words are tested on normalised text (util/Text.norm: "Co-op" reads "co op").
 * Stored as Job.jobType (IngestService, JobKindBackfill); the Jobs page's Type filter reads it. It does not change any
 * score: MatchService has its own words for the internships and job types a user wants.
 */
public final class JobTypeClassifier {

    /** Only the start of a long description is read: a label or phrase that tells the type is near the top. */
    private static final int MAX_TEXT_CHARS = 4000;

    /** Title words of an internship. A trainee is an intern too, unless the post is a full-time trainee job below. */
    private static final Pattern INTERNSHIP_TITLE = word("intern|interns|internship|internships|apprentice|apprentices|"
            + "apprenticeship|co op|coop|summer analyst|summer associate|industrial placement|placement student");
    private static final Pattern TRAINEE = word("trainee|trainees");
    /** "Graduate Engineer Trainee", "Management Trainee": full-time jobs for freshers in India, not internships. */
    private static final Pattern FULL_TIME_TRAINEE = word("graduate|management|engineer|engineering");
    /** A contract job, but not a job about contracts ("Contract Manager", "Contracts Specialist"). */
    private static final Pattern CONTRACT_TITLE = word("contract(?! (?:manager|management|specialist|administrator|"
            + "administration|analyst|negotiator|attorney|lawyer|coordinator|officer|counsel|compliance|review))|"
            + "contractor|contractual|freelance|freelancer|temporary|temp|c2h|contract to hire|fixed term");
    private static final Pattern PART_TIME_TITLE = word("part time|parttime|working student|werkstudent");
    /** "Employment type: Full-time" and the like (normalised: "employment type full time"). */
    private static final Pattern TYPE_LABEL = Pattern.compile("\\b(?:employment|job|position|work|engagement|role|contract) "
            + "type (full time|permanent|regular|part time|internship|intern|contract|contractor|temporary|temp|freelance)\\b");
    private static final Map<String, JobType> LABEL_VALUES = Map.ofEntries(
            Map.entry("full time", JobType.FULL_TIME), Map.entry("permanent", JobType.FULL_TIME),
            Map.entry("regular", JobType.FULL_TIME), Map.entry("part time", JobType.PART_TIME),
            Map.entry("internship", JobType.INTERNSHIP), Map.entry("intern", JobType.INTERNSHIP),
            Map.entry("contract", JobType.CONTRACT), Map.entry("contractor", JobType.CONTRACT),
            Map.entry("temporary", JobType.CONTRACT), Map.entry("temp", JobType.CONTRACT),
            Map.entry("freelance", JobType.CONTRACT));
    /** Phrases of the text that only an internship uses (not "we also run an internship programme"). */
    private static final Pattern INTERNSHIP_TEXT = Pattern.compile("\\b(?:\\d{1,2} months? internship|internship duration|"
            + "internship period|duration of (?:the )?internship|this internship|internship stipend)\\b");
    private static final Pattern CONTRACT_TEXT = Pattern.compile("\\b(?:contract (?:role|position|job|basis|assignment|"
            + "opportunity|engagement|duration)|\\d{1,2} months? contract|fixed term contract|contract to hire|"
            + "freelance (?:role|position|basis|project|opportunity)|temporary (?:role|position|assignment|contract))\\b");
    private static final Pattern PART_TIME_TEXT = Pattern.compile("\\bpart time (?:role|position|job|basis|opportunity|work)\\b");

    private JobTypeClassifier() {}

    /** The type of the posting from its title and its plain text (no HTML; null is fine). */
    public static JobType typeOf(String title, String plainText) {
        JobType byTitle = typeOfTitle(Text.norm(title));
        if (byTitle != null) return byTitle;
        String text = Text.norm(plainText == null || plainText.length() <= MAX_TEXT_CHARS
                ? plainText : plainText.substring(0, MAX_TEXT_CHARS));
        Matcher label = TYPE_LABEL.matcher(text);
        if (label.find()) return LABEL_VALUES.get(label.group(1));
        if (INTERNSHIP_TEXT.matcher(text).find()) return JobType.INTERNSHIP;
        if (CONTRACT_TEXT.matcher(text).find()) return JobType.CONTRACT;
        if (PART_TIME_TEXT.matcher(text).find()) return JobType.PART_TIME;
        return JobType.FULL_TIME;
    }

    /** The type a (normalised) title names, or null when it names none. An internship wins over the other words. */
    static JobType typeOfTitle(String title) {
        if (INTERNSHIP_TITLE.matcher(title).find()) return JobType.INTERNSHIP;
        if (TRAINEE.matcher(title).find() && !FULL_TIME_TRAINEE.matcher(title).find()) return JobType.INTERNSHIP;
        if (CONTRACT_TITLE.matcher(title).find()) return JobType.CONTRACT;
        if (PART_TIME_TITLE.matcher(title).find()) return JobType.PART_TIME;
        return null;
    }

    private static Pattern word(String inner) {
        return Pattern.compile("(?<![a-z0-9])(?:" + inner + ")(?![a-z0-9])");
    }
}
