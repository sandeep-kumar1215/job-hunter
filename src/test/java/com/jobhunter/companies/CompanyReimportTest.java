package com.jobhunter.companies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.contacts.Contact;
import com.jobhunter.contacts.ContactRepository;
import com.jobhunter.contacts.ContactSheetChangeRepository;
import com.jobhunter.contacts.ContactVisibility;
import com.jobhunter.contacts.TestUsers;
import com.jobhunter.model.Company;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.research.XlsxReader;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.AppUserService;

/**
 * The sheet keeps changing and the admin uploads it again: the preview groups its rows into new, updated, unchanged
 * and missing; the admin chooses what happens to the missing ones; approved contacts are never changed behind the
 * admin's back; and every import is in the history. The whole app on its own in-memory database; the files are CSV
 * files made in the test, and nothing goes online.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:companies-reimport-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",
        "jobhunter.research.file=target/companies-reimport-test/no-workbook.xlsx",
        "logging.file.name="
})
class CompanyReimportTest {

    private static final String IMPORT = "/api/admin/companies/import";
    private static final String CHANGES = "/api/admin/contacts/review/changes";
    /** One table with everything: CompanyWorkbook reads its companies and its HR contacts. */
    private static final String HEADER = "Company,Careers page,Industry,HR email,HR name,HR LinkedIn\n";
    private static final String FIRST_FILE = HEADER
            + "Acme,https://acme.example.com/careers,Software,hr@acme.example.com,,\n"
            + "Brambleware,https://brambleware.example.com/jobs,Finance,jobs@brambleware.example.com,,\n"
            + "Cobalt Labs,https://cobalt.example.com/careers,Health,talent@cobalt.example.com,Ravi Menon,https://www.linkedin.com/in/ravi-menon-cl\n";
    /** Acme as it was, Brambleware in another industry, Cobalt Labs gone, Dovetail new. */
    private static final String SECOND_FILE = HEADER
            + "Acme,https://acme.example.com/careers,Software,hr@acme.example.com,,\n"
            + "Brambleware,https://brambleware.example.com/jobs,Banking,jobs@brambleware.example.com,,\n"
            + "Dovetail,https://dovetail.example.com/careers,Retail,people@dovetail.example.com,,\n";

    @Autowired WebApplicationContext context;
    @Autowired AppUserService users;
    @Autowired AppUserRepository userRepo;
    @Autowired CompanyRepository companies;
    @Autowired ContactRepository contacts;
    @Autowired ContactSheetChangeRepository sheetChanges;
    @Autowired CompanyImportRecordRepository history;
    private MockMvc mvc;
    private AppUser admin;

    @BeforeEach
    void cleanDatabaseAndLogIn() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        admin = TestUsers.admin(users);
        sheetChanges.deleteAll();
        history.deleteAll();
        contacts.deleteAll();
        companies.deleteAll();
    }

    private ResultActions importFile(String csv, String... params) throws Exception {
        var request = post(IMPORT).with(TestUsers.as(admin)).with(csrf())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).content(csv.getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i + 1 < params.length; i += 2) request.param(params[i], params[i + 1]);
        return mvc.perform(request).andExpect(status().isOk());
    }

    private Contact contactWithEmail(String email) {
        return contacts.findAll().stream().filter(c -> email.equals(c.getEmail())).findFirst().orElseThrow();
    }

    @Test
    void thePreviewGroupsTheRowsIntoNewUpdatedUnchangedAndMissingAndSavesNothing() throws Exception {
        importFile(FIRST_FILE);

        importFile(SECOND_FILE, "preview", "true")
                .andExpect(jsonPath("$.tables[0]").value("The CSV file: 3 companies and 3 HR contacts rows"))
                .andExpect(jsonPath("$.companyGroups.added.names").value(Matchers.contains("Dovetail")))
                .andExpect(jsonPath("$.companyGroups.updated.names").value(Matchers.contains("Brambleware: industry")))
                .andExpect(jsonPath("$.companyGroups.unchanged.names").value(Matchers.contains("Acme")))
                .andExpect(jsonPath("$.companyGroups.missing.names").value(Matchers.contains("Cobalt Labs")))
                .andExpect(jsonPath("$.companies.missing").value(1))
                .andExpect(jsonPath("$.companies.missingRead").value(1))
                .andExpect(jsonPath("$.contactGroups.added.names").value(Matchers.contains("Dovetail: people@dovetail.example.com")))
                .andExpect(jsonPath("$.contactGroups.missing.count").value(2))
                .andExpect(jsonPath("$.contacts.missingWaiting").value(2))
                .andExpect(jsonPath("$.contacts.unchanged").value(2));

        assertThat(companies.count()).isEqualTo(3);
        assertThat(companies.findByName("Dovetail")).isEmpty();
        assertThat(history.count()).as("a preview is no import").isEqualTo(1);
    }

    @Test
    void missingRowsAreKeptUnlessTheAdminChoosesOtherwise() throws Exception {
        importFile(FIRST_FILE);

        importFile(SECOND_FILE).andExpect(jsonPath("$.companies.stoppedReading").value(0))
                .andExpect(jsonPath("$.contacts.withdrawn").value(0));

        assertThat(companies.findByName("Cobalt Labs").orElseThrow().isEnabled()).isTrue();
        assertThat(contacts.count()).isEqualTo(5);
    }

    @Test
    void stopReadingSwitchesOffMissingWorkbookCompaniesOnlyAndDeletesNothing() throws Exception {
        // Arrange: a company the admin added by hand, which no file mentions
        Company handAdded = new Company();
        handAdded.setName("Hand Added Ltd");
        handAdded.setCareersUrl("https://handadded.example.com/careers");
        handAdded.setLists("added");
        companies.save(handAdded);
        importFile(FIRST_FILE);

        // Act
        importFile(SECOND_FILE, "missingCompanies", "STOP_READING").andExpect(jsonPath("$.companies.stoppedReading").value(1));

        // Assert: switched off (the Read switch turns it on again), not deleted; the hand-added one untouched
        assertThat(companies.findByName("Cobalt Labs").orElseThrow().isEnabled()).isFalse();
        assertThat(companies.findByName("Hand Added Ltd").orElseThrow().isEnabled()).isTrue();
        assertThat(companies.count()).isEqualTo(5);
    }

    @Test
    void withdrawingWaitingSuggestionsDeletesThemButKeepsWorkedWithApprovedAndHandAddedContacts() throws Exception {
        // Arrange: Brambleware's inbox approved, Cobalt's inbox worked with, and a contact typed in by hand
        importFile(FIRST_FILE);
        Contact approved = contactWithEmail("jobs@brambleware.example.com");
        approved.setVisibility(ContactVisibility.PUBLIC);
        contacts.save(approved);
        Contact workedWith = contactWithEmail("talent@cobalt.example.com");
        workedWith.setStatus(Contact.CONTACTED);
        contacts.save(workedWith);
        Contact handTyped = new Contact();
        handTyped.setOwnerUserId(admin.getId());
        handTyped.setSource(Contact.SOURCE_MANUAL);
        handTyped.setCompany("Cobalt Labs");
        handTyped.setEmail("ceo@cobalt.example.com");
        contacts.save(handTyped);
        String withoutBrambleware = HEADER + "Acme,https://acme.example.com/careers,Software,hr@acme.example.com,,\n";

        // Act
        importFile(withoutBrambleware, "missingContacts", "WITHDRAW_SUGGESTED")
                .andExpect(jsonPath("$.contacts.missing").value(3))
                .andExpect(jsonPath("$.contacts.missingApproved").value(1))
                .andExpect(jsonPath("$.contacts.withdrawn").value(1))
                .andExpect(jsonPath("$.contacts.keptInUse").value(1))
                .andExpect(jsonPath("$.contacts.madePrivate").value(0));

        // Assert: Ravi Menon (waiting) is gone; the rest stays
        assertThat(contacts.findAll()).extracting(c -> c.getName() == null ? c.getEmail() : c.getName())
                .containsExactlyInAnyOrder("hr@acme.example.com", "jobs@brambleware.example.com", "talent@cobalt.example.com",
                        "ceo@cobalt.example.com");
        assertThat(contactWithEmail("talent@cobalt.example.com").getVisibility()).isEqualTo(ContactVisibility.PRIVATE);
        assertThat(contactWithEmail("jobs@brambleware.example.com").getVisibility()).isEqualTo(ContactVisibility.PUBLIC);
        assertThat(contactWithEmail("ceo@cobalt.example.com").getSource()).isEqualTo(Contact.SOURCE_MANUAL);
    }

    @Test
    void withdrawingAllTakesMissingApprovedContactsOutOfTheDirectoryAndKeepsThemPrivate() throws Exception {
        importFile(FIRST_FILE);
        Contact approved = contactWithEmail("talent@cobalt.example.com");
        approved.setVisibility(ContactVisibility.PUBLIC);
        approved.setApprovedAt(Instant.now());
        contacts.save(approved);

        importFile(SECOND_FILE, "missingContacts", "WITHDRAW_ALL").andExpect(jsonPath("$.contacts.madePrivate").value(1))
                .andExpect(jsonPath("$.contacts.withdrawn").value(1));

        Contact withdrawn = contactWithEmail("talent@cobalt.example.com");
        assertThat(withdrawn.getVisibility()).isEqualTo(ContactVisibility.PRIVATE);
        assertThat(withdrawn.getApprovedAt()).isNull();
        assertThat(withdrawn.getOwnerUserId()).isEqualTo(admin.getId());
    }

    @Test
    void aWaitingSuggestionTakesTheSheetsNewAddressAtOnce() throws Exception {
        importFile(FIRST_FILE);

        importFile(FIRST_FILE.replace("hr@acme.example.com", "careers@acme.example.com"))
                .andExpect(jsonPath("$.contacts.updated").value(1))
                .andExpect(jsonPath("$.contactGroups.updated.names[0]").value(Matchers.containsString("(e-mail)")));

        assertThat(contacts.count()).as("the same inbox, not a second one").isEqualTo(4);
        assertThat(contactWithEmail("careers@acme.example.com").getVisibility()).isEqualTo(ContactVisibility.SUGGESTED);
    }

    @Test
    void anApprovedContactThatTheSheetChangesWaitsForTheAdminToAcceptOrIgnore() throws Exception {
        // Arrange: Acme's inbox is in the HR directory
        importFile(FIRST_FILE);
        Contact approved = contactWithEmail("hr@acme.example.com");
        approved.setVisibility(ContactVisibility.PUBLIC);
        contacts.save(approved);

        // Act: the sheet now has another address
        importFile(FIRST_FILE.replace("hr@acme.example.com", "careers@acme.example.com"))
                .andExpect(jsonPath("$.contacts.changesWaiting").value(1))
                .andExpect(jsonPath("$.contactGroups.changesWaiting.names[0]").value("Acme: careers@acme.example.com (e-mail)"));

        // Assert: unchanged until the admin decides
        assertThat(contacts.findById(approved.getId()).orElseThrow().getEmail()).isEqualTo("hr@acme.example.com");
        String id = String.valueOf(sheetChanges.findAll().get(0).getId());
        mvc.perform(get(CHANGES).with(TestUsers.as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].field").value("e-mail"))
                .andExpect(jsonPath("$.items[0].oldValue").value("hr@acme.example.com"))
                .andExpect(jsonPath("$.items[0].newValue").value("careers@acme.example.com"));
        mvc.perform(post(CHANGES + "/" + id + "/accept").with(TestUsers.as(admin)).with(csrf())).andExpect(status().isOk());
        Contact accepted = contacts.findById(approved.getId()).orElseThrow();
        assertThat(accepted.getEmail()).isEqualTo("careers@acme.example.com");
        assertThat(accepted.getVisibility()).isEqualTo(ContactVisibility.PUBLIC);

        // An ignored change stays ignored while the sheet keeps it
        String third = FIRST_FILE.replace("hr@acme.example.com", "jobs@acme.example.com");
        importFile(third).andExpect(jsonPath("$.contacts.changesWaiting").value(1));
        String next = String.valueOf(sheetChanges.findAll().get(0).getId());
        mvc.perform(post(CHANGES + "/" + next + "/ignore").with(TestUsers.as(admin)).with(csrf())).andExpect(status().isOk());
        importFile(third).andExpect(jsonPath("$.contacts.changesWaiting").value(0));
        mvc.perform(get(CHANGES).with(TestUsers.as(admin))).andExpect(jsonPath("$.total").value(0));
        assertThat(contacts.findById(approved.getId()).orElseThrow().getEmail()).isEqualTo("careers@acme.example.com");
    }

    @Test
    void importingTheSameFileAgainChangesNothing() throws Exception {
        importFile(FIRST_FILE);

        importFile(FIRST_FILE).andExpect(jsonPath("$.companies.added").value(0))
                .andExpect(jsonPath("$.companies.updated").value(0))
                .andExpect(jsonPath("$.companies.unchanged").value(3))
                .andExpect(jsonPath("$.companies.missing").value(0))
                .andExpect(jsonPath("$.contacts.added").value(0))
                .andExpect(jsonPath("$.contacts.updated").value(0))
                .andExpect(jsonPath("$.contacts.unchanged").value(4))
                .andExpect(jsonPath("$.contacts.missing").value(0));

        assertThat(companies.count()).isEqualTo(3);
        assertThat(contacts.count()).isEqualTo(4);
    }

    @Test
    void theHistoryNotesEveryImportWithItsFileAdminAndChoiceAndKeepsTheLastFifty() throws Exception {
        for (int i = 0; i < CompanyImportService.HISTORY_SIZE; i++) {
            CompanyImportRecord old = new CompanyImportRecord();
            old.setFileName("old-" + i + ".xlsx");
            history.save(old);
        }

        importFile(FIRST_FILE, "fileName", "C:\\Users\\me\\Downloads\\India-Tech-Hiring.csv", "missingCompanies", "STOP_READING");

        mvc.perform(get("/api/admin/companies/imports").with(TestUsers.as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(CompanyImportService.HISTORY_SIZE))
                .andExpect(jsonPath("$[0].fileName").value("India-Tech-Hiring.csv"))
                .andExpect(jsonPath("$[0].adminName").value(Matchers.not(Matchers.emptyOrNullString())))
                .andExpect(jsonPath("$[0].companiesAdded").value(3))
                .andExpect(jsonPath("$[0].contactsAdded").value(4))
                .andExpect(jsonPath("$[0].missingCompanies").value("STOP_READING"))
                .andExpect(jsonPath("$[0].missingContacts").value("KEEP"));
        assertThat(history.findAll()).extracting(CompanyImportRecord::getFileName).doesNotContain("old-0.xlsx");
    }

    @Test
    void theAdminDownloadsTheTemplateAndSeesEveryHeaderTheImportKnows() throws Exception {
        byte[] workbook = mvc.perform(get("/api/admin/companies/template.xlsx").with(TestUsers.as(admin)))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", Matchers.containsString("attachment")))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(XlsxReader.read(workbook).sheets()).extracting(XlsxReader.Sheet::name).containsExactly("Companies", "HR contacts");
        mvc.perform(get("/api/admin/companies/template/hr-contacts.csv").with(TestUsers.as(admin))).andExpect(status().isOk())
                .andExpect(content().string(Matchers.startsWith("\uFEFFCompany,Recruiting inbox,Email source,HR lead,HR LinkedIn")));
        mvc.perform(get("/api/admin/companies/columns").with(TestUsers.as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.header == 'Hiring page')].alsoAccepted[*]").value(Matchers.hasItem("Careers URL")));
    }

    @Test
    void aWrongChoiceIsRefusedBeforeAnythingChanges() throws Exception {
        mvc.perform(post(IMPORT).param("missingCompanies", "DELETE").with(TestUsers.as(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_OCTET_STREAM).content(FIRST_FILE.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(Matchers.containsString("KEEP, STOP_READING")));
        assertThat(companies.count()).isZero();
    }

    @Test
    void onlyAnAdminMayImportOrSeeTheTemplateHistoryAndChangesAndEveryChangeNeedsTheSecurityToken() throws Exception {
        AppUser visitor = TestUsers.visitor(users, userRepo, "reimport-visitor");
        byte[] file = FIRST_FILE.getBytes(StandardCharsets.UTF_8);

        mvc.perform(post(IMPORT).with(TestUsers.as(visitor)).with(csrf()).contentType(MediaType.APPLICATION_OCTET_STREAM).content(file))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/companies/imports").with(TestUsers.as(visitor))).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/companies/template.xlsx").with(TestUsers.as(visitor))).andExpect(status().isForbidden());
        mvc.perform(get(CHANGES).with(TestUsers.as(visitor))).andExpect(status().isForbidden());
        mvc.perform(post(CHANGES + "/1/accept").with(TestUsers.as(visitor)).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(IMPORT).with(TestUsers.as(admin)).contentType(MediaType.APPLICATION_OCTET_STREAM).content(file))
                .andExpect(status().isForbidden());
        mvc.perform(post(CHANGES + "/1/ignore").with(TestUsers.as(admin))).andExpect(status().isForbidden());
        assertThat(companies.count()).isZero();
        assertThat(history.count()).isZero();
    }
}
