package com.jobhunter.matching;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.jobhunter.TestProps;
import com.jobhunter.config.AppProperties;
import com.jobhunter.model.ProfileSetting;
import com.jobhunter.model.Skill;
import com.jobhunter.repo.ProfileSettingRepository;
import com.jobhunter.repo.SkillRepository;
import com.jobhunter.service.MatchService;
import com.jobhunter.source.RawJob;
import com.jobhunter.util.Text;

/**
 * The admin, who never set job preferences, scores every job exactly as before preferences existed. The scores below
 * were recorded with the matcher of the single-user version. Only the relevance of four jobs changed on purpose:
 * a job is relevant only with evidence (one of his skills, or a title of his without a stack he lacks).
 */
class AdminScoresUnchangedTest {

    private static final Long ADMIN = 1L;

    /** One job, and the score and relevance the admin gets for it. extra: "remote", "posted yesterday" or "found by: term". */
    private record Example(String title, String location, String description, String extra, int score, boolean relevant) {}

    private static Example job(String title, String location, String description, int score, boolean relevant) {
        return new Example(title, location, description, "", score, relevant);
    }

    private static final List<Example> EXAMPLES = List.of(
            job("Java Developer", "Bengaluru, India", "Java 17, Spring Boot, microservices and SQL. 2-4 years of experience.", 95, true),
            job("Senior Java Developer", "Pune", "Java, Spring Boot. Experience: 6-9 years.", 35, true),
            job("Lead Software Engineer", "Bengaluru", "Java", 55, false),
            job("Engineering Manager", "Bengaluru", "Java", 10, false),
            job("Sales Executive", "Mumbai", "", 0, false),
            job("Salesforce Developer - Sales Cloud", "Bengaluru, India", "Apex, LWC, 2-4 years", 91, true),
            job("Salesforce Marketing Cloud Developer", "Hyderabad", "SFMC, 3 years", 58, true),
            job("Software Engineer", "Bengaluru", "", 40, true),
            // relevant before: a C++ job with none of his skills
            job("Software Engineer", "Hyderabad", "C++, Linux, embedded systems. 1-3 years experience.", 55, false),
            job("Software Engineer - Java", "Bengaluru", "Java, Spring Boot, microservices, 2-4 years", 95, true),
            job("Python Developer", "Bengaluru", "Python, Django, REST APIs, Docker. 2-5 years experience", 25, true),
            job("Node.js Backend Developer", "Bengaluru", "Node, Express, MongoDB, microservices, docker", 33, true),
            job("Data Analyst", "Gurugram", "SQL, Excel, Power BI dashboards. 0-2 years experience.", 13, false),
            job("Java Developer Intern", "Bengaluru", "Java basics, Spring. Internship for 6 months.", 72, false),
            job("Software Engineering Internship", "Pune", "Learn Java and SQL", 13, false),
            job("Oracle APEX Developer", "Hyderabad", "Oracle APEX and PL/SQL", 25, true),
            job("Salesforce Apex Developer", "Hyderabad", "Apex triggers, LWC", 80, true),
            // relevant before: a generic title with none of his skills
            job("Frontend Developer", "Pune", "JavaScript and React", 22, false),
            job("Java Developer", "San Francisco, CA", "Java", 52, false),
            job("Java Developer", "Work From Home", "Spring Boot", 75, true),
            new Example("Backend Engineer", "Remote", "Java, Kafka, AWS. 3+ years of experience.", "remote", 71, true),
            job("Full Stack Developer", "Chennai", "React, Node and Java Spring Boot. 2-4 yrs.", 92, true),
            // relevant before: a generic title with none of his skills
            job("QA Engineer", "Noida", "Manual testing, test cases, JIRA. 1-3 years.", 37, false),
            job("DevOps Engineer", "Bengaluru", "Jenkins, Terraform, Kubernetes, AWS. 3-6 years.", 43, true),
            job("Accountant", "Mumbai", "Tally, GST, TDS. B.Com required. 2 years experience.", 10, false),
            job("Marketing Manager", "Delhi", "Digital marketing, SEO. MBA preferred.", 0, false),
            job("Software Development Engineer", "Hyderabad, India", "Java or C++; data structures. Minimum 1 year experience.", 70, true),
            job("SDE II", "Bengaluru", "Java, distributed systems, 3-5 years", 70, true),
            job("Member of Technical Staff", "Bengaluru", "Java, Spring, Kubernetes. Freshers can apply.", 83, true),
            job("Golang Developer", "Pune, India", "Go (Golang) microservices on Kubernetes. 2-4 years of experience.", 30, true),
            // relevant before: a C++ title with none of his skills
            job("Software Engineer (C++)", "Bengaluru", "C++ 17, Linux", 25, false),
            job("Java Developer", "London, UK", "Java", 52, false),
            job("Application Developer", "Kolkata", "SQL, PL/SQL, Oracle Forms. 4-6 years experience", 58, true),
            job("Principal Engineer", "Bengaluru", "Java at scale. 12+ years", 2, false),
            job("Business Analyst", "Bengaluru", "Requirements, stakeholder management, SQL. 2-4 years.", 13, false),
            job("Java Developer", "", "Java, Spring Boot; Location: Pune", 80, true),
            new Example("Software Engineer", "Bengaluru", "", "found by: java developer", 45, true),
            job("Data Scientist", "Bengaluru", "Python, machine learning", 0, false),
            job("Senior Software Engineer", "Bengaluru", "Java, Spring Boot, AWS. 5-8 years.", 65, true),
            job("Mechanical Engineer", "Pune", "AutoCAD, SolidWorks. B.E. Mechanical.", 22, false),
            job("Graduate Trainee - Java", "Chennai", "Fresher, B.Tech 2025 batch, Java", 77, true),
            job("Salesforce Administrator", "Hyderabad", "Salesforce admin, flows, reports. 2-4 years.", 73, true),
            job("Customer Support Engineer", "Bengaluru", "Java basics", 37, false),
            job("Software Engineer", "Multiple Locations", "Java, Spring", 55, true),
            job("Java Developer", "Bengaluru", "about us: for over 20 years we have delivered it services. "
                    + "requirements: 2+ years of experience in java", 77, true),
            new Example("Java Developer", "Bengaluru", "Java", "posted yesterday", 67, true),
            job("Software Engineer - Python", "Bengaluru", "Python, Flask, AWS. 1-3 years.", 43, true),
            job("Java Full Stack Developer (Angular)", "Pune", "Java, Spring Boot, Angular. 3-5 years.", 95, true),
            job("Associate Software Engineer", "Bengaluru", "We build products for banks. 0-2 years.", 55, true),
            job("Software Engineer", "Bengaluru", "Kotlin and Android. 2 years experience.", 55, true));

    private static RawJob rawJob(Example e) {
        RawJob.Builder b = RawJob.of("greenhouse").company("Acme").title(e.title()).location(e.location())
                .description(e.description()).url("https://boards.example.com/acme/jobs/1");
        if (e.extra().equals("remote")) b.remote(true);
        if (e.extra().equals("posted yesterday")) b.posted(Instant.now().minus(1, ChronoUnit.DAYS));
        if (e.extra().startsWith("found by: ")) b.term(e.extra().substring("found by: ".length()));
        return b.build();
    }

    /** The admin's skills as a new installation gives them (ProfileService.seedDefaultSkills: application.yml's list). */
    private static List<Skill> seededSkills(AppProperties props) {
        List<Skill> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : props.getProfile().getSkills().entrySet()) {
            String key = Text.norm(e.getKey());
            Skill s = new Skill();
            s.setUserId(ADMIN);
            s.setName(e.getKey());
            s.setKeyName(key);
            s.setWeight(e.getValue());
            s.setCore(props.getProfile().getCoreSkills().stream().anyMatch(c -> Text.norm(c).equals(key)));
            if (key.equals("spring boot")) s.setAliases("springboot, spring-boot");
            if (key.equals("lwc")) s.setAliases("lightning web component");
            out.add(s);
        }
        return out;
    }

    /** A matcher whose database holds the admin with his seeded skills and a profile without preferences. */
    private static MatchService matcherWithTheAdmin() {
        AppProperties props = TestProps.load();
        SkillRepository skills = mock(SkillRepository.class);
        ProfileSettingRepository settings = mock(ProfileSettingRepository.class);
        when(skills.findByUserIdOrderByWeightDescNameAsc(ADMIN)).thenReturn(seededSkills(props));
        when(settings.findById(ADMIN)).thenReturn(Optional.of(new ProfileSetting(ADMIN)));
        return new MatchService(props, skills, settings);
    }

    @Test
    void theApplicationYmlRulesScoreEveryJobAsBefore() {
        MatchService defaults = new MatchService(TestProps.load());

        for (Example e : EXAMPLES) {
            MatchService.Match m = defaults.evaluate(rawJob(e));

            assertThat(m.score()).as("score of %s in %s", e.title(), e.location()).isEqualTo(e.score());
            assertThat(m.keep()).as("relevance of %s in %s", e.title(), e.location()).isEqualTo(e.relevant());
        }
    }

    @Test
    void theAdminWithoutPreferencesScoresEveryJobAsBefore() {
        MatchService matcher = matcherWithTheAdmin();

        for (Example e : EXAMPLES) {
            MatchService.Match m = matcher.evaluateFor(ADMIN, rawJob(e));

            assertThat(m.score()).as("score of %s in %s", e.title(), e.location()).isEqualTo(e.score());
            assertThat(m.keep()).as("relevance of %s in %s", e.title(), e.location()).isEqualTo(e.relevant());
        }
    }
}
