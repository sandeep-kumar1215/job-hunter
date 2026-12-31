package com.jobhunter.companies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jobhunter.companies.CompanyWorkbookFile.Link;
import com.jobhunter.research.XlsxReader;

/**
 * The flexible companies file: other headers for the same columns, tables recognised by their headers, one sheet with
 * everything, CSV files, clear messages for a file that does not fit, and the template.
 */
class CompanyFileFormatsTest {

    private static byte[] csv(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void otherHeadersForTheSameColumnsAreFoundInAnyCase() {
        // Arrange: a sheet with another name and other headers
        byte[] file = new CompanyWorkbookFile().sheet("Blockchain developers",
                List.of("Employer", "careers URL", "LINKEDIN PAGE", "Sector"), List.of(
                        List.of("Chainly", "https://chainly.example.com/jobs", "https://www.linkedin.com/company/chainly", "Web3"))).build();

        // Act
        CompanyWorkbook.Rows rows = CompanyWorkbook.read(file);

        // Assert
        assertThat(rows.companies()).containsExactly(new CompanyWorkbook.CompanyRow(7, "Chainly",
                "https://chainly.example.com/jobs", "https://www.linkedin.com/company/chainly/", "Web3", null));
        assertThat(rows.tables()).containsExactly("Sheet \"Blockchain developers\": 1 company");
    }

    @Test
    void eachSheetIsRecognisedByItsHeadersAndOtherSheetsAreListedAsLeftOut() {
        byte[] file = new CompanyWorkbookFile()
                .sheet("Read me", List.of("How to fill this file"), List.of(List.of("One company per row")))
                .sheet("People", List.of("Organisation", "HR e-mail", "Recruiter", "Recruiter LinkedIn"), List.of(
                        List.of("Chainly", "talent@chainly.example.com", "Meera Iyer", new Link("Profile", "https://www.linkedin.com/in/meera-iyer"))))
                .sheet("List", List.of("Company name", "Jobs page"), List.of(List.of("Chainly", "https://chainly.example.com/jobs")))
                .build();

        CompanyWorkbook.Rows rows = CompanyWorkbook.read(file);

        assertThat(rows.companies()).extracting(CompanyWorkbook.CompanyRow::careersUrl).containsExactly("https://chainly.example.com/jobs");
        assertThat(rows.contacts()).containsExactly(new CompanyWorkbook.ContactRow(7, "Chainly", "talent@chainly.example.com",
                null, null, "Meera Iyer", "https://www.linkedin.com/in/meera-iyer"));
        assertThat(rows.leftOut()).singleElement().asString().startsWith("Sheet \"Read me\": no \"Company\" column");
    }

    @Test
    void oneSheetWithCompanyAndHrColumnsGivesTheCompaniesAndTheirContacts() {
        byte[] file = new CompanyWorkbookFile().sheet("Sheet1",
                List.of("Company", "Careers page", "HR email", "HR name", "Profile"), List.of(
                        List.of("Chainly", "https://chainly.example.com/jobs", "hr@chainly.example.com", "Meera Iyer",
                                "https://www.linkedin.com/in/meera-iyer"))).build();

        CompanyWorkbook.Rows rows = CompanyWorkbook.read(file);

        assertThat(rows.companies()).extracting(CompanyWorkbook.CompanyRow::name).containsExactly("Chainly");
        assertThat(rows.contacts()).extracting(CompanyWorkbook.ContactRow::inbox).containsExactly("hr@chainly.example.com");
        assertThat(rows.rowsWithoutName()).isZero();
    }

    @Test
    void theClassicHrSheetNextToACompaniesSheetGivesOnlyContacts() {
        byte[] file = new CompanyWorkbookFile()
                .sheet("HR contacts", CompanyWorkbookFile.contactsHeader(), List.of(java.util.Arrays.asList("Only In Hr Sheet",
                        "hr@only.example.com", null, null, null, null, new Link("Careers", "https://only.example.com/careers"),
                        null, null, null, null, 1)))
                .sheet("Companies", CompanyWorkbookFile.companiesHeader(), List.of(java.util.Arrays.asList("Acme", null, null,
                        null, null, null, null, "Directory", 1)))
                .build();

        CompanyWorkbook.Rows rows = CompanyWorkbook.read(file);

        assertThat(rows.companies()).extracting(CompanyWorkbook.CompanyRow::name).containsExactly("Acme");
        assertThat(rows.contacts()).extracting(CompanyWorkbook.ContactRow::company).containsExactly("Only In Hr Sheet");
    }

    @Test
    void aCsvFileIsReadWithQuotesCommasAndExcelsMark() {
        byte[] file = csv("\uFEFFCompany,Careers,Industry\r\n"
                + "\"Acme, Inc.\",https://acme.example.com/careers,\"Software \"\"and\"\" services\"\r\n"
                + "Beta Labs,https://www.google.com/search?q=beta+careers,\r\n"
                + ",https://orphan.example.com/jobs,\r\n");

        CompanyWorkbook.Rows rows = CompanyWorkbook.read(file);

        assertThat(rows.companies()).containsExactly(
                new CompanyWorkbook.CompanyRow(2, "Acme, Inc.", "https://acme.example.com/careers", null, "Software \"and\" services", null),
                new CompanyWorkbook.CompanyRow(3, "Beta Labs", null, null, null, null));
        assertThat(rows.rowsWithoutName()).isEqualTo(1);
        assertThat(rows.tables()).containsExactly("The CSV file: 2 companies");
    }

    @Test
    void aSemicolonCsvInWindowsEncodingWithHrColumnsGivesContacts() {
        byte[] file = "Company;Recruiter email;Contact name;HR LinkedIn\nSociété Générale;rh@sg.example.com;Zoé Martin;https://www.linkedin.com/in/zoe-martin\n"
                .getBytes(Charset.forName("windows-1252"));

        CompanyWorkbook.ContactRow row = CompanyWorkbook.read(file).contacts().get(0);

        assertThat(row.company()).isEqualTo("Société Générale");
        assertThat(row.inbox()).isEqualTo("rh@sg.example.com");
        assertThat(row.personName()).isEqualTo("Zoé Martin");
    }

    @Test
    void aCsvWithoutACompanyColumnSaysWhatItFoundAndWhatItNeeds() {
        assertThatThrownBy(() -> CompanyWorkbook.read(csv("Name,Website\nAcme,https://acme.example.com\n")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("The CSV file: no \"Company\" column (also accepted: Company name, Employer")
                .hasMessageContaining("Its header row seems to be: Name, Website");
        assertThatThrownBy(() -> CompanyWorkbook.read(csv("Company,Notes\nAcme,call later\n")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no other column Job Hunter knows");
        assertThatThrownBy(() -> CompanyWorkbook.read(csv("Company,Careers\n")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no rows");
    }

    @Test
    void anOldExcelFileIsRefusedWithWhatToDo() {
        byte[] xls = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, 0x00, 0x00};

        assertThatThrownBy(() -> CompanyWorkbook.read(xls)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(".xls").hasMessageContaining("Save As");
    }

    @Test
    void theTemplateHasTheHeadersTheImportReadsAndItsExampleRowIsNeverImported() {
        // The workbook: both sheets with their headers and the example row
        XlsxReader.Workbook workbook = XlsxReader.read(CompanyTemplate.workbook());
        XlsxReader.Sheet companies = workbook.sheet("Companies").orElseThrow();
        assertThat(companies.row(0).values()).extracting(XlsxReader.Cell::text)
                .containsExactly("Company", "Hiring page", "Company LinkedIn", "Industry", "List source");
        assertThat(companies.text(1, 0)).isEqualTo(CompanyTemplate.EXAMPLE_COMPANY);
        assertThat(workbook.sheet("HR contacts").orElseThrow().row(0).values()).extracting(XlsxReader.Cell::text)
                .containsExactly("Company", "Recruiting inbox", "Email source", "HR lead", "HR LinkedIn");

        // A CSV template filled in below the example row imports the new row only
        String filled = new String(CompanyTemplate.companiesCsv(), StandardCharsets.UTF_8) + "Acme,https://acme.example.com/careers,,,\r\n";
        assertThat(CompanyWorkbook.read(csv(filled)).companies()).extracting(CompanyWorkbook.CompanyRow::name).containsExactly("Acme");
        String contacts = new String(CompanyTemplate.contactsCsv(), StandardCharsets.UTF_8) + "Acme,hr@acme.example.com,,,\r\n";
        assertThat(CompanyWorkbook.read(csv(contacts)).contacts()).extracting(CompanyWorkbook.ContactRow::inbox)
                .containsExactly("hr@acme.example.com");
    }
}
