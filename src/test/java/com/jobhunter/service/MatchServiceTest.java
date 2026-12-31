package com.jobhunter.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.jobhunter.TestProps;
import com.jobhunter.source.RawJob;

class MatchServiceTest {

    private final MatchService m = new MatchService(TestProps.load());

    private MatchService.Match eval(String title, String location, String description) {
        return m.evaluate(RawJob.of("test").title(title).location(location).description(description).build());
    }

    @Test
    void experienceFormats() {
        assertThat(MatchService.experience("we need 2-5 years of experience in java")).containsExactly(2, 5);
        assertThat(MatchService.experience("experience: 8 years")).containsExactly(8, null);
        assertThat(MatchService.experience("exp: 6 yrs")).containsExactly(6, null);
        assertThat(MatchService.experience("2.5+ years in spring boot")).containsExactly(2, null);
        assertThat(MatchService.experience("minimum 3 years experience")).containsExactly(3, null);
        assertThat(MatchService.experience("3 years to 5 years of experience")).containsExactly(3, 5);
        assertThat(MatchService.experience("up to 4 years experience")).containsExactly(0, 4);
        assertThat(MatchService.experience("freshers can apply")).containsExactly(0, 1);
        assertThat(MatchService.experience("no number here")).containsExactly(null, null);
    }

    @Test
    void companyAgeIsNotExperience() {
        String text = "about us: for over 20 years we have delivered it services. requirements: 2+ years of experience in java";
        assertThat(MatchService.experience(text)).containsExactly(2, null);
    }

    @Test
    void salesforceProductNamesAreNotExcluded() {
        assertThat(eval("Salesforce Developer - Sales Cloud", "Bengaluru, India", "Apex, LWC, 2-4 years").keep()).isTrue();
        assertThat(eval("Salesforce Marketing Cloud Developer", "Hyderabad", "SFMC, 3 years").keep()).isTrue();
        assertThat(eval("Salesforce Engineer - Lead to Cash", "Pune", "Apex, Java").keep()).isTrue();
    }

    @Test
    void realExclusionsStillWork() {
        assertThat(eval("Lead Software Engineer", "Bengaluru", "Java").keep()).isFalse();
        assertThat(eval("Engineering Manager", "Bengaluru", "Java").keep()).isFalse();
        assertThat(eval("Sales Executive", "Mumbai", "").keep()).isFalse();
    }

    @Test
    void remoteWordsAndPlaceholdersAreNotForeign() {
        assertThat(eval("Java Developer", "Work From Home", "Spring Boot").allowed()).isTrue();
        assertThat(eval("Java Developer", "Fully Remote", "Spring Boot").allowed()).isTrue();
        assertThat(eval("Software Engineer", "2 Locations", "Java, Spring").allowed()).isTrue();
        assertThat(eval("Java Developer", "San Francisco, CA", "Java").allowed()).isFalse();
        assertThat(eval("Java Developer", "Secunderabad, Telangana", "Java").india()).isTrue();
    }

    @Test
    void oracleApexIsNotSalesforceApex() {
        MatchService.Match oracle = eval("Oracle APEX Developer", "Hyderabad", "Oracle APEX and PL/SQL");
        assertThat(oracle.skills()).doesNotContain("apex");
        MatchService.Match sf = eval("Salesforce Apex Developer", "Hyderabad", "Apex triggers, LWC");
        assertThat(sf.skills()).contains("apex");
        assertThat(sf.score()).isGreaterThan(oracle.score());
    }

    @Test
    void otherStackBackendRanksBelowJava() {
        MatchService.Match node = eval("Node.js Backend Developer", "Bengaluru", "Node, Express, MongoDB, microservices, docker");
        MatchService.Match java = eval("Java Backend Developer", "Bengaluru", "Java, Spring Boot, microservices, 2-4 years");
        assertThat(java.score()).isGreaterThan(node.score());
    }

    @Test
    void javascriptIsNotJava() {
        assertThat(eval("Frontend Developer", "Pune", "JavaScript and React").skills()).doesNotContain("java");
    }

    @Test
    void seniorRolesAskingTooMuchAreScoredDown() {
        MatchService.Match junior = eval("Java Developer", "Pune", "Experience: 2-4 years. Java, Spring Boot");
        MatchService.Match senior = eval("Java Developer", "Pune", "Experience: 8 Years. Java, Spring Boot");
        assertThat(junior.score()).isGreaterThan(senior.score() + 30);
    }
}
