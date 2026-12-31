package com.jobhunter.companies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.Company;
import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.service.ApplicationTracker;
import com.jobhunter.service.ClosedJobService;
import com.jobhunter.userdata.UserJob;
import com.jobhunter.userdata.UserJobRepository;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/**
 * The Companies page: a job seeker gets a plain directory (name, industry, open jobs, careers and LinkedIn pages) with
 * nothing about how Job Hunter reads a company; the admin's own Companies page keeps the technical table.
 */
class CompanyDirectoryTest extends AdminTestSupport {

    /** Every field a job seeker's directory answer may have (companies.DirectoryCompany). */
    private static final Set<String> DIRECTORY_FIELDS =
            Set.of("id", "name", "industry", "careersUrl", "linkedinUrl", "openJobs", "jobCompanies");

    @Autowired CompanyRepository companies;
    @Autowired JobRepository jobs;
    @Autowired UserJobRepository userJobs;

    /** One test's companies: every name starts with the test's own word, so a search for it finds only these. */
    private record Directory(String word, Company busy, Company quiet) {}

    /**
     * Two companies with everything the admin's table shows (job system, read error, notes, pay and fit estimates):
     * "busy" (fintech) with three open jobs, one of them under its legal name, and "quiet" (healthcare) with none.
     * Neither counts a closed job, nor another company's job.
     */
    private Directory directory() {
        String word = "Dirco" + System.nanoTime();
        Company busy = companies.save(company(word + " Busy", "Fintech"));
        Company quiet = companies.save(company(word + " Quiet", "Healthcare"));
        jobs.saveAll(List.of(job(word + " Busy"), job(word + " Busy"), job(word + " Busy Technologies Pvt Ltd"),
                closed(job(word + " Busy")), job(word + " Other")));
        return new Directory(word, busy, quiet);
    }

    private static Company company(String name, String industry) {
        Company c = new Company();
        c.setName(name);
        c.setIndustry(industry);
        c.setAtsType("lever");
        c.setCareersUrl("https://jobs.lever.co/" + name.replace(' ', '-').toLowerCase());
        c.setLinkedinUrl("https://www.linkedin.com/company/" + name.replace(' ', '-').toLowerCase() + "/");
        c.setLastError("HttpConnectTimeoutException: HTTP connect timed out");
        c.setDiscoveryNote("robots.txt of careers.example.com could not be read");
        c.setSdeMinLpa(12.0);
        c.setSdeMaxLpa(20.0);
        c.setJavaFit("High");
        c.setLastFetched(Instant.now());
        c.setLastCount(3);
        return c;
    }

    private static Job job(String company) {
        Job j = new Job();
        long n = System.nanoTime();
        j.setDedupeKey("directory-test|" + company + "|" + n);
        j.setSource("lever");
        j.setCompany(company);
        j.setTitle("Java Developer " + n);
        j.setLocation("Pune, India");
        j.setUrl("https://jobs.example.com/" + n);
        j.setFirstSeen(Instant.now());
        j.setLastSeen(Instant.now());
        return j;
    }

    private static Job closed(Job job) {
        job.close(Instant.now(), ClosedJobService.NOT_SEEN);
        return job;
    }

    private JsonNode getJson(MockHttpServletRequestBuilder request) throws Exception {
        return Json.parse(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private static Set<String> fieldsOf(JsonNode item) {
        return new TreeSet<>(item.propertyNames());
    }

    private static List<String> names(JsonNode page) {
        List<String> names = new ArrayList<>();
        for (JsonNode item : page.path("items")) names.add(item.path("name").asString());
        return names;
    }

    @Test
    void aJobSeekerGetsOnlyTheDirectoryFieldsAndNoTechnicalNotes() throws Exception {
        // Arrange
        Directory d = directory();
        AppUser seeker = visitor("directory-seeker");

        // Act
        String body = mvc.perform(get("/api/companies").param("q", d.word()).with(as(seeker)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode page = Json.parse(body);

        // Assert: the fields of DirectoryCompany only, and none of the admin's notes anywhere in the answer
        assertThat(page.path("items")).hasSize(2);
        for (JsonNode item : page.path("items")) assertThat(DIRECTORY_FIELDS).containsAll(fieldsOf(item));
        assertThat(body).doesNotContain("HttpConnectTimeoutException", "robots.txt", "lever\"", "lastError", "discoveryNote",
                "atsType", "\"ats\"", "javaFit", "\"pay\"", "enabled", "supported", "lastFetched", "lastCount");
        JsonNode busy = page.path("items").path(0);
        assertThat(busy.path("name").asString()).isEqualTo(d.word() + " Busy");
        assertThat(busy.path("industry").asString()).isEqualTo("Fintech");
        assertThat(busy.path("careersUrl").asString()).startsWith("https://jobs.lever.co/");
        assertThat(busy.path("linkedinUrl").asString()).startsWith("https://www.linkedin.com/company/");
    }

    @Test
    void theOpenJobsCountOnlyOpenPostingsUnderEveryNameOfTheCompany() throws Exception {
        // Arrange
        Directory d = directory();
        AppUser seeker = visitor("directory-counter");

        // Act
        JsonNode page = getJson(get("/api/companies").param("q", d.word()).with(as(seeker)));

        // Assert: two jobs under its name and one under its legal name; the closed job and "Other" do not count
        JsonNode busy = page.path("items").path(0);
        assertThat(busy.path("openJobs").asLong()).isEqualTo(3);
        List<String> linked = new ArrayList<>();
        busy.path("jobCompanies").forEach(n -> linked.add(n.asString()));
        assertThat(linked).containsExactly(d.word() + " Busy", d.word() + " Busy Technologies Pvt Ltd");
        assertThat(page.path("items").path(1).path("openJobs").asLong()).isZero();
    }

    @Test
    void aJobTheSeekerHidOrWasRejectedForLeavesHisCountOnly() throws Exception {
        // Arrange: he hid one job of "busy" and was rejected for another
        Directory d = directory();
        AppUser seeker = visitor("directory-hider-" + System.nanoTime());
        AppUser other = visitor("directory-other-" + System.nanoTime());
        List<Job> busyJobs = jobs.findTop100ByCompanyContainingIgnoreCaseOrderByFirstSeenDesc(d.word() + " Busy");
        List<Job> open = busyJobs.stream().filter(j -> j.getClosedAt() == null).toList();
        UserJob hidden = new UserJob(seeker.getId(), open.get(0).getId());
        hidden.setHidden(true);
        UserJob rejected = new UserJob(seeker.getId(), open.get(1).getId());
        rejected.setStatus(JobStatus.REJECTED);
        userJobs.saveAll(List.of(hidden, rejected));

        // Act + Assert: his Jobs page lists one job of "busy"; the other seeker's still lists three
        assertThat(getJson(get("/api/companies").param("q", d.word()).with(as(seeker))).path("items").path(0)
                .path("openJobs").asLong()).isEqualTo(1);
        assertThat(getJson(get("/api/companies").param("q", d.word()).with(as(other))).path("items").path(0)
                .path("openJobs").asLong()).isEqualTo(3);
    }

    @Test
    void somebodysApplicationEmailCountsOnlyForThatPerson() throws Exception {
        // Arrange: a job made from the owner's application e-mail at "quiet"
        Directory d = directory();
        AppUser owner = visitor("directory-owner-" + System.nanoTime());
        AppUser stranger = visitor("directory-stranger-" + System.nanoTime());
        Job application = job(d.word() + " Quiet");
        application.setSource(ApplicationTracker.CREATED_SOURCE);
        jobs.save(application);
        userJobs.save(new UserJob(owner.getId(), application.getId()));

        // Act + Assert
        assertThat(getJson(get("/api/companies").param("q", d.word() + " quiet").with(as(owner))).path("items").path(0)
                .path("openJobs").asLong()).isEqualTo(1);
        assertThat(getJson(get("/api/companies").param("q", d.word() + " quiet").with(as(stranger))).path("items").path(0)
                .path("openJobs").asLong()).isZero();
    }

    @Test
    void theDirectoryIsSearchedByIndustryAndSortedByNameOrOpenJobs() throws Exception {
        // Arrange: "quiet" comes after "busy" A to Z; give it four open jobs, one more than "busy"
        Directory d = directory();
        for (int i = 0; i < 4; i++) jobs.save(job(d.word() + " Quiet"));
        AppUser seeker = visitor("directory-sorter");

        // Act + Assert
        assertThat(names(getJson(get("/api/companies").param("q", d.word()).with(as(seeker)))))
                .containsExactly(d.word() + " Busy", d.word() + " Quiet");
        assertThat(names(getJson(get("/api/companies").param("q", d.word()).param("sort", "jobs").with(as(seeker)))))
                .containsExactly(d.word() + " Quiet", d.word() + " Busy");
        JsonNode healthcare = getJson(get("/api/companies").param("q", "HEALTHCARE").param("size", "100").with(as(seeker)));
        assertThat(names(healthcare)).contains(d.word() + " Quiet").doesNotContain(d.word() + " Busy");
        // a job system is a search word of the admin's table only
        String system = "atsword" + System.nanoTime();
        d.quiet().setAtsType(system);
        companies.save(d.quiet());
        assertThat(names(getJson(get("/api/companies").param("q", system).with(as(seeker))))).isEmpty();
        assertThat(names(getJson(get("/api/companies").param("q", system).with(as(admin))))).containsExactly(d.word() + " Quiet");
    }

    @Test
    void theAdminKeepsTheTechnicalTableAndViewAsShowsTheSeekersDirectory() throws Exception {
        // Arrange
        Directory d = directory();
        AppUser seeker = visitor("directory-viewed");

        // Act
        JsonNode table = getJson(get("/api/companies").param("q", d.word()).with(as(admin)));
        JsonNode viewAs = getJson(get("/api/companies").param("q", d.word()).param("userId", String.valueOf(seeker.getId()))
                .with(as(admin)));

        // Assert: the admin's own table has the job system, the error, the note and the estimates
        JsonNode busy = table.path("items").path(0);
        assertThat(busy.path("ats").asString()).isEqualTo("lever");
        assertThat(busy.path("supported").asBoolean()).isTrue();
        assertThat(busy.path("lastError").asString()).startsWith("HttpConnectTimeoutException");
        assertThat(busy.path("discoveryNote").asString()).startsWith("robots.txt");
        assertThat(busy.path("pay").asString()).isEqualTo("₹12–20 L");
        assertThat(busy.path("javaFit").asString()).isEqualTo("High");
        // "View as" shows the page the way the job seeker sees it
        assertThat(DIRECTORY_FIELDS).containsAll(fieldsOf(viewAs.path("items").path(0)));
        assertThat(viewAs.path("items").path(0).path("openJobs").asLong()).isEqualTo(3);
    }
}
