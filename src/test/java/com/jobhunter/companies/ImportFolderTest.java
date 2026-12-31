package com.jobhunter.companies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.companies.CompanyWorkbookFile.Link;
import com.jobhunter.contacts.Contact;
import com.jobhunter.contacts.ContactRepository;
import com.jobhunter.contacts.ContactVisibility;
import com.jobhunter.contacts.TestUsers;
import com.jobhunter.model.Company;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.AppUserService;

/**
 * The import folder: .xlsx and .csv files put there are imported once (with the HR contacts waiting for the admin),
 * renamed .imported-date, or .failed-date with the reason in the history. The whole app on its own in-memory database,
 * with its own folder under target/; the files are made in the test, and nothing goes online.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:company-coverage-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",
        "jobhunter.research.file=target/company-coverage-test/no-workbook.xlsx",
        "jobhunter.imports.folder=target/company-coverage-test/imports",
        "logging.file.name="
})
class ImportFolderTest {

    private static final String TODAY = "2026-12-28";

    @Autowired ImportFolder folder;
    @Autowired CompanyRepository companies;
    @Autowired ContactRepository contacts;
    @Autowired CompanyImportRecordRepository history;
    @Autowired AppUserService users;
    @Autowired AppUserRepository userRepo;
    @Autowired WebApplicationContext context;
    private MockMvc mvc;
    private AppUser admin;
    private Path dir;

    @BeforeEach
    void emptyFolderAndDatabase() throws IOException {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        admin = TestUsers.admin(users);
        dir = Path.of(folder.view().folder());
        Files.createDirectories(dir);
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.toList()) Files.delete(file);
        }
        contacts.deleteAll();
        companies.deleteAll();
        history.deleteAll();
        folder.setClock(Clock.fixed(Instant.parse("2026-12-28T06:00:00Z"), ZoneId.of("Asia/Kolkata")));
    }

    /** Two companies and the HR team inbox of one, as the research tool writes them. */
    private static byte[] workbook() {
        return new CompanyWorkbookFile()
                .sheet("Companies", CompanyWorkbookFile.companiesHeader(), List.of(
                        Arrays.asList("Folderline Systems", new Link("Company page", "https://www.linkedin.com/company/folderline"),
                                new Link("Careers", "https://www.folderline-systems.com/careers"), "Software Development",
                                null, null, null, "Directory", 1),
                        Arrays.asList("Startfile Labs", null, new Link("Careers", "https://jobs.lever.co/startfile"), "Fintech",
                                null, null, null, "Directory", 2)))
                .sheet("HR contacts", CompanyWorkbookFile.contactsHeader(), List.of(
                        Arrays.asList("Folderline Systems", new Link("hr@folderline.example.com", "mailto:hr@folderline.example.com"),
                                new Link("Employer site", "https://www.folderline-systems.com/contact"), null, null, null, null, null,
                                null, null, null, 1)))
                .build();
    }

    /** A CSV file with one known company (from the workbook) and one new one. */
    private static byte[] csv() {
        return ("Company,Hiring page,Industry\n"
                + "Startfile Labs,https://jobs.lever.co/startfile,Fintech\n"
                + "Csvworks,https://csvworks.io/jobs,IT Services\n").getBytes(StandardCharsets.UTF_8);
    }

    private Path write(String name, byte[] bytes) throws IOException {
        return Files.write(dir.resolve(name), bytes);
    }

    @Test
    void anXlsxAndACsvFileInTheFolderAreImportedOnceAndRenamed() throws Exception {
        // Arrange
        write("India-Tech-Hiring.xlsx", workbook());
        write("more-companies.csv", csv());

        // Act
        List<ImportFolder.FileResult> results = folder.importWaitingFiles();

        // Assert: both imported, by name, and renamed
        assertThat(results).extracting(ImportFolder.FileResult::file).containsExactly("India-Tech-Hiring.xlsx", "more-companies.csv");
        assertThat(results).allSatisfy(r -> assertThat(r.imported()).isTrue());
        assertThat(results).extracting(ImportFolder.FileResult::renamedTo).containsExactly(
                "India-Tech-Hiring.xlsx.imported-" + TODAY, "more-companies.csv.imported-" + TODAY);
        assertThat(dir.resolve("India-Tech-Hiring.xlsx")).doesNotExist();
        assertThat(dir.resolve("India-Tech-Hiring.xlsx.imported-" + TODAY)).exists();
        assertThat(dir.resolve("more-companies.csv.imported-" + TODAY)).exists();
        assertThat(results.get(0).companiesAdded()).isEqualTo(2);
        assertThat(results.get(1).companiesAdded()).as("Startfile Labs is known by then").isEqualTo(1);

        // Assert: the companies, never doubled, and the HR inbox waiting for the admin
        assertThat(companies.findAll()).extracting(Company::getName)
                .containsExactlyInAnyOrder("Folderline Systems", "Startfile Labs", "Csvworks");
        assertThat(companies.findByName("Startfile Labs").orElseThrow().getAtsType()).isEqualTo("lever");
        List<Contact> imported = contacts.findAll();
        assertThat(imported).extracting(Contact::getEmail).containsExactly("hr@folderline.example.com");
        assertThat(imported.get(0).getVisibility()).isEqualTo(ContactVisibility.SUGGESTED);
        assertThat(imported.get(0).getOwnerUserId()).isEqualTo(admin.getId());

        // Assert: the history names the start-up import
        assertThat(history.findAllByOrderByIdDesc()).extracting(CompanyImportRecord::getFileName)
                .containsExactly("more-companies.csv", "India-Tech-Hiring.xlsx");
        assertThat(history.findAll()).allSatisfy(r -> {
            assertThat(r.getAdminName()).isEqualTo(ImportFolder.ADMIN_NAME);
            assertThat(r.getAdminUserId()).isEqualTo(admin.getId());
            assertThat(r.getFailure()).isNull();
        });

        // Act + Assert: the next start finds nothing to import
        assertThat(folder.importWaitingFiles()).isEmpty();
        assertThat(companies.count()).isEqualTo(3);
        assertThat(history.count()).isEqualTo(2);
    }

    @Test
    void aFileThatCannotBeImportedIsRenamedFailedWithTheReasonInTheHistory() throws Exception {
        // Arrange: a broken workbook, an empty CSV, and files that are no companies file at all
        write("broken.xlsx", "this is not a workbook".getBytes(StandardCharsets.UTF_8));
        write("empty.csv", new byte[0]);
        write("notes.txt", "just notes".getBytes(StandardCharsets.UTF_8));
        write("~$India-Tech-Hiring.xlsx", new byte[] {1, 2, 3});      // Excel's lock file of an open workbook

        // Act
        List<ImportFolder.FileResult> results = folder.importWaitingFiles();

        // Assert
        assertThat(results).extracting(ImportFolder.FileResult::file).containsExactly("broken.xlsx", "empty.csv");
        assertThat(results).allSatisfy(r -> {
            assertThat(r.imported()).isFalse();
            assertThat(r.problem()).isNotBlank();
        });
        assertThat(results.get(1).problem()).isEqualTo("The file is empty");
        assertThat(dir.resolve("broken.xlsx.failed-" + TODAY)).exists();
        assertThat(dir.resolve("empty.csv.failed-" + TODAY)).exists();
        assertThat(dir.resolve("notes.txt")).as("left alone").exists();
        assertThat(dir.resolve("~$India-Tech-Hiring.xlsx")).as("left alone").exists();
        assertThat(companies.count()).isZero();
        List<CompanyImportRecord> noted = history.findAllByOrderByIdDesc();
        assertThat(noted).extracting(CompanyImportRecord::getFailure)
                .containsExactly("The file is empty", results.get(0).problem());
        mvc.perform(get("/api/admin/companies/imports").with(TestUsers.as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].fileName").value("empty.csv"))
                .andExpect(jsonPath("$[0].adminName").value(ImportFolder.ADMIN_NAME))
                .andExpect(jsonPath("$[0].failure").value("The file is empty"))
                .andExpect(jsonPath("$[1].failure").value(results.get(0).problem()));
        assertThat(folder.importWaitingFiles()).as("never tried again").isEmpty();
    }

    @Test
    void theSameFileNameImportedTwiceOnOneDayGetsANumber() throws Exception {
        write("companies.csv", csv());
        folder.importWaitingFiles();
        write("companies.csv", csv());

        List<ImportFolder.FileResult> again = folder.importWaitingFiles();

        assertThat(again).extracting(ImportFolder.FileResult::renamedTo).containsExactly("companies.csv.imported-" + TODAY + "-2");
        assertThat(again.get(0).companiesAdded()).as("importing the same file again adds nothing").isZero();
        assertThat(companies.count()).isEqualTo(2);
    }

    @Test
    void theAdminSeesTheFolderAndTheFilesWaitingForTheNextStartAVisitorDoesNot() throws Exception {
        write("waiting.csv", csv());
        AppUser visitor = TestUsers.visitor(users, userRepo, "folder-visitor");

        mvc.perform(get("/api/admin/companies/import-folder").with(TestUsers.as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.on").value(true))
                .andExpect(jsonPath("$.folder").value(dir.toString()))
                .andExpect(jsonPath("$.waiting[0]").value("waiting.csv"));
        mvc.perform(get("/api/admin/companies/import-folder").with(TestUsers.as(visitor))).andExpect(status().isForbidden());
        assertThat(dir.resolve("waiting.csv")).as("looking imports nothing").exists();
    }

    @Test
    void onlyXlsxAndCsvFilesCountAndExcelsLockFilesDoNot() {
        assertThat(ImportFolder.isCompaniesFile("India-Tech-Hiring.xlsx")).isTrue();
        assertThat(ImportFolder.isCompaniesFile("list.CSV")).isTrue();
        assertThat(ImportFolder.isCompaniesFile("~$India-Tech-Hiring.xlsx")).isFalse();
        assertThat(ImportFolder.isCompaniesFile("India-Tech-Hiring.xlsx.imported-2026-12-28")).isFalse();
        assertThat(ImportFolder.isCompaniesFile("old.xls")).isFalse();
    }
}
