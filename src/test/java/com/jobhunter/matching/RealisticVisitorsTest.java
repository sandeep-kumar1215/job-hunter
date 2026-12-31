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
import com.jobhunter.model.Skill;
import com.jobhunter.repo.ProfileSettingRepository;
import com.jobhunter.repo.SkillRepository;
import com.jobhunter.service.MatchService;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Text;

/**
 * Visitors of very different fields and levels, on realistic titles and texts: each one sees his own field's jobs as
 * relevant and other fields' jobs low. The admin's developer exclusions (application.yml title-exclude) must not hide a
 * recruiter's or a mechanical engineer's own jobs, senior posts stay in from mid level up, a lecturer post that asks
 * for "UGC NET" names no stack, and one user's preferences never change another user's scores.
 * No Spring and no database: the repositories hand the matcher each user's skills and preferences.
 */
class RealisticVisitorsTest {

    private static final Long RECRUITER = 21L;
    private static final Long MECHANICAL = 22L;
    private static final Long SENIOR_DEV = 23L;
    private static final Long JUNIOR_DEV = 24L;
    private static final Long ANALYST = 25L;
    private static final Long LECTURER = 26L;
    private static final Long JAVA_DEV = 27L;
    private static final Long SALESFORCE_DEV = 28L;
    private static final Long SPRING_DEV = 29L;
    private static final Long HR_EXECUTIVE = 30L;
    private static final Long INTERN = 31L;
    /** Points the "Pick your skills" card gives each skill. */
    private static final int PICKED_SKILL_POINTS = 10;

    private static final String RECRUITING = "Sourcing candidates on Naukri and LinkedIn, screening and scheduling "
            + "interviews. 1-3 years of experience in IT recruitment.";
    private static final String MECHANICAL_DESIGN = "Design of sheet metal parts in SolidWorks and AutoCAD. "
            + "B.E. Mechanical. Freshers welcome.";
    private static final String SENIOR_JAVA = "Java, Spring Boot and microservices on AWS with Kafka. 8-12 years of experience.";
    private static final String DASHBOARDS = "SQL, Excel and Power BI dashboards. 0-2 years of experience.";
    private static final String JAVA_JOB = "Java 17, Spring Boot, microservices and SQL. 2-4 years of experience.";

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

    /** The user's saved profile with these target roles (null: none) at this level, as ProfileService saves it. */
    private ProfileSetting profileOf(Long userId, String targetRoles, ExperienceLevel level) {
        ProfileSetting ps = new ProfileSetting(userId);
        ps.setTargetRoles(targetRoles);
        ps.setExperienceLevel(level);
        ps.setMinExperience(level.minYears());
        ps.setMaxExperience(level.maxYears());
        everyProfile.add(ps);
        when(settings.findById(userId)).thenReturn(Optional.of(ps));
        return ps;
    }

    private static RawJob job(String title, String description) {
        return RawJob.of("greenhouse").company("Acme").title(title).location("Pune, India")
                .url("https://boards.example.com/acme/jobs/" + Math.abs(title.hashCode())).description(description).build();
    }

    // ------------------------------------------------------------------ the tests

    @Test
    void aRecruiterSeesRecruiterAndTalentAcquisitionJobsAndNotDeveloperJobs() {
        hasSkills(RECRUITER, "Sourcing", "Screening", "Naukri", "LinkedIn");
        profileOf(RECRUITER, "HR Recruiter", ExperienceLevel.JUNIOR);

        MatchService.Match technical = matcher.evaluateFor(RECRUITER, job("Technical Recruiter", RECRUITING));
        MatchService.Match talent = matcher.evaluateFor(RECRUITER, job("Talent Acquisition Executive", RECRUITING));
        MatchService.Match developer = matcher.evaluateFor(RECRUITER, job("Java Developer", JAVA_JOB));

        assertThat(technical.keep()).isTrue();          // "recruiter" is in the admin's list, not in his
        assertThat(technical.score()).isGreaterThanOrEqualTo(70);
        assertThat(talent.keep()).isTrue();
        assertThat(developer.keep()).isFalse();
        assertThat(developer.score()).isLessThan(20);
    }

    @Test
    void aMechanicalEngineerSeesMechanicalDesignAndCadJobs() {
        hasSkills(MECHANICAL, "AutoCAD", "SolidWorks", "CATIA");
        profileOf(MECHANICAL, "Mechanical Engineer", ExperienceLevel.FRESHER).setEducation("B.E. Mechanical");

        MatchService.Match design = matcher.evaluateFor(MECHANICAL, job("Mechanical Design Engineer", MECHANICAL_DESIGN));
        MatchService.Match trainee = matcher.evaluateFor(MECHANICAL, job("Graduate Engineer Trainee - Mechanical", MECHANICAL_DESIGN));
        MatchService.Match cad = matcher.evaluateFor(MECHANICAL, job("CAD Designer", MECHANICAL_DESIGN));
        MatchService.Match developer = matcher.evaluateFor(MECHANICAL, job("Java Developer", JAVA_JOB));

        assertThat(design.keep()).isTrue();             // "mechanical" and "designer" are the admin's words, not his
        assertThat(design.score()).isGreaterThanOrEqualTo(60);
        assertThat(trainee.keep()).isTrue();
        assertThat(cad.keep()).isTrue();
        assertThat(developer.keep()).isFalse();
    }

    @Test
    void aSeniorJavaDeveloperSeesLeadArchitectAndPrincipalPosts() {
        hasSkills(SENIOR_DEV, "Java", "Spring Boot", "Microservices", "Kafka", "AWS");
        profileOf(SENIOR_DEV, null, ExperienceLevel.SENIOR);   // no roles of his own: the developer defaults
        hasSkills(JUNIOR_DEV, "Java", "Spring Boot", "Microservices", "Kafka", "AWS");
        profileOf(JUNIOR_DEV, null, ExperienceLevel.JUNIOR);

        for (String title : List.of("Lead Java Developer", "Java Architect", "Principal Software Engineer", "Staff Software Engineer")) {
            MatchService.Match forSenior = matcher.evaluateFor(SENIOR_DEV, job(title, SENIOR_JAVA));
            MatchService.Match forJunior = matcher.evaluateFor(JUNIOR_DEV, job(title, SENIOR_JAVA));

            assertThat(forSenior.keep()).as("%s for the senior", title).isTrue();
            assertThat(forSenior.score()).as("%s for the senior", title).isGreaterThanOrEqualTo(80);
            assertThat(forJunior.keep()).as("%s for the junior", title).isFalse();   // as for the admin
        }
        assertThat(matcher.evaluateFor(SENIOR_DEV, job("Sales Engineer - Java", SENIOR_JAVA)).keep()).isFalse();
    }

    @Test
    void aDataAnalystSeesMarketingAndSalesAnalystJobs() {
        hasSkills(ANALYST, "SQL", "Excel", "Power BI");
        profileOf(ANALYST, "Data Analyst, Business Analyst", ExperienceLevel.FRESHER);

        MatchService.Match marketing = matcher.evaluateFor(ANALYST, job("Marketing Analyst", DASHBOARDS));
        MatchService.Match sales = matcher.evaluateFor(ANALYST, job("Sales Analyst", DASHBOARDS));
        MatchService.Match developer = matcher.evaluateFor(ANALYST, job("Java Developer", JAVA_JOB));

        assertThat(marketing.keep()).isTrue();
        assertThat(marketing.score()).isGreaterThanOrEqualTo(60);
        assertThat(sales.keep()).isTrue();
        assertThat(developer.keep()).isFalse();
    }

    @Test
    void aLecturerPostThatAsksForUgcNetIsNotAnotherStack() {
        hasSkills(LECTURER, "Teaching", "Lesson Planning");
        profileOf(LECTURER, "Assistant Professor", ExperienceLevel.JUNIOR);

        MatchService.Match lecturer = matcher.evaluateFor(LECTURER, job("Assistant Professor - Computer Science",
                "UGC NET qualified, PhD preferred. 1-3 years of experience."));

        assertThat(lecturer.keep()).isTrue();           // "NET" is no .NET: a lecturer post has no stack of its own
        assertThat(lecturer.score()).isGreaterThanOrEqualTo(50);
    }

    @Test
    void onePersonsPreferencesNeverChangeAnotherPersonsScores() {
        hasSkills(JAVA_DEV, "Java", "Spring Boot");
        hasSkills(ANALYST, "SQL", "Excel");
        ProfileSetting analyst = profileOf(ANALYST, null, ExperienceLevel.FRESHER);
        List<RawJob> jobs = List.of(job("Java Developer", JAVA_JOB), job("Lead Java Developer", SENIOR_JAVA),
                job("Senior Java Developer", SENIOR_JAVA), job("Data Analyst", DASHBOARDS), job("Java Developer Intern", JAVA_JOB));
        List<MatchService.Match> before = matcher.evaluateAllFor(JAVA_DEV, jobs);

        analyst.setTargetRoles("Data Analyst");         // what would change the Java developer's scores if they mixed
        analyst.setAvoidWords("java, developer");
        analyst.setExperienceLevel(ExperienceLevel.SENIOR);
        analyst.setJobTypes("FULL_TIME, INTERNSHIP");
        matcher.forgetUser(ANALYST);                    // as RescoreService does after his change
        List<MatchService.Match> cached = matcher.evaluateAllFor(JAVA_DEV, jobs);
        List<MatchService.Match> rebuilt = new MatchService(TestProps.load(), skills, settings).evaluateAllFor(JAVA_DEV, jobs);

        for (int i = 0; i < jobs.size(); i++) {
            String title = jobs.get(i).title();
            assertThat(cached.get(i).score()).as(title).isEqualTo(before.get(i).score());
            assertThat(cached.get(i).keep()).as(title).isEqualTo(before.get(i).keep());
            assertThat(rebuilt.get(i).score()).as(title).isEqualTo(before.get(i).score());
            assertThat(rebuilt.get(i).keep()).as(title).isEqualTo(before.get(i).keep());
        }
    }

    @Test
    void aRoleFitsTitlesThatHaveItsWordsInAnotherOrder() {
        hasSkills(MECHANICAL, "AutoCAD", "SolidWorks");
        profileOf(MECHANICAL, "Mechanical Engineer", ExperienceLevel.FRESHER).setEducation("B.E. Mechanical");
        hasSkills(HR_EXECUTIVE, "Payroll", "Onboarding");
        profileOf(HR_EXECUTIVE, "HR Executive", ExperienceLevel.JUNIOR);
        String noToolsNamed = "B.E./B.Tech Mechanical 2025 pass-outs for production and quality. Freshers welcome.";

        MatchService.Match trainee = matcher.evaluateFor(MECHANICAL, job("Graduate Engineer Trainee - Mechanical", noToolsNamed));
        MatchService.Match maintenance = matcher.evaluateFor(MECHANICAL, job("Engineer - Mechanical Maintenance", noToolsNamed));
        MatchService.Match software = matcher.evaluateFor(MECHANICAL, job("Software Engineer", "Build products for banks. 0-2 years."));
        MatchService.Match hr = matcher.evaluateFor(HR_EXECUTIVE, job("Executive - HR & Admin", "Joining formalities. 1-3 years."));

        assertThat(trainee.keep()).isTrue();            // his role, though the text names none of his tools
        assertThat(trainee.reason()).contains("title fits");
        assertThat(maintenance.keep()).isTrue();
        assertThat(software.keep()).isFalse();           // only "engineer": a weaker word, no evidence
        assertThat(hr.keep()).isTrue();
        assertThat(hr.reason()).contains("title fits");
    }

    @Test
    void anotherNameOfHisOwnTechnologyIsNoOtherStack() {
        hasSkills(SALESFORCE_DEV, "Salesforce", "Apex", "LWC");   // typed by hand: no "SFDC" alias
        profileOf(SALESFORCE_DEV, "Salesforce Developer", ExperienceLevel.JUNIOR);
        hasSkills(SPRING_DEV, "Spring Boot", "Hibernate");        // no "Java" skill
        profileOf(SPRING_DEV, null, ExperienceLevel.JUNIOR);

        MatchService.Match sfdc = matcher.evaluateFor(SALESFORCE_DEV, job("SFDC Consultant", "Sales Cloud, Apex triggers. 2-4 years."));
        MatchService.Match java = matcher.evaluateFor(SPRING_DEV, job("Java Developer", "Spring Boot and Hibernate. 1-3 years."));

        assertThat(sfdc.reason()).doesNotContain("another stack");
        assertThat(sfdc.keep()).isTrue();
        assertThat(sfdc.score()).isGreaterThanOrEqualTo(60);
        assertThat(java.reason()).doesNotContain("another stack");
        assertThat(java.keep()).isTrue();
    }

    @Test
    void theInternWordOfARoleGivesNoPointsToEveryInternship() {
        hasSkills(INTERN, "Python", "SQL");
        ProfileSetting intern = profileOf(INTERN, "Software Engineer Intern", ExperienceLevel.INTERNSHIP);
        intern.setJobTypes("INTERNSHIP");

        MatchService.Match marketing = matcher.evaluateFor(INTERN, job("Marketing Intern", "Social media posts. Internship."));
        MatchService.Match engineering = matcher.evaluateFor(INTERN, job("Engineer Intern - Platform", "Python and SQL. Internship."));

        assertThat(marketing.reason()).contains("title does not fit");
        assertThat(marketing.keep()).isFalse();
        assertThat(engineering.keep()).isTrue();
    }

    @Test
    void theDefaultWordsKeepSeniorPostsFromMidLevelUpAndNeverListInternships() {
        List<String> yml = TestProps.load().getProfile().getTitleExclude();

        List<String> forTheAdmin = MatchService.defaultAvoidWords(yml, null);
        List<String> forASenior = MatchService.defaultAvoidWords(yml, ExperienceLevel.SENIOR);
        List<String> forAJunior = MatchService.defaultAvoidWords(yml, ExperienceLevel.JUNIOR);

        assertThat(forTheAdmin).contains("lead", "architect", "manager", "sales").doesNotContain("intern", "internship");
        assertThat(forAJunior).isEqualTo(forTheAdmin);
        assertThat(forASenior).contains("sales", "marketing").doesNotContain("lead", "architect", "principal", "manager");
    }
}
