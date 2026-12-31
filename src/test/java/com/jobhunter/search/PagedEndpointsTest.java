package com.jobhunter.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.Company;
import com.jobhunter.model.Job;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.repo.JobRepository;
import com.jobhunter.research.CompanyList;
import com.jobhunter.research.CompanyListRepository;
import com.jobhunter.research.ResearchList;
import com.jobhunter.research.ResearchRow;
import com.jobhunter.research.ResearchRowRepository;
import com.jobhunter.research.ResearchStatusRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/**
 * Every list that can grow answers one page at a time in the shape {items, total, page, size, pages}, with the
 * limits (size capped, a negative page = the first page), and keeps the fields the dashboard already reads.
 */
class PagedEndpointsTest extends AdminTestSupport {

    @Autowired CompanyRepository companies;
    @Autowired JobRepository jobs;
    @Autowired ResearchRowRepository researchRows;
    @Autowired CompanyListRepository companyLists;
    @Autowired ResearchStatusRepository researchStatuses;

    private JsonNode getJson(MockHttpServletRequestBuilder request) throws Exception {
        return Json.parse(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private static void assertPage(JsonNode page, long total, int number, int size, int pages, int items) {
        assertThat(page.path("total").asLong()).as("total").isEqualTo(total);
        assertThat(page.path("page").asInt()).as("page").isEqualTo(number);
        assertThat(page.path("size").asInt()).as("size").isEqualTo(size);
        assertThat(page.path("pages").asInt()).as("pages").isEqualTo(pages);
        assertThat(page.path("items")).as("items").hasSize(items);
    }

    private static List<String> values(JsonNode page, String field) {
        List<String> out = new ArrayList<>();
        for (JsonNode item : page.path("items")) out.add(item.path(field).asString());
        return out;
    }

    @Test
    void theCompaniesTabIsPagedAndSearchedOnTheServer() throws Exception {
        String prefix = "Pagerco" + System.nanoTime();
        companies.saveAll(List.of(company(prefix + " A", "greenhouse"), company(prefix + " B", "lever"),
                company(prefix + " C", null)));
        AppUser asha = visitor("paging-asha");

        JsonNode first = getJson(get("/api/companies").param("q", prefix).param("size", "2").with(as(asha)));
        assertPage(first, 3, 0, 2, 2, 2);
        assertThat(values(first, "name")).containsExactly(prefix + " A", prefix + " B");
        assertThat(first.path("items").path(0).has("openJobs")).isTrue();
        // a job seeker's directory has nothing about how a company is read (companies.CompanyDirectoryTest)
        assertThat(first.path("items").path(0).has("lastError")).isFalse();

        assertThat(values(getJson(get("/api/companies").param("q", prefix).param("size", "2").param("page", "1")
                .with(as(asha))), "name")).containsExactly(prefix + " C");
        assertPage(getJson(get("/api/companies").param("q", prefix.toUpperCase()).with(as(asha))), 3, 0, 50, 1, 3);
        // the admin's technical table: the job system filter and the read details
        JsonNode table = getJson(get("/api/companies").param("q", prefix).param("size", "2").with(as(admin)));
        assertPage(table, 3, 0, 2, 2, 2);
        assertThat(table.path("items").path(0).path("supported").asBoolean()).isTrue();
        assertThat(table.path("items").path(0).has("lastError")).isTrue();
        assertThat(values(getJson(get("/api/companies").param("q", prefix).param("ats", "LEVER").with(as(admin))), "name"))
                .containsExactly(prefix + " B");
    }

    @Test
    void theUsersListIsPagedNewestFirstWithinItsLimits() throws Exception {
        visitor("paging-older");
        AppUser newest = visitor("paging-newest-" + System.nanoTime());
        long everybody = userRepo.count();

        JsonNode one = getJson(get("/api/admin/users").param("size", "1").with(as(admin)));
        assertPage(one, everybody, 0, 1, (int) everybody, 1);
        assertThat(one.path("items").path(0).path("id").asLong()).isEqualTo(newest.getId());

        JsonNode capped = getJson(get("/api/admin/users").param("page", "-4").param("size", "100000").with(as(admin)));
        assertThat(capped.path("page").asInt()).isZero();
        assertThat(capped.path("size").asInt()).isEqualTo(PageResult.MAX_SIZE);
    }

    @Test
    void myContactsArePagedAndKeepTheirDueCountAndCompanies() throws Exception {
        AppUser owner = visitor("paging-contacts-" + System.nanoTime());
        for (String name : List.of("Asha Rao", "Bilal Khan", "Chitra Iyer")) {
            mvc.perform(post("/api/contacts").with(as(owner)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"name\":\"" + name + "\",\"company\":\"Acme\"}")).andExpect(status().isOk());
        }

        JsonNode first = getJson(get("/api/contacts").param("size", "2").with(as(owner)));
        assertPage(first, 3, 0, 2, 2, 2);
        assertThat(first.path("due").asInt()).isZero();
        assertThat(first.path("companies").path(0).asString()).isEqualTo("Acme");
        assertPage(getJson(get("/api/contacts").param("size", "2").param("page", "1").with(as(owner))), 3, 1, 2, 2, 1);
        assertPage(getJson(get("/api/contacts").param("q", "bilal").with(as(owner))), 1, 0, 50, 1, 1);
    }

    @Test
    void theDirectoryAnswersInThePagedShapeWithItsCompanies() throws Exception {
        JsonNode page = getJson(get("/api/directory").param("page", "-2").param("size", "1000").with(as(visitor("paging-dir"))));

        assertThat(page.path("page").asInt()).isZero();
        assertThat(page.path("size").asInt()).isEqualTo(100);
        assertThat(page.has("total")).isTrue();
        assertThat(page.has("pages")).isTrue();
        assertThat(page.path("items").isArray()).isTrue();
        assertThat(page.path("companies").isArray()).isTrue();
    }

    @Test
    void applicationsArePagedButTheirCountsCoverEveryApplication() throws Exception {
        AppUser applicant = visitor("paging-apps-" + System.nanoTime());
        for (int i = 0; i < 3; i++) {
            Job job = jobs.save(job("Applied Developer " + i + " " + System.nanoTime()));
            mvc.perform(patch("/api/jobs/" + job.getId()).with(as(applicant)).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPLIED\"}")).andExpect(status().isOk());
        }

        JsonNode first = getJson(get("/api/applications").param("size", "2").with(as(applicant)));
        assertPage(first, 3, 0, 2, 2, 2);
        assertThat(first.path("counts").path("APPLIED").asInt()).isEqualTo(3);
        assertThat(first.path("responseRate").asInt()).isZero();
        assertThat(first.path("items").path(0).path("job").path("title").asString()).startsWith("Applied Developer");
        assertThat(first.has("unlinked")).isTrue();
        assertPage(getJson(get("/api/applications").param("size", "2").param("page", "1").with(as(applicant))), 3, 1, 2, 2, 1);
    }

    @Test
    void theJobsPageKeepsItsFieldsAndNowSaysItsSize() throws Exception {
        JsonNode page = getJson(get("/api/jobs").param("size", "100000").param("page", "-1").param("status", "ALL")
                .with(as(visitor("paging-jobs"))));

        assertThat(page.path("page").asInt()).isZero();
        assertThat(page.path("size").asInt()).isEqualTo(200);         // the Jobs page's own limit
        for (String field : List.of("items", "total", "pages", "skillMode")) assertThat(page.has(field)).as(field).isTrue();
    }

    @Test
    void aHugePageNumberIsAnEmptyPageNotAnError() throws Exception {
        String huge = String.valueOf(Integer.MAX_VALUE);
        for (String url : List.of("/api/admin/search-backlog", "/api/admin/users", "/api/directory", "/api/companies",
                "/api/contacts", "/api/applications", "/api/research", "/api/jobs")) {
            String body = mvc.perform(get(url).param("page", huge).param("size", "100").with(as(admin)))
                    .andReturn().getResponse().getContentAsString();
            JsonNode page = Json.parse(body);
            assertThat(page.path("items").isArray()).as(url + " answered " + body).isTrue();
            assertThat(page.path("items")).as(url).isEmpty();
        }
    }

    @Test
    void aVisitorCannotPageThroughAnotherUsersLists() throws Exception {
        AppUser owner = visitor("paging-owner-" + System.nanoTime());
        AppUser other = visitor("paging-other-" + System.nanoTime());
        mvc.perform(post("/api/contacts").with(as(owner)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Private Person\",\"company\":\"Acme\"}")).andExpect(status().isOk());
        Job applied = jobs.save(job("Owner Applied " + System.nanoTime()));
        mvc.perform(patch("/api/jobs/" + applied.getId()).with(as(owner)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPLIED\"}")).andExpect(status().isOk());
        String ownerId = String.valueOf(owner.getId());

        // ?userId= is the admin's "view as": a visitor's is ignored, so he sees his own (empty) lists
        assertThat(getJson(get("/api/contacts").param("userId", ownerId).with(as(other))).path("total").asLong()).isZero();
        assertThat(getJson(get("/api/applications").param("userId", ownerId).with(as(other))).path("total").asLong())
                .isZero();
        assertThat(getJson(get("/api/jobs").param("userId", ownerId).param("status", "APPLIED").with(as(other)))
                .path("total").asLong()).isZero();
        // the admin sees them
        assertThat(getJson(get("/api/contacts").param("userId", ownerId).with(as(admin))).path("total").asLong())
                .isEqualTo(1);
        assertThat(getJson(get("/api/applications").param("userId", ownerId).with(as(admin))).path("total").asLong())
                .isEqualTo(1);
    }

    @Test
    void companyListsAreFilteredSortedAndPagedOnTheServer() throws Exception {
        researchStatuses.deleteAll();
        researchRows.deleteAll();
        // Company names of this test only: other tests of the shared database keep jobs at "Alpha" or "Beta", and
        // the "matching" check below counts the jobs of the list's companies
        String tag = "Pagerco" + System.nanoTime();
        String alpha = tag + " Alpha";
        String beta = tag + " Beta";
        String gamma = tag + " Gamma";
        // Company lists are rows of a CompanyList now (found by its id), so the rows must point at the SDE list
        List<ResearchRow> rows = List.of(
                row(1, alpha, 30.0, null, "Product", "{\"hubs\":\"Pune, Bengaluru\"}"),
                row(2, beta, 50.0, null, "Service", null),
                row(3, gamma, null, 40.0, "Product", null));
        Long sdeList = sdeListId();
        for (ResearchRow r : rows) r.setListId(sdeList);
        researchRows.saveAll(rows);
        AppUser reader = visitor("paging-research");

        JsonNode first = getJson(get("/api/research").param("list", "SDE").param("size", "2").with(as(reader)));
        assertPage(first, 3, 0, 2, 2, 2);
        assertThat(values(first, "company")).containsExactly(alpha, beta);
        // Counts are keyed by the list's id now (lists are made by the admin, so no fixed names)
        assertThat(first.path("counts").path(String.valueOf(sdeList)).asInt()).isEqualTo(3);
        assertThat(first.path("categories").toString()).isEqualTo("[\"Product\",\"Service\"]");
        assertThat(first.path("statuses").toString()).contains("Not checked");

        assertThat(values(getJson(get("/api/research").param("list", "SDE").param("sort", "pay").with(as(reader))), "company"))
                .containsExactly(beta, gamma, alpha);
        assertPage(getJson(get("/api/research").param("list", "SDE").param("category", "Product").with(as(reader))), 2, 0, 50, 1, 2);
        assertThat(values(getJson(get("/api/research").param("list", "SDE").param("q", "PUNE").with(as(reader))), "company"))
                .containsExactly(alpha);
        assertPage(getJson(get("/api/research").param("list", "SDE").param("status", "Not checked").with(as(reader))), 3, 0, 50, 1, 3);
        assertPage(getJson(get("/api/research").param("list", "SDE").param("status", "Applied").with(as(reader))), 0, 0, 50, 0, 0);
        assertPage(getJson(get("/api/research").param("list", "SDE").param("matching", "true").with(as(reader))), 0, 0, 50, 0, 0);
    }

    private static Company company(String name, String atsType) {
        Company c = new Company();
        c.setName(name);
        c.setAtsType(atsType);
        return c;
    }

    private static Job job(String title) {
        Job j = new Job();
        long n = System.nanoTime();
        j.setDedupeKey("paging-test|" + title + "|" + n);
        j.setSource("greenhouse");
        j.setCompany("Pagingco");
        j.setTitle(title);
        j.setLocation("Pune, India");
        j.setUrl("https://boards.example.com/pagingco/jobs/" + n);
        j.setFirstSeen(Instant.now());
        j.setLastSeen(Instant.now());
        return j;
    }

    /**
     * The id of the SDE company list. CompanyListMigration makes it at start-up; another test may have hidden or
     * deleted it in the shared test context, so it is made again here if needed and always made visible.
     */
    private Long sdeListId() {
        CompanyList list = companyLists.findFirstByWorkbookSheetOrderByIdAsc(ResearchList.SDE).orElseGet(() -> {
            CompanyList made = new CompanyList();
            made.setName("SDE");
            made.setWorkbookSheet(ResearchList.SDE);
            made.setSortOrder(2);
            made.setCreatedAt(Instant.now());
            return made;
        });
        list.setVisibleToVisitors(true);   // a visitor must be able to open the list
        return companyLists.save(list).getId();
    }

    private static ResearchRow row(int rank, String company, Double payMid, Double payMax, String category, String details) {
        ResearchRow r = new ResearchRow();
        r.setList(ResearchList.SDE);
        r.setRank(rank);
        r.setCompany(company);
        r.setCompanyKey(company.toLowerCase());
        r.setPayMid(payMid);
        r.setPayMax(payMax);
        r.setCategory(category);
        r.setDetails(details);
        r.setSheetStatus("Not checked");
        return r;
    }
}
