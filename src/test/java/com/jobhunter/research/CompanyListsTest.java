package com.jobhunter.research;

import static com.jobhunter.contacts.TestUsers.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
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
import com.jobhunter.repo.AppSettingRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.research.TestXlsx.Link;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.AppUserService;
import com.jobhunter.userdata.JobMatchRepository;
import com.jobhunter.userdata.UserJobRepository;

import tools.jackson.databind.JsonNode;

/**
 * The company lists the admin manages (Admin → Company lists): the move from the two fixed lists, making, renaming,
 * ordering, hiding and deleting lists, uploading a sheet into a list, companies typed by hand, the keywords behind the
 * "Matching" count, and what a job seeker may (only read the visible lists) and may not do.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:company-lists-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class CompanyListsTest {

    static final Path DIR = tempDir();

    @DynamicPropertySource
    static void researchFile(DynamicPropertyRegistry r) {
        r.add("jobhunter.research.file", () -> DIR.resolve("company-lists.xlsx").toString());
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("company-lists-test");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Autowired WebApplicationContext ctx;
    @Autowired CompanyListService service;
    @Autowired CompanyListMigration migration;
    @Autowired ResearchService research;
    @Autowired CompanyListRepository lists;
    @Autowired ResearchRowRepository rows;
    @Autowired ResearchStatusRepository statuses;
    @Autowired AppSettingRepository settings;
    @Autowired JobRepository jobs;
    @Autowired JobMatchRepository matches;
    @Autowired UserJobRepository userJobs;
    @Autowired AppUserService users;
    @Autowired AppUserRepository userRepo;
    MockMvc mvc;
    AppUser admin;
    AppUser visitor;

    @BeforeEach
    void clean() {
        userJobs.deleteAll();
        matches.deleteAll();
        jobs.deleteAll();
        statuses.deleteAll();
        rows.deleteAll();
        lists.deleteAll();
        research.reindex();
        mvc = MockMvcBuilders.webAppContextSetup(ctx).apply(springSecurity()).build();
        admin = TestUsers.admin(users);
        visitor = TestUsers.visitor(users, userRepo, "lists-visitor");
    }

    // ------------------------------------------------------------------ the move from the two fixed lists

    @Test
    void theMigrationGivesEveryOldRowItsListAndKeepsEveryStatus() {
        // Arrange: rows as they were before lists were managed (list_type only), with statuses of two users
        ResearchRow atlassian = oldRow(ResearchList.SALESFORCE, 1, "Atlassian");
        ResearchRow acme = oldRow(ResearchList.SALESFORCE, 2, "Acme Corp");
        ResearchRow goldman = oldRow(ResearchList.SDE, 1, "Goldman Sachs");
        research.setStatus(admin.getId(), atlassian.getId(), "Applied");
        research.setStatus(visitor.getId(), goldman.getId(), "Interviewing");
        settings.deleteById(CompanyListMigration.DONE);                   // as on the first start with this version

        // Act
        int moved = migration.migrate();

        // Assert: two lists with today's names and words, every row in its list, the same ids, every status kept
        assertThat(moved).isEqualTo(3);
        List<CompanyList> all = lists.findAllByOrderBySortOrderAscIdAsc();
        assertThat(all).extracting(CompanyList::getName).containsExactly("Salesforce", "SDE");
        assertThat(all).allSatisfy(l -> assertThat(l.isVisibleToVisitors()).isTrue());
        assertThat(CompanyListService.keywords(all.get(0).getKeywords())).contains("salesforce", "apex", "lwc");
        assertThat(rows.findById(atlassian.getId()).orElseThrow().getListId()).isEqualTo(all.get(0).getId());
        assertThat(rows.findById(acme.getId()).orElseThrow().getListId()).isEqualTo(all.get(0).getId());
        assertThat(rows.findById(goldman.getId()).orElseThrow().getListId()).isEqualTo(all.get(1).getId());
        assertThat(statusShown(all.get(0), admin, "Atlassian")).isEqualTo("Applied");
        assertThat(statusShown(all.get(1), visitor, "Goldman Sachs")).isEqualTo("Interviewing");
        assertThat(rows.findById(atlassian.getId()).orElseThrow().getList()).isEqualTo(ResearchList.SALESFORCE);  // old column still readable

        // Running again changes nothing; a default list the admin deleted stays deleted
        assertThat(migration.migrate()).isZero();
        assertThat(lists.count()).isEqualTo(2);
        service.delete(all.get(1).getId());
        assertThat(migration.migrate()).isZero();
        assertThat(lists.findAllByOrderBySortOrderAscIdAsc()).extracting(CompanyList::getName).containsExactly("Salesforce");
    }

    @Test
    void importingTheWorkbookFillsTheTwoDefaultListsAndMakesThemWhenMissing() throws Exception {
        // no list at all: the workbook makes the two lists again
        research.upload(ResearchImportTest.v1());
        List<CompanyList> all = lists.findAllByOrderBySortOrderAscIdAsc();
        assertThat(all).extracting(CompanyList::getName).containsExactly("Salesforce", "SDE");
        assertThat(rows.countByListId(all.get(0).getId())).isEqualTo(3);
        assertThat(rows.countByListId(all.get(1).getId())).isEqualTo(2);

        // renamed by the admin: the next import still fills the same list
        service.update(all.get(0).getId(), new CompanyListService.ListInput("Salesforce teams", null, null, null));
        research.importNow();
        assertThat(lists.findAll()).hasSize(2);
        assertThat(rows.countByListId(all.get(0).getId())).isEqualTo(3);
    }

    // ------------------------------------------------------------------ the admin manages the lists

    @Test
    void theAdminMakesRenamesOrdersHidesAndDeletesAList() throws Exception {
        // Arrange: one list from the workbook
        research.upload(ResearchImportTest.v1());
        Long salesforce = lists.findFirstByWorkbookSheetOrderByIdAsc(ResearchList.SALESFORCE).orElseThrow().getId();

        // Act: a new list through the API
        String created = mvc.perform(post("/api/admin/company-lists").with(as(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Blockchain developer\",\"description\":\"Web3 teams\",\"keywords\":\"Blockchain, Solidity;web3, blockchain\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Blockchain developer"))
                .andExpect(jsonPath("$.keywords[0]").value("blockchain"))
                .andExpect(jsonPath("$.keywords.length()").value(3))
                .andExpect(jsonPath("$.visibleToVisitors").value(true))
                .andReturn().getResponse().getContentAsString();
        Long blockchain = Long.valueOf(created.replaceAll("(?s).*?\"id\":(\\d+).*", "$1"));

        // Assert: names are unique, the list is renamed and described, the order is the admin's
        mvc.perform(post("/api/admin/company-lists").with(as(admin)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"blockchain DEVELOPER\"}")).andExpect(status().isBadRequest());
        mvc.perform(patch("/api/admin/company-lists/" + blockchain).with(as(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Blockchain developers\",\"description\":\"Smart contracts\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Blockchain developers"))
                .andExpect(jsonPath("$.description").value("Smart contracts")).andExpect(jsonPath("$.keywords.length()").value(3));
        mvc.perform(post("/api/admin/company-lists/order").with(as(admin)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"ids\":[" + blockchain + "," + salesforce + "]}")).andExpect(status().isOk());
        mvc.perform(get("/api/research/lists").with(as(visitor)))
                .andExpect(jsonPath("$[0].name").value("Blockchain developers"))
                .andExpect(jsonPath("$[0].description").value("Smart contracts"))
                .andExpect(jsonPath("$[1].name").value("Salesforce"));
        mvc.perform(get("/api/research").with(as(visitor))).andExpect(jsonPath("$.name").value("Blockchain developers"));

        // hidden: gone for job seekers (tabs, the list itself), still there for the admin
        mvc.perform(patch("/api/admin/company-lists/" + salesforce).with(as(admin)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"visibleToVisitors\":false}")).andExpect(status().isOk());
        mvc.perform(get("/api/research/lists").with(as(visitor))).andExpect(jsonPath("$.length()").value(2));    // Blockchain and SDE
        mvc.perform(get("/api/research").param("list", String.valueOf(salesforce)).with(as(visitor))).andExpect(status().isNotFound());
        mvc.perform(get("/api/research").param("list", "SALESFORCE").with(as(visitor))).andExpect(status().isNotFound());
        mvc.perform(get("/api/research").param("list", String.valueOf(salesforce)).with(as(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(3));
        assertThat(research.find(ResearchList.SALESFORCE, "Atlassian")).isEmpty();      // nor on the job cards

        // delete: first what it removes, then it is gone with its companies and their statuses
        Long atlassian = rows.findByListIdOrderByRankAscIdAsc(salesforce).get(0).getId();
        research.setStatus(visitor.getId(), atlassian, "Applied");
        mvc.perform(get("/api/admin/company-lists/" + salesforce + "/delete-check").with(as(admin)))
                .andExpect(jsonPath("$.companies").value(3)).andExpect(jsonPath("$.statuses").value(1));
        mvc.perform(delete("/api/admin/company-lists/" + salesforce).with(as(admin)).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.deletedCompanies").value(3)).andExpect(jsonPath("$.deletedStatuses").value(1));
        assertThat(lists.existsById(salesforce)).isFalse();
        assertThat(rows.countByListId(salesforce)).isZero();
        assertThat(statuses.existsByUserIdAndRowId(visitor.getId(), atlassian)).isFalse();
        assertThat(lists.existsById(blockchain)).isTrue();
    }

    @Test
    void noListOrEveryListHiddenShowsAnEmptyTab() throws Exception {
        mvc.perform(get("/api/research").with(as(visitor))).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0)).andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(get("/api/research/lists").with(as(visitor))).andExpect(jsonPath("$.length()").value(0));
    }

    // ------------------------------------------------------------------ uploading a sheet into a list

    @Test
    void aCsvWithOtherHeaderNamesFillsAList() throws Exception {
        CompanyList l = service.create(new CompanyListService.ListInput("Blockchain developer", null, "blockchain", true), "admin");
        String csv = "\uFEFFSr No;Organisation;Career Page;LinkedIn URL;Remarks;Chains\r\n"
                + "1;Polygon Labs;https://polygon.technology/careers;https://www.linkedin.com/company/polygon;\"Remote, India\";\"Ethereum; \"\"L2\"\"\"\n"
                + "2;CoinDCX;not a link;;\"Two\nlines\";Bitcoin\n"
                + ";;;;;\n";

        CompanyListService.UploadResult r = service.upload(l.getId(), "chains.csv", csv.getBytes(StandardCharsets.UTF_8), false);

        assertThat(r.added()).isEqualTo(2);
        assertThat(r.total()).isEqualTo(2);
        List<ResearchRow> got = rows.findByListIdOrderByRankAscIdAsc(l.getId());
        assertThat(got).extracting(ResearchRow::getCompany).containsExactly("Polygon Labs", "CoinDCX");
        ResearchRow polygon = got.get(0);
        assertThat(polygon.getRank()).isEqualTo(1);
        assertThat(polygon.getCareersUrl()).isEqualTo("https://polygon.technology/careers");
        assertThat(polygon.getList()).isEqualTo(ResearchList.OTHER);
        JsonNode details = com.jobhunter.util.Json.parse(polygon.getDetails());
        assertThat(details.path("notes").asString()).isEqualTo("Remote, India");
        assertThat(details.path("Chains").asString()).isEqualTo("Ethereum; \"L2\"");      // an extra column, kept as text
        assertThat(details.path("linkedin").asString()).isEqualTo("https://www.linkedin.com/company/polygon");
        assertThat(got.get(1).getCareersUrl()).isNull();                                   // only web addresses
        assertThat(com.jobhunter.util.Json.parse(got.get(1).getDetails()).path("notes").asString()).isEqualTo("Two\nlines");
        assertThat(CompanyListService.columnsOf(lists.findById(l.getId()).orElseThrow()))
                .extracting(c -> c.get("header")).contains("Career Page", "Remarks", "Chains");
    }

    @Test
    void anUploadedWorkbookUpdatesTheListAndKeepsTheStatusesOfTheCompaniesStillInIt() throws Exception {
        CompanyList l = service.create(new CompanyListService.ListInput("Fintech", null, null, true), "admin");
        service.upload(l.getId(), "v1.xlsx", xlsx(List.of(
                Arrays.asList("Company name", "Rank", "Careers page", "LinkedIn", "Notes", "Stack"),
                Arrays.asList("Razorpay", 1, new Link("Careers page", "https://razorpay.com/jobs"), "https://www.linkedin.com/company/razorpay", "Payments", "Java"),
                Arrays.asList("Zerodha", 2, "https://zerodha.com/careers", null, null, "Go"),
                Arrays.asList("Paytm", 3, null, null, null, null))), false);
        Map<String, Long> ids = idsByCompany(l);
        research.setStatus(visitor.getId(), ids.get("Razorpay"), "Applied");
        research.setStatus(visitor.getId(), ids.get("Paytm"), "Interested");

        // a new version of the sheet: Zerodha updated, Paytm gone, Groww new; with "remove the missing ones"
        CompanyListService.UploadResult r = service.upload(l.getId(), "v2.xlsx", xlsx(List.of(
                Arrays.asList("Rank", "Company", "Careers", "Notes"),
                Arrays.asList(1, "Razorpay", "https://razorpay.com/jobs", "Payments, UPI"),
                Arrays.asList(2, "Groww", "https://groww.in/careers", null),
                Arrays.asList(3, "Zerodha", "https://zerodha.com/careers", "Broking"))), true);

        assertThat(r.added()).isEqualTo(1);
        assertThat(r.updated()).isEqualTo(2);
        assertThat(r.removed()).isEqualTo(1);
        Map<String, Long> after = idsByCompany(l);
        assertThat(after.keySet()).containsExactlyInAnyOrder("Razorpay", "Groww", "Zerodha");
        assertThat(after.get("Razorpay")).isEqualTo(ids.get("Razorpay"));                  // the same row: its statuses stay
        assertThat(statusShown(l, visitor, "Razorpay")).isEqualTo("Applied");
        assertThat(statuses.existsByUserIdAndRowId(visitor.getId(), ids.get("Paytm"))).isFalse();
        assertThat(rows.findById(after.get("Zerodha")).orElseThrow().getRank()).isEqualTo(3);

        // a file without a "Company" column changes nothing
        assertThatThrownBy(() -> service.upload(l.getId(), "bad.csv", "Name,Pay\nAcme,5\n".getBytes(StandardCharsets.UTF_8), true))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Company");
        assertThat(rows.countByListId(l.getId())).isEqualTo(3);
    }

    @Test
    void theAdminUploadsThroughTheApiAndAddsEditsAndRemovesCompaniesByHand() throws Exception {
        CompanyList l = service.create(new CompanyListService.ListInput("Data engineering", null, "data engineer", true), "admin");
        mvc.perform(post("/api/admin/company-lists/" + l.getId() + "/upload").param("fileName", "list.csv").with(as(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_OCTET_STREAM).content("Company,Rank\nSnowflake,1\n".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.added").value(1));

        String added = mvc.perform(post("/api/admin/company-lists/" + l.getId() + "/rows").with(as(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"company\":\"Databricks\",\"careersUrl\":\"https://www.databricks.com/company/careers\","
                                + "\"linkedinUrl\":\"https://www.linkedin.com/company/databricks\",\"notes\":\"Spark\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rank").value(2))
                .andExpect(jsonPath("$.links.linkedin").value("https://www.linkedin.com/company/databricks"))
                .andReturn().getResponse().getContentAsString();
        Long rowId = Long.valueOf(added.replaceAll("(?s).*?\"id\":(\\d+).*", "$1"));
        mvc.perform(post("/api/admin/company-lists/" + l.getId() + "/rows").with(as(admin)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"company\":\"Bad\",\"careersUrl\":\"javascript:alert(1)\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(patch("/api/admin/company-lists/" + l.getId() + "/rows/" + rowId).with(as(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"company\":\"Databricks India\",\"rank\":7,\"notes\":\"\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.company").value("Databricks India")).andExpect(jsonPath("$.rank").value(7));
        mvc.perform(get("/api/research").param("list", String.valueOf(l.getId())).with(as(visitor)))
                .andExpect(jsonPath("$.items[1].company").value("Databricks India"))
                .andExpect(jsonPath("$.columns[?(@.key == 'linkedin')]").exists());

        research.setStatus(visitor.getId(), rowId, "Applied");
        mvc.perform(delete("/api/admin/company-lists/" + l.getId() + "/rows/" + rowId).with(as(admin)).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.deletedStatuses").value(1));
        assertThat(rows.existsById(rowId)).isFalse();
        mvc.perform(delete("/api/admin/company-lists/" + l.getId() + "/rows/" + rowId).with(as(admin)).with(csrf()))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ the keywords behind "Matching"

    @Test
    void theListsKeywordsDecideTheMatchingCount() {
        CompanyList l = service.create(new CompanyListService.ListInput("Blockchain developer", null, "blockchain, solidity", true), "admin");
        service.addRow(l.getId(), new CompanyListService.RowInput("Acme Chain", 1, null, null, null, null, null, null, null));
        job("Acme Chain", "Blockchain Developer");
        job("Acme Chain Pvt Ltd", "Senior Solidity Engineer (Remote)");
        job("Acme Chain", "Java Developer");
        job("Acme Chain", "Blockchainist");                      // whole words only
        job("Other Company", "Blockchain Developer");            // another company

        Map<String, Object> row = rowsOf(research.list(lists.findById(l.getId()).orElseThrow(), visitor.getId())).get(0);
        assertThat(row).containsEntry("openJobs", 4L).containsEntry("matchingJobs", 2L);
        assertThat(row.get("matchingQuery")).isIn("blockchain", "solidity");

        service.update(l.getId(), new CompanyListService.ListInput(null, null, "java", null));
        Map<String, Object> list = research.list(lists.findById(l.getId()).orElseThrow(), visitor.getId());
        assertThat(rowsOf(list).get(0)).containsEntry("matchingJobs", 1L).containsEntry("matchingQuery", "java");
        assertThat(list).containsEntry("matchingBy", "keywords").containsEntry("withMatchingJobs", 1);

        service.update(l.getId(), new CompanyListService.ListInput(null, null, "", null));   // no keywords: the skills decide
        list = research.list(lists.findById(l.getId()).orElseThrow(), visitor.getId());
        assertThat(list).containsEntry("matchingBy", "skills");
        assertThat(rowsOf(list).get(0)).containsEntry("matchingJobs", 0L);
    }

    @Test
    void keywordsAreCheckedAndCleanedUp() {
        assertThat(CompanyListService.keywords(" Web3 ,web3;; Smart  Contract\nDeFi ")).containsExactly("web3", "smart contract", "defi");
        assertThat(CompanyListService.keywords(null)).isEmpty();
        assertThatThrownBy(() -> CompanyListService.keywords("x".repeat(61))).isInstanceOf(IllegalArgumentException.class);
        String tooMany = String.join(",", java.util.stream.IntStream.rangeClosed(1, 21).mapToObj(i -> "k" + i).toList());
        assertThatThrownBy(() -> CompanyListService.keywords(tooMany)).isInstanceOf(IllegalArgumentException.class);
        assertThat(ResearchService.wholeWord("java").matcher("sde-2 (java)").find()).isTrue();
        assertThat(ResearchService.wholeWord("java").matcher("javascript developer").find()).isFalse();
    }

    // ------------------------------------------------------------------ job seekers only read

    @Test
    void aJobSeekerCannotChangeTheListsAndTheAdminNeedsTheCsrfToken() throws Exception {
        CompanyList l = service.create(new CompanyListService.ListInput("Cloud", null, "aws", true), "admin");
        String path = "/api/admin/company-lists";
        mvc.perform(get(path).with(as(visitor))).andExpect(status().isForbidden());
        mvc.perform(post(path).with(as(visitor)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Mine\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(patch(path + "/" + l.getId()).with(as(visitor)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"visibleToVisitors\":false}")).andExpect(status().isForbidden());
        mvc.perform(delete(path + "/" + l.getId()).with(as(visitor)).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(path + "/" + l.getId() + "/upload").with(as(visitor)).with(csrf())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).content("Company\nAcme\n".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isForbidden());
        mvc.perform(post(path + "/" + l.getId() + "/rows").with(as(visitor)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"company\":\"Acme\"}")).andExpect(status().isForbidden());
        mvc.perform(get("/admin/company-lists").with(as(visitor))).andExpect(status().isForbidden());

        // the admin without the CSRF token: refused too
        mvc.perform(post(path).with(as(admin)).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"No token\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(delete(path + "/" + l.getId()).with(as(admin))).andExpect(status().isForbidden());
        assertThat(lists.findAll()).extracting(CompanyList::getName).containsExactly("Cloud");
        mvc.perform(get("/admin/company-lists").with(as(admin))).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ helpers

    private ResearchRow oldRow(ResearchList sheet, int rank, String company) {
        ResearchRow r = new ResearchRow();
        r.setList(sheet);
        r.setRank(rank);
        r.setCompany(company);
        r.setCompanyKey(com.jobhunter.service.IngestService.companyKey(company));
        r.setSheetStatus(ResearchService.DEFAULT_STATUS);
        return rows.save(r);
    }

    private String statusShown(CompanyList l, AppUser user, String company) {
        return rowsOf(research.list(lists.findById(l.getId()).orElseThrow(), user.getId())).stream()
                .filter(m -> company.equals(m.get("company"))).findFirst().orElseThrow().get("myStatus").toString();
    }

    private Map<String, Long> idsByCompany(CompanyList l) {
        Map<String, Long> out = new java.util.HashMap<>();
        for (ResearchRow r : rows.findByListIdOrderByRankAscIdAsc(l.getId())) out.put(r.getCompany(), r.getId());
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rowsOf(Map<String, Object> list) {
        return (List<Map<String, Object>>) list.get("rows");
    }

    private static byte[] xlsx(List<List<Object>> sheet) {
        return new TestXlsx().sheet("Companies", sheet).build();
    }

    private void job(String company, String title) {
        Job j = new Job();
        j.setDedupeKey(company + "|" + title);
        j.setSource("test");
        j.setTitle(title);
        j.setCompany(company);
        j.setUrl("https://example.com/jobs/" + Math.abs((company + title).hashCode()));
        j.setFirstSeen(Instant.now());
        j.setLastSeen(Instant.now());
        jobs.save(j);
    }
}
