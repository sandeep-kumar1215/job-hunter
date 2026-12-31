package com.jobhunter.companies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.companies.CompanyWorkbookFile.Link;
import com.jobhunter.contacts.Contact;
import com.jobhunter.contacts.ContactRepository;
import com.jobhunter.contacts.ContactVisibility;
import com.jobhunter.contacts.TestUsers;
import com.jobhunter.model.Company;
import com.jobhunter.model.DiscoveryStatus;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.AppUserService;
import com.jobhunter.service.IngestService;
import com.jobhunter.service.RefreshService;
import com.jobhunter.source.JobSource;

/**
 * The admin imports a companies workbook through the API: companies added, merged and never doubled, HR contacts kept
 * for the admin's approval, and visitors kept out. The whole app on its own in-memory database; the workbook is made
 * in the test, and nothing goes online (the import itself makes no request).
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:companies-import-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",
        "jobhunter.research.file=target/companies-import-test/no-workbook.xlsx",
        "logging.file.name="
})
class CompanyImportTest {

    private static final String GOOGLE = "https://www.google.com/search?q=%22Quillfox%22%20careers";
    private static final String IMPORT = "/api/admin/companies/import";

    @Autowired WebApplicationContext context;
    @Autowired AppUserService users;
    @Autowired AppUserRepository userRepo;
    @Autowired CompanyRepository companies;
    @Autowired ContactRepository contacts;
    @Autowired RefreshService refresh;
    private MockMvc mvc;
    private AppUser admin;

    @BeforeEach
    void cleanDatabaseAndLogIn() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        admin = TestUsers.admin(users);
        contacts.deleteAll();
        companies.deleteAll();
    }

    /** Three companies (one with only a search shortcut) and their HR contacts, one e-mail address unusable. */
    private static byte[] workbook() {
        return new CompanyWorkbookFile()
                .sheet("Companies", CompanyWorkbookFile.companiesHeader(), List.of(
                        company("Quillfox Analytics", "https://www.linkedin.com/company/quillfox", "https://quillfox.example.com/careers", "Software Development"),
                        company("Brambleware", "https://in.linkedin.com/company/brambleware", "https://jobs.lever.co/brambleware", "Financial Services"),
                        Arrays.asList("Tinpot Robotics", null, new Link("Search jobs", GOOGLE), null, null, null, null, "Directory", 3)))
                .sheet("HR contacts", CompanyWorkbookFile.contactsHeader(), List.of(
                        Arrays.asList("Quillfox Analytics", new Link("hr@quillfox.example.com", "mailto:hr@quillfox.example.com"),
                                new Link("Employer site", "https://quillfox.example.com/contact"), "Ravi Menon",
                                new Link("View profile", "https://in.linkedin.com/in/ravi-menon-qf"), null, null, null, null, null, null, 1),
                        Arrays.asList("Tinpot Robotics", "not-an-email", null, null, null, null, null, null, null, null, null, 2)))
                .build();
    }

    private static List<Object> company(String name, String linkedin, String careers, String industry) {
        return Arrays.asList(name, new Link("Company page", linkedin), new Link("Careers", careers), industry,
                new Link("Find roles", GOOGLE), new Link("Find roles", GOOGLE), new Link("Find roles", GOOGLE), "Directory", 1);
    }

    private org.springframework.test.web.servlet.ResultActions importAs(AppUser user, byte[] file, boolean preview) throws Exception {
        return mvc.perform(post(IMPORT).param("preview", String.valueOf(preview)).with(TestUsers.as(user)).with(csrf())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).content(file));
    }

    private Company stored(String name) {
        return companies.findByName(name).orElseThrow();
    }

    @Test
    void anAdminImportsAWorkbookWithItsCompaniesLinksAndHrContacts() throws Exception {
        // Act
        importAs(admin, workbook(), false).andExpect(status().isOk())
                .andExpect(jsonPath("$.preview").value(false))
                .andExpect(jsonPath("$.companies.inFile").value(3))
                .andExpect(jsonPath("$.companies.added").value(3))
                .andExpect(jsonPath("$.companies.careersPages").value(2))
                .andExpect(jsonPath("$.companies.linkedinPages").value(2))
                .andExpect(jsonPath("$.companies.readersFound").value(1))
                .andExpect(jsonPath("$.contacts.inFile").value(3))
                .andExpect(jsonPath("$.contacts.added").value(2))
                .andExpect(jsonPath("$.contacts.notUsable").value(1));

        // Assert: the companies, with real pages only
        Company quillfox = stored("Quillfox Analytics");
        assertThat(quillfox.getCareersUrl()).isEqualTo("https://quillfox.example.com/careers");
        assertThat(quillfox.getLinkedinUrl()).isEqualTo("https://www.linkedin.com/company/quillfox/");
        assertThat(quillfox.getIndustry()).isEqualTo("Software Development");
        assertThat(quillfox.getListSource()).isEqualTo("Directory");
        assertThat(quillfox.getDiscoveryStatus()).as("left for the discovery runs").isNull();
        assertThat(stored("Brambleware").getAtsType()).as("Lever shows in the address: no request needed").isEqualTo("lever");
        assertThat(stored("Brambleware").getDiscoveryStatus()).isEqualTo(DiscoveryStatus.DETECTED);
        assertThat(stored("Tinpot Robotics").getCareersUrl()).as("a Google search is no careers page").isNull();

        // Assert: the contacts wait for the admin, who owns them
        List<Contact> imported = contacts.findAll();
        assertThat(imported).extracting(Contact::getEmail).containsExactlyInAnyOrder("hr@quillfox.example.com", null);
        assertThat(imported).allSatisfy(c -> {
            assertThat(c.getVisibility()).isEqualTo(ContactVisibility.SUGGESTED);
            assertThat(c.getOwnerUserId()).isEqualTo(admin.getId());
            assertThat(c.getSource()).isEqualTo("workbook");
            assertThat(c.getCompany()).isEqualTo("Quillfox Analytics");
        });
        assertThat(imported).extracting(Contact::getLinkedinUrl).contains("https://www.linkedin.com/in/ravi-menon-qf/");
    }

    @Test
    void importingTheSameFileAgainChangesNothing() throws Exception {
        importAs(admin, workbook(), false).andExpect(status().isOk());

        importAs(admin, workbook(), false).andExpect(status().isOk())
                .andExpect(jsonPath("$.companies.added").value(0))
                .andExpect(jsonPath("$.companies.updated").value(0))
                .andExpect(jsonPath("$.companies.unchanged").value(3))
                .andExpect(jsonPath("$.contacts.added").value(0))
                .andExpect(jsonPath("$.contacts.unchanged").value(2));

        assertThat(companies.count()).isEqualTo(3);
        assertThat(contacts.count()).isEqualTo(2);
    }

    @Test
    void aPreviewCountsWhatTheImportWouldDoAndSavesNothing() throws Exception {
        importAs(admin, workbook(), true).andExpect(status().isOk())
                .andExpect(jsonPath("$.preview").value(true))
                .andExpect(jsonPath("$.companies.added").value(3))
                .andExpect(jsonPath("$.contacts.added").value(2));

        assertThat(companies.count()).isZero();
        assertThat(contacts.count()).isZero();
    }

    @Test
    void aKnownCompanyKeepsItsNameAndFeedAndGetsItsLinkedinPageAndIndustry() throws Exception {
        // Arrange: the app already reads "Quillfox Analytics Pvt Ltd" through Greenhouse
        Company known = new Company();
        known.setName("Quillfox Analytics Pvt Ltd");
        known.setAtsType("greenhouse");
        known.setAtsParams("{\"token\":\"quillfox\"}");
        known.setCareersUrl("https://boards.greenhouse.io/quillfox");
        companies.save(known);

        // Act: the file calls it "Quillfox Analytics"
        importAs(admin, workbook(), false).andExpect(status().isOk())
                .andExpect(jsonPath("$.companies.added").value(2))
                .andExpect(jsonPath("$.companies.updated").value(1))
                .andExpect(jsonPath("$.matchedUnderOtherName[0]")
                        .value(org.hamcrest.Matchers.startsWith("Quillfox Analytics → Quillfox Analytics Pvt Ltd")));

        // Assert
        Company merged = stored("Quillfox Analytics Pvt Ltd");
        assertThat(merged.getAtsType()).isEqualTo("greenhouse");
        assertThat(merged.getAtsParams()).isEqualTo("{\"token\":\"quillfox\"}");
        assertThat(merged.getCareersUrl()).isEqualTo("https://boards.greenhouse.io/quillfox");
        assertThat(merged.getLinkedinUrl()).isEqualTo("https://www.linkedin.com/company/quillfox/");
        assertThat(merged.getIndustry()).isEqualTo("Software Development");
        assertThat(companies.findByName("Quillfox Analytics")).isEmpty();
        assertThat(contacts.findAll()).extracting(Contact::getCompany).containsOnly("Quillfox Analytics Pvt Ltd");
    }

    @Test
    void workbookContactsReachTheHrDirectoryOnlyWhenTheAdminApprovesThem() throws Exception {
        AppUser visitor = TestUsers.visitor(users, userRepo, "workbook-visitor");
        importAs(admin, workbook(), false).andExpect(status().isOk());
        mvc.perform(get("/api/directory").with(TestUsers.as(visitor))).andExpect(jsonPath("$.total").value(0));

        // The admin sees the company with its waiting inbox and person, and approves the team inbox in one click
        mvc.perform(get("/api/admin/contacts/review").with(TestUsers.as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.waiting").value(2))
                .andExpect(jsonPath("$.items[0].company").value("Quillfox Analytics"))
                .andExpect(jsonPath("$.items[0].inboxes[0].email").value("hr@quillfox.example.com"))
                .andExpect(jsonPath("$.items[0].inboxes[0].sourceDetail").value("https://quillfox.example.com/contact"))
                .andExpect(jsonPath("$.items[0].people[0].name").value("Ravi Menon"));
        String key = IngestService.companyKey("Quillfox Analytics");
        mvc.perform(post("/api/admin/contacts/review/decide").with(TestUsers.as(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"companyKey\":\"" + key + "\",\"kind\":\"INBOXES\",\"visibility\":\"PUBLIC\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.changed").value(1));

        // Only the approved inbox is in the directory; the person still waits
        mvc.perform(get("/api/directory").with(TestUsers.as(visitor)))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].email").value("hr@quillfox.example.com"));
        mvc.perform(get("/api/admin/contacts/review").with(TestUsers.as(admin))).andExpect(jsonPath("$.waiting").value(1));
    }

    @Test
    void aVisitorCanNeitherImportNorReviewNorStartACheck() throws Exception {
        AppUser visitor = TestUsers.visitor(users, userRepo, "curious-visitor");

        importAs(visitor, workbook(), false).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/companies/discovery").with(TestUsers.as(visitor))).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/companies/discovery/check").with(TestUsers.as(visitor)).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/contacts/review").with(TestUsers.as(visitor))).andExpect(status().isForbidden());
        assertThat(companies.count()).isZero();
    }

    @Test
    void visitorsSeeTheCompaniesWithTheirCareersAndLinkedinPages() throws Exception {
        AppUser visitor = TestUsers.visitor(users, userRepo, "reading-visitor");
        importAs(admin, workbook(), false).andExpect(status().isOk());

        mvc.perform(get("/api/companies").param("q", "financial").with(TestUsers.as(visitor))).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].name").value("Brambleware"))
                .andExpect(jsonPath("$.items[0].careersUrl").value("https://jobs.lever.co/brambleware"))
                .andExpect(jsonPath("$.items[0].linkedinUrl").value("https://www.linkedin.com/company/brambleware/"))
                .andExpect(jsonPath("$.items[0].industry").value("Financial Services"));
    }

    @Test
    void aFileThatIsNoCompaniesWorkbookIsRefusedWithAMessage() throws Exception {
        importAs(admin, new byte[] {0x50, 0x00, 0x01, 0x02, 0x03, 0x04}, false)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString(".xlsx")));
    }

    @Test
    void theAdminSeesTheProgressAndTheDiscoveryRunsWithEveryRefreshBeforeTheCompanyFeeds() throws Exception {
        importAs(admin, workbook(), false).andExpect(status().isOk());

        mvc.perform(get("/api/admin/companies/discovery").with(TestUsers.as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.waiting").value(1))
                .andExpect(jsonPath("$.detected").value(1))
                .andExpect(jsonPath("$.withoutCareersPage").value(1))
                .andExpect(jsonPath("$.batchSize").value(DiscoverySettings.DEFAULT_PER_RUN));
        List<String> order = refresh.sources().stream().map(JobSource::name).toList();
        assertThat(order).contains(CompanyDiscoveryStep.NAME);
        assertThat(order.indexOf(CompanyDiscoveryStep.NAME)).isLessThan(order.indexOf("company-feeds"));
    }
}
