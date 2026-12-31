package com.jobhunter.research;

import static com.jobhunter.contacts.TestUsers.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.contacts.TestUsers;
import com.jobhunter.model.Job;
import com.jobhunter.model.JobStatus;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.research.TestXlsx.Link;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.AppUserService;
import com.jobhunter.userdata.JobMatch;
import com.jobhunter.userdata.JobMatchRepository;
import com.jobhunter.userdata.UserJob;
import com.jobhunter.userdata.UserJobRepository;

import tools.jackson.databind.JsonNode;

/** Import, re-import, upload, each user's own statuses and the live job counts on a throw-away in-memory database. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:research-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="   // never copy the real workbook from Downloads
})
class ResearchImportTest {

    static final Path DIR = tempDir();
    static final Path FILE = DIR.resolve("company-lists.xlsx");

    @DynamicPropertySource
    static void researchFile(DynamicPropertyRegistry r) {
        r.add("jobhunter.research.file", FILE::toString);
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("research-test");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Autowired WebApplicationContext ctx;
    @Autowired ResearchService research;
    @Autowired ResearchRowRepository rows;
    @Autowired ResearchTextRepository texts;
    @Autowired ResearchStatusRepository statuses;
    @Autowired CompanyListRepository lists;
    @Autowired JobRepository jobs;
    @Autowired JobMatchRepository matches;
    @Autowired UserJobRepository userJobs;
    @Autowired AppUserService users;
    @Autowired AppUserRepository userRepo;
    AppUser admin;

    @BeforeEach
    void clean() throws IOException {
        userJobs.deleteAll();
        matches.deleteAll();
        jobs.deleteAll();
        statuses.deleteAll();
        rows.deleteAll();
        texts.deleteAll();
        Files.deleteIfExists(FILE);
        Files.deleteIfExists(DIR.resolve("company-lists.previous.xlsx"));
        research.reindex();
        admin = TestUsers.admin(users);
    }

    // ------------------------------------------------------------------ a workbook like yours

    static final List<Object> SF_HEAD = List.of("Rank", "Company", "Careers page", "Est. CTC min (₹ LPA)", "Est. CTC max (₹ LPA)",
            "Mid (₹ LPA)", "Category", "Basis", "Key skills asked", "Typical title", "India hubs", "My status",
            "LinkedIn: Salesforce jobs in India", "Careers link check (2026-12-21)", "Notes / link");
    static final List<Object> SDE_HEAD = List.of("Rank", "Company", "Careers page", "Est. CTC min (₹ LPA)", "Est. CTC max (₹ LPA)",
            "Mid (₹ LPA)", "Level at 2–3 yrs", "Java / Spring fit", "Category", "Basis", "Interview pattern", "Tech stack", "India hubs",
            "Hiring SDEs in India", "My status", "LinkedIn: SDE jobs in India", "Careers link check (2026-12-21)", "Salary note",
            "Salary source", "Notes");

    static List<Object> sf(int rank, String company, Object careers, Object min, Object max, Object mid, String status) {
        return Arrays.asList(rank, company, careers, min, max, mid, "Big tech / product (MNC)", "Estimate from company tier",
                "Apex, LWC, SOQL", "Software Engineer – Salesforce", "Bengaluru", status,
                new Link("Search LinkedIn", "https://www.linkedin.com/jobs/search/?keywords=Salesforce%20developer%20" + rank),
                "Opened OK", "Seen at https://jobs.example.com/" + rank + ".");
    }

    static List<Object> sde(int rank, String company, double min, double max, String fit) {
        return Arrays.asList(rank, company, new Link("Careers page", "https://careers.example.com/" + rank), min, max, (min + max) / 2,
                "SDE II", fit, "Bank / financial services GCC", "Salary data: levels.fyi", "OA + 3 rounds", "Java, Spring Boot, AWS",
                "Bengaluru, Hyderabad", "Yes", "Not checked", new Link("Search LinkedIn", "https://www.linkedin.com/jobs/search/?q=" + rank),
                "Opened OK", "levels.fyi median Rs 40 L", new Link("Source", "https://www.levels.fyi/companies/" + rank), "Java shop");
    }

    static List<List<Object>> readme(String first) {
        return List.of(List.of(first), List.of("Made 2026-12-21."), List.of(), List.of("How to read the pay columns"),
                List.of("• \"Est. CTC\" is an estimate. https://www.payscale.com/x"));
    }

    static byte[] workbook(List<List<Object>> sfRows, boolean withSde) {
        List<List<Object>> s = new ArrayList<>();
        s.add(SF_HEAD);
        s.addAll(sfRows);
        s.add(Arrays.asList(null, null, "Totals and remarks under the table are not companies"));
        TestXlsx x = new TestXlsx().sheet("Salesforce companies", s);
        if (withSde) {
            x.sheet("SDE companies", List.of(SDE_HEAD, sde(1, "Atlassian", 40, 70, "High"), sde(2, "Goldman Sachs", 25, 45, "High")));
            x.sheet("Read me (SDE)", readme("SDE (software engineer) job market"));
        }
        return x.sheet("Read me (Salesforce)", readme("Salesforce developer job market")).build();
    }

    static byte[] v1() {
        return workbook(List.of(
                sf(1, "Atlassian", new Link("Careers page", "https://www.atlassian.com/company/careers"), 24, 40, 32, "Not checked"),
                sf(2, "Salesforce", new Link("Careers page", "https://careers.salesforce.com/"), 14.5, 22, null, "Applied"),
                sf(3, "Acme Corp", "https://acme.example/careers", "₹8", "12 L", null, "")), true);
    }

    /** The id (as the API writes it) of the list a workbook sheet fills. */
    private String idOf(ResearchList sheet) {
        return String.valueOf(lists.findFirstByWorkbookSheetOrderByIdAsc(sheet).orElseThrow().getId());
    }

    private ResearchRow row(ResearchList l, String company) {
        return rows.findByListOrderByRankAsc(l).stream().filter(r -> r.getCompany().equals(company)).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rowsOf(Map<String, Object> list) {
        return (List<Map<String, Object>>) list.get("rows");
    }

    /** The status this user sees for one company of the Salesforce list. */
    private String statusShown(AppUser user, String company) {
        return rowsOf(research.list(ResearchList.SALESFORCE, user.getId())).stream()
                .filter(m -> company.equals(m.get("company"))).findFirst().orElseThrow().get("myStatus").toString();
    }

    // ------------------------------------------------------------------ tests

    @Test
    void uploadImportsBothListsAndTheReadMes() throws Exception {
        ResearchService.ImportResult r = research.upload(v1());
        assertThat(r.salesforce()).isEqualTo(3);
        assertThat(r.sde()).isEqualTo(2);
        assertThat(r.readmes()).isEqualTo(2);
        assertThat(FILE).exists();

        Map<String, Object> list = research.list(ResearchList.SALESFORCE, admin.getId());
        assertThat(list.get("total")).isEqualTo(3);
        assertThat(list.get("counts")).isEqualTo(Map.of(idOf(ResearchList.SALESFORCE), 3L, idOf(ResearchList.SDE), 2L));
        assertThat(list).containsEntry("name", "Salesforce").containsEntry("matchingBy", "keywords");
        List<Map<String, Object>> sf = rowsOf(list);
        assertThat(sf).extracting(m -> m.get("rank")).containsExactly(1, 2, 3);
        Map<String, Object> atlassian = sf.get(0);
        assertThat(atlassian).containsEntry("company", "Atlassian")
                .containsEntry("careersUrl", "https://www.atlassian.com/company/careers")
                .containsEntry("payMin", 24.0).containsEntry("payMax", 40.0).containsEntry("payMid", 32.0)
                .containsEntry("category", "Big tech / product (MNC)").containsEntry("myStatus", "Not checked")
                .containsEntry("openJobs", 0L).containsEntry("matchingJobs", 0L).containsEntry("feedRead", false);
        JsonNode details = (JsonNode) atlassian.get("details");
        assertThat(details.path("hubs").asString()).isEqualTo("Bengaluru");
        assertThat(details.path("notes").asString()).isEqualTo("Seen at https://jobs.example.com/1.");
        assertThat(((JsonNode) atlassian.get("links")).path("linkedin").asString()).endsWith("developer%201");
        assertThat(sf.get(1)).containsEntry("payMid", 18.25).containsEntry("myStatus", "Applied");   // the admin's workbook
        // a careers address typed as text, pay typed with ₹ / L
        assertThat(sf.get(2)).containsEntry("careersUrl", "https://acme.example/careers").containsEntry("payMin", 8.0)
                .containsEntry("payMax", 12.0).containsEntry("myStatus", "Not checked");

        Map<String, Object> sdeRow = rowsOf(research.list(ResearchList.SDE, admin.getId())).get(1);
        assertThat(sdeRow).containsEntry("company", "Goldman Sachs").containsEntry("careersUrl", "https://careers.example.com/2");
        JsonNode sdeDetails = (JsonNode) sdeRow.get("details");
        assertThat(sdeDetails.path("javaFit").asString()).isEqualTo("High");
        assertThat(sdeDetails.path("level").asString()).isEqualTo("SDE II");
        assertThat(sdeDetails.path("skills").asString()).isEqualTo("Java, Spring Boot, AWS");
        assertThat(((JsonNode) sdeRow.get("links")).path("salarySource").asString()).isEqualTo("https://www.levels.fyi/companies/2");
        assertThat(research.list(ResearchList.SDE, admin.getId()).get("columns").toString()).contains("Interview pattern");

        @SuppressWarnings("unchecked")
        Map<String, String> readme = (Map<String, String>) research.readme(false).get(idOf(ResearchList.SALESFORCE));
        assertThat(readme.get("title")).isEqualTo("Read me (Salesforce)");
        assertThat(readme.get("text")).startsWith("Salesforce developer job market\nMade 2026-12-21.\n\nHow to read the pay columns");
        assertThat(research.readme(false)).containsKey(idOf(ResearchList.SDE));
    }

    @Test
    void reimportKeepsTheStatusYouSetInTheApp() throws Exception {
        AppUser visitor = TestUsers.visitor(users, userRepo, "research-visitor");
        research.upload(v1());
        Long atlassian = row(ResearchList.SALESFORCE, "Atlassian").getId();
        assertThat(research.setStatus(admin.getId(), atlassian, "Referral asked")).isPresent();
        research.setStatus(admin.getId(), row(ResearchList.SALESFORCE, "Salesforce").getId(), "Interested");
        Long acme = row(ResearchList.SALESFORCE, "Acme Corp").getId();
        research.setStatus(visitor.getId(), acme, "Applied");

        research.importNow();                                     // the same file again: "Not checked" does not win
        assertThat(statusShown(admin, "Atlassian")).isEqualTo("Referral asked");
        assertThat(row(ResearchList.SALESFORCE, "Atlassian").getId()).isEqualTo(atlassian);
        assertThat(statusShown(admin, "Salesforce")).isEqualTo("Interested");

        // A new workbook: Salesforce's status was changed in Excel, Acme Corp is gone, no SDE sheet at all
        research.upload(workbook(List.of(
                sf(1, "Atlassian", new Link("Careers page", "https://www.atlassian.com/company/careers"), 25, 41, 33, "Not checked"),
                sf(2, "Salesforce", new Link("Careers page", "https://careers.salesforce.com/"), 15, 23, null, "Interviewing")), false));
        assertThat(statusShown(admin, "Atlassian")).isEqualTo("Referral asked");
        assertThat(row(ResearchList.SALESFORCE, "Atlassian").getPayMin()).isEqualTo(25.0);   // the rest of the row is refreshed
        assertThat(statusShown(admin, "Salesforce")).isEqualTo("Interviewing");
        assertThat(statusShown(visitor, "Salesforce")).isEqualTo("Not checked");           // the admin's Excel is not his
        assertThat(rows.findByListOrderByRankAsc(ResearchList.SALESFORCE)).hasSize(2);
        assertThat(statuses.existsByUserIdAndRowId(visitor.getId(), acme)).isFalse();        // gone with its company
        assertThat(rows.countByList(ResearchList.SDE)).isEqualTo(2);                // untouched without its sheet
        assertThat(DIR.resolve("company-lists.previous.xlsx")).exists();
        assertThat(research.setStatus(admin.getId(), -1L, "Applied")).isEmpty();
    }

    @Test
    void eachUserKeepsHisOwnStatusThroughTheApi() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(ctx).apply(springSecurity()).build();
        AppUser asha = TestUsers.visitor(users, userRepo, "research-asha");
        AppUser bilal = TestUsers.visitor(users, userRepo, "research-bilal");
        research.upload(v1());
        Long salesforce = row(ResearchList.SALESFORCE, "Salesforce").getId();

        mvc.perform(patch("/api/research/" + salesforce).with(as(asha)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"myStatus\":\"Interviewing\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(salesforce))
                .andExpect(jsonPath("$.myStatus").value("Interviewing"));

        // the API sends one page: "items" (sorted by rank, as the whole list)
        mvc.perform(get("/api/research").with(as(asha))).andExpect(jsonPath("$.items[1].myStatus").value("Interviewing"));
        mvc.perform(get("/api/research").with(as(bilal))).andExpect(jsonPath("$.items[1].myStatus").value("Not checked"));
        mvc.perform(get("/api/research").with(as(admin))).andExpect(jsonPath("$.items[1].myStatus").value("Applied"));
        mvc.perform(get("/api/research").param("userId", String.valueOf(asha.getId())).with(as(admin)))
                .andExpect(jsonPath("$.items[1].myStatus").value("Interviewing"));
        mvc.perform(get("/api/research").param("userId", String.valueOf(asha.getId())).with(as(bilal)))
                .andExpect(jsonPath("$.items[1].myStatus").value("Not checked"));      // a visitor's userId is ignored

        // importing and uploading the workbook is the admin's job
        mvc.perform(post("/api/research/import").with(as(asha)).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/research/upload").with(as(asha)).with(csrf())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).content(v1())).andExpect(status().isForbidden());
    }

    @Test
    void anUploadWithoutTheListsChangesNothing() throws Exception {
        research.upload(v1());
        long size = Files.size(FILE);
        byte[] other = new TestXlsx().sheet("Sheet1", List.of(List.of("Company", "Pay"), List.of("Acme", 5))).build();
        assertThatThrownBy(() -> research.upload(other)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("neither");
        assertThatThrownBy(() -> research.upload("not a workbook".getBytes())).isInstanceOf(IllegalArgumentException.class);
        assertThat(Files.size(FILE)).isEqualTo(size);
        assertThat(rows.countByList(ResearchList.SALESFORCE)).isEqualTo(3);
    }

    @Test
    void listsCountTheJobsFoundNowForEachUserAndJobCardsShowTheRightPay() throws Exception {
        research.upload(v1());
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        job("Atlassian", "Salesforce Developer", "salesforce, apex", true, 70, JobStatus.NEW, now.minus(2, ChronoUnit.HOURS));
        job("Atlassian Corporation Plc", "Java Developer", "java, spring", true, 30, JobStatus.SAVED, now.minus(5, ChronoUnit.HOURS));
        job("Atlassian", "Recruiter", "", false, 50, JobStatus.NEW, now.minus(1, ChronoUnit.HOURS));
        job("Atlassian", "Hidden one", "java", true, 90, JobStatus.HIDDEN, now);
        job("Salesforce.com", "Member of Technical Staff", "java", true, 65, JobStatus.APPLIED, now.minus(3, ChronoUnit.DAYS));
        job("Goldman Sachs Bengaluru", "Software Engineer", "java", true, 55, JobStatus.NEW, now.minus(1, ChronoUnit.DAYS));
        job("Unknown Startup", "Java Developer", "java", true, 80, JobStatus.NEW, now);

        // the admin's counts: his hidden job is not open; the list's keywords decide what matches (skillJobs: his skills)
        List<Map<String, Object>> sf = rowsOf(research.list(ResearchList.SALESFORCE, admin.getId()));
        assertThat(sf.get(0)).containsEntry("openJobs", 3L).containsEntry("matchingJobs", 1L)
                .containsEntry("newestJobAt", now.minus(1, ChronoUnit.HOURS)).containsEntry("jobsQuery", "Atlassian");
        assertThat(sf.get(1)).containsEntry("openJobs", 1L).containsEntry("matchingJobs", 0L).containsEntry("skillJobs", 1L)
                .containsEntry("jobsQuery", "Salesforce.com");       // "Member of Technical Staff" has no Salesforce keyword
        assertThat(sf.get(2)).containsEntry("openJobs", 0L).containsEntry("jobsQuery", "Acme Corp");
        assertThat(research.list(ResearchList.SALESFORCE, admin.getId()).get("withMatchingJobs")).isEqualTo(1);
        assertThat(sf.get(0)).containsEntry("matchingQuery", "salesforce");
        List<Map<String, Object>> sde = rowsOf(research.list(ResearchList.SDE, admin.getId()));
        assertThat(sde.get(1)).containsEntry("company", "Goldman Sachs").containsEntry("openJobs", 1L).containsEntry("matchingJobs", 1L);
        @SuppressWarnings("unchecked")
        List<String> atlassianNames = (List<String>) sf.get(0).get("jobCompanies");
        assertThat(atlassianNames).isNotEmpty().allSatisfy(n -> assertThat(n).startsWith("Atlassian"));

        // a visitor without matches yet: the admin's hidden job is open for him, nothing matches his skills, the keywords still count
        AppUser visitor = TestUsers.visitor(users, userRepo, "research-counts-visitor");
        Map<String, Object> visitorsAtlassian = rowsOf(research.list(ResearchList.SALESFORCE, visitor.getId())).get(0);
        assertThat(visitorsAtlassian).containsEntry("openJobs", 4L).containsEntry("matchingJobs", 1L).containsEntry("skillJobs", 0L);

        // Job cards: a Salesforce job shows the Salesforce estimate, a Java job the SDE one
        ResearchService.JobFacts sfJob = research.forJob("Atlassian", "Salesforce Developer", "salesforce, apex", null);
        assertThat(sfJob.pay()).isEqualTo("₹24–40 L (Salesforce, est.)");
        assertThat(sfJob.rank()).isEqualTo("Salesforce #1 · SDE #1");
        ResearchService.JobFacts javaJob = research.forJob("Atlassian Corporation Plc", "Java Developer", "java, spring", null);
        assertThat(javaJob.pay()).isEqualTo("₹40–70 L (SDE, 2–3 yrs, est.)");
        assertThat(javaJob.rank()).isEqualTo("SDE #1 · Salesforce #1");
        ResearchService.JobFacts other = research.forJob("Unknown Startup", "Java Developer", "java", null);
        assertThat(other.pay()).isNull();
        assertThat(other.rank()).isNull();
    }

    @Test
    void twoRowsOfTheSameCompanyStayTwoRowsOnEveryImport() throws Exception {
        // "IBM" and "IBM India" share the company key "ibm": every import used to add one more copy of the second
        byte[] file = workbook(List.of(
                sf(1, "IBM", "https://www.ibm.com/careers", 7, 14, null, "Not checked"),
                sf(2, "Atlassian", "https://www.atlassian.com/company/careers", 24, 40, null, "Not checked"),
                sf(3, "IBM India", "https://www.ibm.com/in-en/careers", 6, 12, null, "Applied")), false);
        research.upload(file);
        Long ibmIndia = row(ResearchList.SALESFORCE, "IBM India").getId();
        research.setStatus(admin.getId(), ibmIndia, "Interviewing");
        research.importNow();
        research.importNow();
        research.upload(file);
        List<ResearchRow> all = rows.findByListOrderByRankAsc(ResearchList.SALESFORCE);
        assertThat(all).extracting(ResearchRow::getCompany).containsExactly("IBM", "Atlassian", "IBM India");
        assertThat(row(ResearchList.SALESFORCE, "IBM India").getId()).isEqualTo(ibmIndia);
        assertThat(statusShown(admin, "IBM India")).isEqualTo("Interviewing");
        assertThat(statusShown(admin, "IBM")).isEqualTo("Not checked");

        // One of the two dropped from the workbook: exactly one row is left
        research.upload(workbook(List.of(sf(1, "IBM", "https://www.ibm.com/careers", 7, 14, null, "Not checked")), false));
        assertThat(rows.findByListOrderByRankAsc(ResearchList.SALESFORCE)).extracting(ResearchRow::getCompany).containsExactly("IBM");
    }

    @Test
    void aJavaJobAtSalesforceShowsTheSdePay() throws Exception {
        List<List<Object>> sfRows = new ArrayList<>();
        sfRows.add(SF_HEAD);
        sfRows.add(sf(7, "Salesforce", "https://careers.salesforce.com/", 18, 32, null, "Not checked"));
        research.upload(new TestXlsx().sheet("Salesforce companies", sfRows)
                .sheet("SDE companies", List.of(SDE_HEAD, sde(33, "Salesforce", 27, 45, "High"))).build());
        // Its postings all name the company, so "salesforce" is among the skills of a plain Java job
        ResearchService.JobFacts javaJob = research.forJob("Salesforce", "Member of Technical Staff - Java",
                "java, salesforce, spring boot", null);
        assertThat(javaJob.pay()).isEqualTo("₹27–45 L (SDE, 2–3 yrs, est.)");
        assertThat(javaJob.rank()).isEqualTo("SDE #33 · Salesforce #7");
        assertThat(research.forJob("Salesforce", "Salesforce Developer", "salesforce, apex", null).pay())
                .isEqualTo("₹18–32 L (Salesforce, est.)");
        assertThat(research.forJob("Salesforce", "Software Engineer, Platform", "java, apex", null).pay())
                .isEqualTo("₹18–32 L (Salesforce, est.)");
        assertThat(research.forJob("Acme", "Java Developer", "java, salesforce", null).pay()).isNull();   // not in the lists
    }

    @Test
    void aBadWorkbookNeverStopsTheStartup() throws Exception {
        research.upload(v1());
        rows.delete(row(ResearchList.SALESFORCE, "Acme Corp"));   // the job cards' lookup does not know yet
        assertThat(research.find(ResearchList.SALESFORCE, "Acme Corp")).isPresent();
        Files.write(FILE, "not a workbook".getBytes());
        research.onStartup();                                       // logs a warning, throws nothing
        // the lists already stored still reach the job cards
        assertThat(research.find(ResearchList.SALESFORCE, "Atlassian")).isPresent();
        assertThat(research.find(ResearchList.SALESFORCE, "Acme Corp")).isEmpty();
        Files.write(FILE, new TestXlsx().sheet("Sheet1", List.of(List.of("Company"), List.of("Acme"))).build());
        research.onStartup();
        Files.delete(FILE);
        research.onStartup();
        assertThat(rows.countByList(ResearchList.SALESFORCE)).isEqualTo(2);      // the last good import stays
        assertThat(research.find(ResearchList.SALESFORCE, "Atlassian")).isPresent();
    }

    @Test
    void aRowFullOfEscapedTextStillImports() throws Exception {
        // 13 other columns of 2,000 quotes: 52,000+ characters of JSON, and the 25 extra columns double that. The column
        // holds 100,000: the import used to fail at the database, after the new file had already replaced the old one
        List<Object> head = new ArrayList<>(SF_HEAD);
        for (int i = 1; i <= 25; i++) head.add("Extra " + i);
        List<Object> row = new ArrayList<>(Collections.nCopies(head.size(), "\"".repeat(2000)));
        row.set(0, 1);
        row.set(1, "Quotes Inc");
        research.upload(new TestXlsx().sheet("Salesforce companies", List.of(head, row)).build());
        ResearchRow r = row(ResearchList.SALESFORCE, "Quotes Inc");
        assertThat(r.getDetails()).hasSizeLessThanOrEqualTo(ResearchService.MAX_DETAILS_JSON);
        assertThat(rowsOf(research.list(ResearchList.SALESFORCE, admin.getId())).get(0).get("details")).isInstanceOf(JsonNode.class);
    }

    /** A job in the shared catalogue, with the admin's own match (score, relevant) and status for it. */
    private void job(String company, String title, String skills, boolean relevant, int score, JobStatus status, Instant firstSeen) {
        Job j = new Job();
        j.setDedupeKey(company + "|" + title + "|" + status);
        j.setSource("test");
        j.setTitle(title);
        j.setCompany(company);
        j.setUrl("https://example.com/jobs/" + Math.abs((company + title + status).hashCode()));
        j.setFirstSeen(firstSeen);
        j.setLastSeen(firstSeen);
        j = jobs.save(j);
        JobMatch match = new JobMatch(admin.getId(), j.getId());
        match.setRelevant(relevant);
        match.setScore(score);
        match.setMatchedSkills(skills);
        matches.save(match);
        if (status != JobStatus.NEW) {
            // SAVED and HIDDEN are the admin's flags (the stage stays NEW); any other status is his stage
            UserJob mine = new UserJob(admin.getId(), j.getId());
            if (status == JobStatus.SAVED) mine.setSaved(true);
            else if (status == JobStatus.HIDDEN) mine.setHidden(true);
            else mine.setStatus(status);
            userJobs.save(mine);
        }
    }
}
