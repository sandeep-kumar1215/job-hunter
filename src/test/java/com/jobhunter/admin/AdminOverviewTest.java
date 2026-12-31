package com.jobhunter.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.jobhunter.contacts.Contact;
import com.jobhunter.contacts.ContactRepository;
import com.jobhunter.contacts.ContactVisibility;
import com.jobhunter.model.Company;
import com.jobhunter.model.Job;
import com.jobhunter.model.SourceRun;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.repo.SourceRunRepository;
import com.jobhunter.search.BacklogStatus;
import com.jobhunter.search.SearchBacklog;
import com.jobhunter.search.SearchBacklogRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.UserRole;
import com.jobhunter.source.ats.AtsFeeds;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/** The admin's Overview: every number of the cards, counted from the database. */
class AdminOverviewTest extends AdminTestSupport {

    @Autowired SearchBacklogRepository backlog;
    @Autowired ContactRepository contacts;
    @Autowired JobRepository jobs;
    @Autowired SourceRunRepository runs;
    @Autowired CompanyRepository companies;

    @Test
    void theOverviewCountsUsersJobsSourcesTheBacklogAndSuggestions() throws Exception {
        // Arrange
        AppUser asha = visitor("overview-asha");
        backlog.deleteAll();
        backlog.save(new SearchBacklog("data analyst"));
        backlog.save(new SearchBacklog("hr recruiter"));
        SearchBacklog ignored = new SearchBacklog("crypto trader");
        ignored.setStatus(BacklogStatus.IGNORED);
        backlog.save(ignored);
        contacts.save(suggestedContactOf(asha));
        jobs.save(job("Fresh Job", Instant.now()));
        jobs.save(job("Old Job", Instant.now().minus(Duration.ofDays(3))));
        companies.save(company("Overview Greenhouse Co " + System.nanoTime(), "greenhouse", true));
        companies.save(company("Overview Link Only Co " + System.nanoTime(), null, true));
        runs.save(run("remotive", "error"));
        runs.save(run("himalayas", "ok"));

        // Act
        JsonNode o = Json.parse(mvc.perform(get("/api/admin/overview").with(as(admin))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());

        // Assert
        assertThat(o.path("users").asLong()).isEqualTo(userRepo.count());
        assertThat(o.path("visitors").asLong())
                .isEqualTo(userRepo.findAll().stream().filter(u -> u.getRole() == UserRole.VISITOR).count());
        assertThat(o.path("jobs").asLong()).isEqualTo(jobs.count());
        Instant dayAgo = Instant.now().minus(Duration.ofDays(1));
        assertThat(o.path("jobsToday").asLong())
                .isEqualTo(jobs.findAll().stream().filter(j -> !j.getFirstSeen().isBefore(dayAgo)).count())
                .isLessThan(jobs.count());
        assertThat(o.path("companiesRead").asLong()).isEqualTo(companies.findAll().stream()
                .filter(c -> c.isEnabled() && AtsFeeds.supports(c.getAtsType())).count()).isPositive();
        assertThat(o.path("companyCoverage").path("withReader").asLong()).isEqualTo(o.path("companiesRead").asLong());
        assertThat(o.path("companyCoverage").path("total").asLong()).isEqualTo(companies.count());
        assertThat(o.path("companyCoverage").path("summary").asString("")).startsWith("Companies: " + companies.count() + " total · ");
        assertThat(o.path("sourcesWithErrors").asLong()).isEqualTo(1);
        assertThat(o.path("backlogWaiting").asLong()).isEqualTo(2);
        assertThat(o.path("contactsSuggested").asLong()).isEqualTo(contacts.findAll().stream()
                .filter(c -> c.getVisibility() == ContactVisibility.SUGGESTED).count()).isPositive();
        assertThat(o.path("lastRefresh").isNull()).isFalse();
        assertThat(o.has("nextRefresh")).isTrue();
    }

    private static Contact suggestedContactOf(AppUser owner) {
        Contact c = new Contact();
        c.setOwnerUserId(owner.getId());
        c.setVisibility(ContactVisibility.SUGGESTED);
        c.setName("Priya Sharma");
        c.setEmail("priya@acme.example");
        c.setStatus(Contact.TO_CONTACT);
        c.setSource(Contact.SOURCE_MANUAL);
        c.setCreatedAt(Instant.now());
        c.setUpdatedAt(Instant.now());
        return c;
    }

    private static Job job(String title, Instant firstSeen) {
        Job j = new Job();
        long n = System.nanoTime();
        j.setDedupeKey("overview-test|" + title + "|" + n);
        j.setSource("greenhouse");
        j.setCompany("Overviewco");
        j.setTitle(title);
        j.setLocation("Pune, India");
        j.setUrl("https://boards.example.com/overviewco/jobs/" + n);
        j.setFirstSeen(firstSeen);
        j.setLastSeen(firstSeen);
        return j;
    }

    private static Company company(String name, String atsType, boolean enabled) {
        Company c = new Company();
        c.setName(name);
        c.setAtsType(atsType);
        c.setEnabled(enabled);
        return c;
    }

    private static SourceRun run(String source, String outcome) {
        SourceRun run = new SourceRun();
        run.setSource(source);
        run.setStartedAt(Instant.now().minusSeconds(60));
        run.setFinishedAt(Instant.now());
        run.setOutcome(outcome);
        return run;
    }
}
