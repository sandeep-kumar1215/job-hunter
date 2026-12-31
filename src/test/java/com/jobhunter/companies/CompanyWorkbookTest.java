package com.jobhunter.companies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jobhunter.companies.CompanyWorkbookFile.Link;

/** Reading a companies workbook into rows: links instead of their labels, no search shortcuts, clean names. */
class CompanyWorkbookTest {

    private static final String GOOGLE_JOBS = "https://www.google.com/search?q=%22Acme%22%20India%20careers%20jobs";
    private static final String GOOGLE_LINKEDIN = "https://www.google.com/search?q=site%3Alinkedin.com/company/%20%22Acme%22";

    /** A row of the standard Companies sheet. */
    private static List<Object> company(String name, Object linkedin, Object hiringPage, String industry, Number id) {
        return Arrays.asList(name, linkedin, hiringPage, industry, new Link("Find roles", GOOGLE_JOBS),
                new Link("Find roles", GOOGLE_JOBS), new Link("Find roles", GOOGLE_JOBS), "Directory", id);
    }

    /** A row of the standard HR contacts sheet. */
    private static List<Object> contacts(String company, Object inbox, Object emailSource, String lead, Object leadLinkedin) {
        return Arrays.asList(company, inbox, emailSource, lead, leadLinkedin, null, null,
                new Link("Search email", GOOGLE_JOBS), null, null, null, 1);
    }

    private static byte[] companiesWorkbook(List<List<Object>> rows) {
        return new CompanyWorkbookFile().sheet("Companies", CompanyWorkbookFile.companiesHeader(), rows).build();
    }

    @Test
    void theCompaniesSheetGivesTheAddressesBehindTheLabels() {
        // Arrange: a title block above the table, labels that link to the real pages
        byte[] file = companiesWorkbook(List.of(company("100ms", new Link("Company page", "https://www.linkedin.com/company/100mslive"),
                new Link("Careers", "https://jobs.lever.co/100ms"), "Software Development", 1)));

        // Act
        CompanyWorkbook.Rows rows = CompanyWorkbook.read(file);

        // Assert
        assertThat(rows.companies()).containsExactly(new CompanyWorkbook.CompanyRow(7, "100ms", "https://jobs.lever.co/100ms",
                "https://www.linkedin.com/company/100mslive/", "Software Development", "Directory"));
        assertThat(rows.contacts()).isEmpty();
        assertThat(rows.rowsWithoutName()).isZero();
    }

    @Test
    void searchShortcutsAreNeverKeptAsCareersOrLinkedinPages() {
        byte[] file = companiesWorkbook(List.of(company("404Minds", new Link("Search LinkedIn", GOOGLE_LINKEDIN),
                new Link("Search jobs", GOOGLE_JOBS), null, 2)));

        CompanyWorkbook.CompanyRow row = CompanyWorkbook.read(file).companies().get(0);

        assertThat(row.careersUrl()).isNull();
        assertThat(row.linkedinUrl()).isNull();
        assertThat(row.industry()).isNull();
    }

    @Test
    void aLinkedinCompanyPageIsKeptInOneFormAndOtherLinkedinPagesAreNot() {
        byte[] file = companiesWorkbook(List.of(
                company("Acme", new Link("Company page", "https://in.linkedin.com/company/Acme-Labs?trk=x"), null, null, 1),
                company("Beta", new Link("Company page", "https://www.linkedin.com/in/some-person"), null, null, 2)));

        List<CompanyWorkbook.CompanyRow> rows = CompanyWorkbook.read(file).companies();

        assertThat(rows.get(0).linkedinUrl()).isEqualTo("https://www.linkedin.com/company/acme-labs/");
        assertThat(rows.get(1).linkedinUrl()).as("a person's profile is not a company page").isNull();
    }

    @Test
    void aCareersAddressTypedAsTextCountsAndAPlainLabelDoesNot() {
        byte[] file = companiesWorkbook(List.of(company("Typed", null, "https://typed.example.com/careers", null, 1),
                company("Label", null, "Careers", null, 2)));

        List<CompanyWorkbook.CompanyRow> rows = CompanyWorkbook.read(file).companies();

        assertThat(rows.get(0).careersUrl()).isEqualTo("https://typed.example.com/careers");
        assertThat(rows.get(1).careersUrl()).isNull();
    }

    @Test
    void eachHrRowGivesItsTeamInboxWithItsSourceAndItsPersonWithTheProfile() {
        byte[] file = new CompanyWorkbookFile().sheet("HR contacts", CompanyWorkbookFile.contactsHeader(), List.of(
                contacts("Acme Labs", new Link("hr@acme-labs.example", "mailto:hr@acme-labs.example"),
                        new Link("Employer site", "https://acme-labs.example.com/careers/jobs/1"), "Asha V",
                        new Link("View profile", "https://in.linkedin.com/in/asha-example")),
                contacts("Acme", null, null, "Priya", new Link("Search profiles", GOOGLE_JOBS)))).build();

        List<CompanyWorkbook.ContactRow> rows = CompanyWorkbook.read(file).contacts();

        assertThat(rows).containsExactly(
                new CompanyWorkbook.ContactRow(7, "Acme Labs", "hr@acme-labs.example", "Employer site",
                        "https://acme-labs.example.com/careers/jobs/1", "Asha V", "https://in.linkedin.com/in/asha-example"),
                new CompanyWorkbook.ContactRow(8, "Acme", null, null, null, "Priya", null));
    }

    @Test
    void anInboxGivenOnlyAsAMailtoLinkIsRead() {
        byte[] file = new CompanyWorkbookFile().sheet("HR contacts", CompanyWorkbookFile.contactsHeader(), List.of(
                contacts("Acme", new Link("", "mailto:careers@acme.example"), null, null, null))).build();

        assertThat(CompanyWorkbook.read(file).contacts().get(0).inbox()).isEqualTo("careers@acme.example");
    }

    @Test
    void invisibleMarksAndOddSpacesAroundNamesAreRemoved() {
        byte[] file = new CompanyWorkbookFile().sheet("HR contacts", CompanyWorkbookFile.contactsHeader(), List.of(
                contacts("  Acme\u00A0 Labs ", null, null, "\u200FAnkit Singh Aswal\u200F",
                        new Link("View profile", "https://in.linkedin.com/in/ankit")))).build();

        CompanyWorkbook.ContactRow row = CompanyWorkbook.read(file).contacts().get(0);

        assertThat(row.company()).isEqualTo("Acme Labs");
        assertThat(row.personName()).isEqualTo("Ankit Singh Aswal");
    }

    @Test
    void rowsWithoutACompanyNameAreLeftOutAndCounted() {
        List<List<Object>> rows = new ArrayList<>();
        rows.add(company("Acme", null, null, null, 1));
        rows.add(company(null, null, new Link("Careers", "https://orphan.example.com/careers"), null, 2));
        byte[] file = companiesWorkbook(rows);

        CompanyWorkbook.Rows read = CompanyWorkbook.read(file);

        assertThat(read.companies()).extracting(CompanyWorkbook.CompanyRow::name).containsExactly("Acme");
        assertThat(read.rowsWithoutName()).isEqualTo(1);
    }

    @Test
    void columnsAreFoundByTheirHeaderWhateverTheirOrder() {
        byte[] file = new CompanyWorkbookFile().sheet("Companies", List.of("Industry", "Hiring page", "Company"), List.of(
                List.of("Banking", new Link("Careers", "https://bank.example.com/jobs"), "Some Bank"))).build();

        CompanyWorkbook.CompanyRow row = CompanyWorkbook.read(file).companies().get(0);

        assertThat(row.name()).isEqualTo("Some Bank");
        assertThat(row.careersUrl()).isEqualTo("https://bank.example.com/jobs");
        assertThat(row.industry()).isEqualTo("Banking");
        assertThat(row.linkedinUrl()).isNull();
    }

    @Test
    void aWorkbookWithoutATableItKnowsIsRefusedWithAClearMessage() {
        byte[] file = new CompanyWorkbookFile().sheet("Sheet1", List.of("Company"), List.of()).build();

        assertThatThrownBy(() -> CompanyWorkbook.read(file)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Sheet \"Sheet1\": a \"Company\" column, but no other column")
                .hasMessageContaining("Hiring page").hasMessageContaining("Download the template");
    }

    @Test
    void aSheetWithoutACompanyHeaderIsRefused() {
        byte[] file = new CompanyWorkbookFile().sheet("Companies", List.of("Name", "Website"), List.of()).build();

        assertThatThrownBy(() -> CompanyWorkbook.read(file)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("\"Company\" column");
    }

    @Test
    void aFileThatIsNoWorkbookIsRefused() {
        byte[] notText = {0x50, 0x00, 0x01, 0x02, 0x03, 0x04};
        assertThatThrownBy(() -> CompanyWorkbook.read(notText))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(".xlsx");
    }
}
