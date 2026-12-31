package com.jobhunter.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.jobhunter.contacts.TestUsers;
import com.jobhunter.model.Job;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUserService;

/** A pasted multi-line post (PasteService) is stored with its line breaks, so the job page shows it line by line. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:contact-capture-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",
        "jobhunter.research.file=target/test-research/company-lists.xlsx",
        "logging.file.name="
})
class PastedPostLinesTest {

    private static final String POST = "Hiring: Salesforce Developer | Lines Test Pvt Ltd | Pune\n"
            + "Experience: 2-4 years\n"
            + "\n"
            + "Skills: Apex, LWC\n"
            + "Apply: https://careers.lines-test.in/jobs/salesforce-developer-2412";

    @Autowired PasteService paste;
    @Autowired JobRepository jobs;
    @Autowired AppUserService users;

    @BeforeEach
    void setUp() {
        TestUsers.logIn(TestUsers.admin(users));      // pasting a post is the admin's job
    }

    @AfterEach
    void tearDown() {
        TestUsers.logOut();
    }

    @Test
    void aPastedPostKeepsItsLineBreaks() {
        IngestService.Result result = paste.paste(POST, "WhatsApp");

        Job job = jobs.findById(result.addedJobs().get(0).getId()).orElseThrow();
        assertThat(job.getDescription()).isEqualTo(POST);
    }
}
