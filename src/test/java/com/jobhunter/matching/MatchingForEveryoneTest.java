package com.jobhunter.matching;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.jobhunter.TestProps;
import com.jobhunter.model.ProfileSetting;
import com.jobhunter.model.ProfileSetting.ExperienceLevel;
import com.jobhunter.model.ProfileSetting.JobType;
import com.jobhunter.model.Skill;
import com.jobhunter.repo.ProfileSettingRepository;
import com.jobhunter.repo.SkillRepository;
import com.jobhunter.service.MatchService;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Text;

/**
 * Visitors of any field, level and education get jobs ranked for THEM: target roles give the title points, their
 * words to avoid exclude, internships count only for those who want them, the years fit their level and a degree
 * they have adds a little. No Spring and no database: the repositories hand the matcher each user's skills and
 * preferences.
 */
class MatchingForEveryoneTest {

    private static final Long ANALYST = 11L;
    private static final Long STUDENT = 12L;
    private static final Long GRADUATE = 13L;
    private static final Long SENIOR = 14L;
    private static final Long JUNIOR = 15L;
    private static final Long PICKY = 16L;
    private static final Long ACCOUNTANT = 17L;
    private static final Long PYTHONIST = 18L;
    private static final Long JAVA_DEVELOPER = 19L;
    /** Points the "Pick your skills" card gives each skill. */
    private static final int PICKED_SKILL_POINTS = 10;

    private final SkillRepository skills = mock(SkillRepository.class);
    private final ProfileSettingRepository settings = mock(ProfileSettingRepository.class);
    private final List<ProfileSetting> everyProfile = new ArrayList<>();
    private MatchService matcher;

    @BeforeEach
    void setUp() {
        when(settings.findAll()).thenAnswer(call -> everyProfile);
        matcher = new MatchService(TestProps.load(), skills, settings);
    }

    // ------------------------------------------------------------------ the users

    /** Gives the user these skills, each a core skill with the points the "Pick your skills" card saves. */
    private void hasSkills(Long userId, String... names) {
        List<Skill> list = new ArrayList<>();
        for (String name : names) {
            Skill s = new Skill();
            s.setUserId(userId);
            s.setName(name);
            s.setKeyName(Text.norm(name));
            s.setWeight(PICKED_SKILL_POINTS);
            s.setCore(true);
            s.setSearchable(true);
            list.add(s);
        }
        when(skills.findByUserIdOrderByWeightDescNameAsc(userId)).thenReturn(list);
    }

    /** The user's saved profile, ready for preferences. */
    private ProfileSetting profileOf(Long userId) {
        ProfileSetting ps = new ProfileSetting(userId);
        everyProfile.add(ps);
        when(settings.findById(userId)).thenReturn(Optional.of(ps));
        return ps;
    }

    /** As ProfileService does when the user picks a level: the range becomes the level's years. */
    private static void atLevel(ProfileSetting ps, ExperienceLevel level) {
        ps.setExperienceLevel(level);
        ps.setMinExperience(level.minYears());
        ps.setMaxExperience(level.maxYears());
    }

    private static RawJob job(String title, String description) {
        return RawJob.of("greenhouse").company("Acme").title(title).location("Bengaluru, India")
                .url("https://boards.example.com/acme/jobs/" + Math.abs(title.hashCode())).description(description).build();
    }

    // ------------------------------------------------------------------ the tests

    @Test
    void aDataAnalystScoresDataAnalystJobsHighAndJavaDeveloperJobsLow() {
        hasSkills(ANALYST, "SQL", "Excel", "Power BI");
        ProfileSetting analyst = profileOf(ANALYST);
        analyst.setTargetRoles("Data Analyst, Business Analyst");
        atLevel(analyst, ExperienceLevel.FRESHER);

        MatchService.Match dataJob = matcher.evaluateFor(ANALYST,
                job("Data Analyst", "SQL, Excel and Power BI dashboards. 0-2 years of experience."));
        MatchService.Match businessJob = matcher.evaluateFor(ANALYST,
                job("Business Analyst", "Requirements, stakeholders and SQL reports. 0-1 years."));
        MatchService.Match javaJob = matcher.evaluateFor(ANALYST,
                job("Java Developer", "Java 17, Spring Boot, microservices and SQL. 2-4 years of experience."));

        assertThat(dataJob.score()).isGreaterThanOrEqualTo(80);
        assertThat(dataJob.keep()).isTrue();
        assertThat(dataJob.skills()).contains("sql", "excel", "power bi");
        assertThat(businessJob.keep()).isTrue();
        assertThat(javaJob.score()).isLessThan(20);
        assertThat(javaJob.keep()).isFalse();
    }

    @Test
    void theAdminsDeveloperExclusionsNeverHideTheJobsOfAUserWithHisOwnRoles() {
        hasSkills(ANALYST, "SQL", "Excel");
        profileOf(ANALYST).setTargetRoles("Data Analyst");

        MatchService.Match marketingAnalyst = matcher.evaluateFor(ANALYST,
                job("Marketing Data Analyst", "SQL and Excel reports for our campaigns."));
        MatchService.Match marketingManager = matcher.evaluateFor(ANALYST,
                job("Marketing Manager", "Campaigns, SEO and budgets. Excel."));

        assertThat(marketingAnalyst.keep()).isTrue();
        assertThat(marketingManager.keep()).isFalse();   // none of his roles and one weak hint: too few points
        assertThat(marketingManager.reason()).doesNotContain("excluded title");
    }

    @Test
    void anInternshipSeekerSeesInternshipsAllowedAndScoredHigher() {
        RawJob internship = job("Software Engineer Intern", "Python and SQL. A six month internship with a stipend.");
        hasSkills(STUDENT, "Python", "SQL");
        ProfileSetting student = profileOf(STUDENT);
        student.setTargetRoles("Software Engineer");
        atLevel(student, ExperienceLevel.INTERNSHIP);
        student.setJobTypes(JobType.INTERNSHIP.name());
        hasSkills(GRADUATE, "Python", "SQL");
        profileOf(GRADUATE).setTargetRoles("Software Engineer");   // full-time only, the default

        MatchService.Match forStudent = matcher.evaluateFor(STUDENT, internship);
        MatchService.Match forGraduate = matcher.evaluateFor(GRADUATE, internship);

        assertThat(forStudent.keep()).isTrue();
        assertThat(forStudent.score()).isGreaterThanOrEqualTo(60);
        assertThat(forStudent.score()).isGreaterThan(forGraduate.score());
        assertThat(forGraduate.keep()).isFalse();   // he did not ask for internships
    }

    @Test
    void aSeniorVisitorFitsSeniorJobsAndLosesPointsOnFresherJobs() {
        RawJob seniorJob = job("Senior Java Developer", "Java and Spring Boot. Experience: 8-12 years.");
        RawJob fresherJob = job("Java Developer", "Java and Spring Boot. 0-1 years, freshers welcome.");
        hasSkills(SENIOR, "Java", "Spring Boot");
        atLevel(profileOf(SENIOR), ExperienceLevel.SENIOR);
        hasSkills(JUNIOR, "Java", "Spring Boot");
        atLevel(profileOf(JUNIOR), ExperienceLevel.JUNIOR);

        MatchService.Match seniorForSenior = matcher.evaluateFor(SENIOR, seniorJob);
        MatchService.Match fresherForSenior = matcher.evaluateFor(SENIOR, fresherJob);
        MatchService.Match seniorForJunior = matcher.evaluateFor(JUNIOR, seniorJob);

        assertThat(seniorForSenior.score()).isGreaterThanOrEqualTo(75);
        assertThat(seniorForSenior.keep()).isTrue();
        assertThat(seniorForSenior.score()).isGreaterThan(fresherForSenior.score());
        assertThat(seniorForSenior.score()).isGreaterThan(seniorForJunior.score() + 30);
    }

    @Test
    void hisWordsToAvoidAreAddedToTheDefaultListWhileHeHasNoRoles() {
        RawJob nightShift = job("Java Developer - Night Shift", "Java and Spring Boot. 2-4 years of experience.");
        RawJob leadRole = job("Lead Java Developer", "Java and Spring Boot. 2-4 years of experience.");
        RawJob salesEngineer = job("Sales Engineer - Java", "Java and Spring Boot. 2-4 years of experience.");
        hasSkills(PICKY, "Java", "Spring Boot");
        profileOf(PICKY).setAvoidWords("night shift, testing");
        hasSkills(JAVA_DEVELOPER, "Java", "Spring Boot");   // the same skills, no words to avoid: the default list

        assertThat(matcher.evaluateFor(PICKY, nightShift).keep()).isFalse();
        // One word of his own must not open the door to the posts the default list leaves out
        assertThat(matcher.evaluateFor(PICKY, leadRole).keep()).isFalse();
        assertThat(matcher.evaluateFor(PICKY, salesEngineer).keep()).isFalse();
        assertThat(matcher.evaluateFor(JAVA_DEVELOPER, nightShift).keep()).isTrue();
        assertThat(matcher.evaluateFor(JAVA_DEVELOPER, leadRole).keep()).isFalse();
    }

    @Test
    void withHisOwnRolesOnlyHisOwnWordsToAvoidLeaveTitlesOut() {
        hasSkills(ANALYST, "SQL", "Excel");
        ProfileSetting analyst = profileOf(ANALYST);
        analyst.setTargetRoles("Data Analyst");
        analyst.setAvoidWords("night shift");

        assertThat(matcher.evaluateFor(ANALYST, job("Data Analyst - Night Shift", "SQL and Excel reports.")).keep()).isFalse();
        assertThat(matcher.evaluateFor(ANALYST, job("Marketing Data Analyst", "SQL and Excel reports.")).keep()).isTrue();
    }

    @Test
    void aDegreeHeHasAddsAFewPointsAndAMissingOneCostsNothing() {
        hasSkills(ACCOUNTANT, "Tally", "GST");
        ProfileSetting accountant = profileOf(ACCOUNTANT);
        accountant.setTargetRoles("Accountant");
        accountant.setEducation("B.Com");

        int asksHisDegree = matcher.evaluateFor(ACCOUNTANT, job("Accountant", "Tally and GST returns. B.Com required.")).score();
        int asksNoDegree = matcher.evaluateFor(ACCOUNTANT, job("Accountant", "Tally and GST returns.")).score();
        int asksAnother = matcher.evaluateFor(ACCOUNTANT, job("Accountant", "Tally and GST returns. MBA or CA required.")).score();

        assertThat(asksHisDegree).isEqualTo(asksNoDegree + 5);
        assertThat(asksAnother).isEqualTo(asksNoDegree);
        assertThat(matcher.evaluateFor(ACCOUNTANT, job("Accountant", "Tally and GST.")).keep()).isTrue();
    }

    @Test
    void aJavaJobIsNotRelevantForAPythonOnlyUserEvenWithASoftwareEngineerTitle() {
        hasSkills(PYTHONIST, "Python");

        MatchService.Match javaJob = matcher.evaluateFor(PYTHONIST,
                job("Software Engineer - Java", "Java, Spring Boot and microservices. 2-4 years of experience."));
        MatchService.Match pythonJob = matcher.evaluateFor(PYTHONIST,
                job("Software Engineer - Python", "Python, Django and REST APIs. 2-4 years of experience."));

        assertThat(javaJob.keep()).isFalse();
        assertThat(javaJob.score()).isLessThan(50);   // it was 60 before: the title alone earned the points
        assertThat(pythonJob.keep()).isTrue();
        assertThat(pythonJob.score()).isGreaterThan(javaJob.score() + 20);
    }

    @Test
    void oneOfHisRolesIsEvidenceEnoughUnlessThePostingNamesAStackHeLacks() {
        hasSkills(PYTHONIST, "Python");
        profileOf(PYTHONIST).setTargetRoles("Software Engineer");

        MatchService.Match noStackNamed = matcher.evaluateFor(PYTHONIST,
                job("Software Engineer", "Build products for banks. 0-2 years of experience."));
        MatchService.Match javaNamed = matcher.evaluateFor(PYTHONIST,
                job("Software Engineer", "Java, Spring Boot and Kafka. 0-2 years of experience."));

        assertThat(noStackNamed.keep()).isTrue();
        assertThat(javaNamed.keep()).isFalse();
    }

    @Test
    void theJobFeedsReadThePagesOfRolesThatSomeUserAskedFor() {
        assertThat(matcher.titleLooksRelevant("Senior Data Analyst")).isFalse();   // nobody asked yet

        profileOf(ANALYST).setTargetRoles("Data Analyst");
        matcher.forgetUser(ANALYST);   // as RescoreService does after the change

        assertThat(matcher.titleLooksRelevant("Senior Data Analyst")).isTrue();
        assertThat(matcher.titleLooksRelevant("Data Analyst Intern")).isFalse();   // nobody wants internships yet
        assertThat(matcher.titleLooksRelevant("Java Developer")).isTrue();         // the admin's titles stay
    }
}
