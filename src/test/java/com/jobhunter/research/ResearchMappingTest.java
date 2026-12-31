package com.jobhunter.research;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.jobhunter.util.Json;

/** Column mapping, status merging and the pay shown on job cards, without a database. */
class ResearchMappingTest {

    @Test
    void mapsTheWorkbookColumns() throws Exception {
        XlsxReader.Workbook wb;
        try (InputStream in = getClass().getResourceAsStream("/research/exceljs-sample.xlsx")) {
            wb = XlsxReader.read(in.readAllBytes());
        }
        XlsxReader.Sheet sheet = ResearchService.listSheet(wb, ResearchList.SALESFORCE).orElseThrow();
        assertThat(ResearchService.listSheet(wb, ResearchList.SDE)).isEmpty();     // a read-me is not a list
        ResearchService.Parsed p = ResearchService.parse(sheet, ResearchList.SALESFORCE);
        assertThat(p.rows()).hasSize(2);
        ResearchRow a = p.rows().get(0);
        assertThat(a.getList()).isEqualTo(ResearchList.SALESFORCE);
        assertThat(a.getRank()).isEqualTo(1);
        assertThat(a.getCompany()).isEqualTo("Atlassian");
        assertThat(a.getCompanyKey()).isEqualTo("atlassian");
        assertThat(a.getCareersUrl()).isEqualTo("https://www.atlassian.com/company/careers");
        assertThat(a.getPayMin()).isEqualTo(24.0);
        assertThat(a.getPayMax()).isEqualTo(40.0);
        assertThat(a.getPayMid()).isEqualTo(32.0);
        assertThat(a.getCategory()).isEqualTo("Big tech / product (MNC)");
        assertThat(a.getSheetStatus()).isEqualTo("Not checked");
        var details = Json.parse(a.getDetails());
        assertThat(Json.str(details, "basis")).isEqualTo("Estimate from company tier");
        assertThat(Json.str(details, "skills")).isEqualTo("Apex, LWC, SOQL");
        assertThat(Json.str(details, "title")).isEqualTo("Software Engineer – Salesforce");
        assertThat(Json.str(details, "hubs")).isEqualTo("Bengaluru");
        assertThat(Json.str(details, "linkCheck")).isEqualTo("Opened OK");
        assertThat(Json.str(details, "notes")).contains("https://jobs.example.com/123");
        assertThat(Json.str(Json.parse(a.getLinks()), "linkedin")).startsWith("https://www.linkedin.com/jobs/search/");
        ResearchRow b = p.rows().get(1);
        assertThat(b.getPayMin()).isEqualTo(14.5);
        assertThat(b.getPayMid()).isEqualTo(18.25);
        assertThat(b.getSheetStatus()).isEqualTo("Applied");
        assertThat(Json.str(Json.parse(b.getDetails()), "skills")).isEqualTo("Apex, LWC, Java");
        assertThat(p.columns()).contains(Map.of("key", "linkCheck", "header", "Careers link check (2026-12-21)"),
                Map.of("key", "payMin", "header", "Est. CTC min (₹ LPA)"));
    }

    @Test
    void headersGetStableKeys() {
        assertThat(ResearchService.columnKey("Est. CTC max (₹ LPA)")).isEqualTo("payMax");
        assertThat(ResearchService.columnKey("Mid (₹ LPA)")).isEqualTo("payMid");
        assertThat(ResearchService.columnKey("Java / Spring fit")).isEqualTo("javaFit");
        assertThat(ResearchService.columnKey("Level at 2–3 yrs")).isEqualTo("level");
        assertThat(ResearchService.columnKey("Tech stack")).isEqualTo("skills");
        assertThat(ResearchService.columnKey("Key skills asked")).isEqualTo("skills");
        assertThat(ResearchService.columnKey("Hiring SDEs in India")).isEqualTo("hiring");
        assertThat(ResearchService.columnKey("LinkedIn: SDE jobs in India")).isEqualTo("linkedin");
        assertThat(ResearchService.columnKey("Careers link check (2027-03-01)")).isEqualTo("linkCheck");
        assertThat(ResearchService.columnKey("Salary source")).isEqualTo("salarySource");
        assertThat(ResearchService.columnKey("Notes / link")).isEqualTo("notes");
        assertThat(ResearchService.columnKey("Referral contact")).isEqualTo("Referral contact");
    }

    @Test
    void onlyARealEditInExcelCountsAsNewerThanTheApp() {
        assertThat(ResearchService.editedInExcel("Not checked", "Interviewing")).isTrue();
        assertThat(ResearchService.editedInExcel(null, "Applied")).isTrue();
        assertThat(ResearchService.editedInExcel("Interviewing", "interviewing")).isFalse();   // the same old value
        assertThat(ResearchService.editedInExcel("Applied", "Not checked")).isFalse();         // "Not checked" never wins
        assertThat(ResearchService.editedInExcel("Applied", "")).isFalse();
    }

    @Test
    void eachUserSeesHisOwnStatusAndOnlyTheAdminSeesTheWorkbooksValue() {
        ResearchRow r = new ResearchRow();
        r.setSheetStatus("Applied");
        ResearchStatus own = new ResearchStatus(7L, 1L, "Interviewing", Instant.now());

        assertThat(ResearchService.statusFor(r, own, true)).isEqualTo("Interviewing");
        assertThat(ResearchService.statusFor(r, own, false)).isEqualTo("Interviewing");
        assertThat(ResearchService.statusFor(r, null, true)).isEqualTo("Applied");          // the admin's workbook
        assertThat(ResearchService.statusFor(r, null, false)).isEqualTo("Not checked");     // a visitor
        r.setSheetStatus(null);
        assertThat(ResearchService.statusFor(r, null, true)).isEqualTo("Not checked");
    }

    @Test
    void salesforceJobsShowTheSalesforcePay() {
        ResearchService.Hit sf = new ResearchService.Hit(1L, ResearchList.SALESFORCE, 12, "Acme", 14.0, 22.0);
        ResearchService.Hit sde = new ResearchService.Hit(2L, ResearchList.SDE, 40, "Acme", 18.0, 30.5);
        String sdePay = "₹18–30.5 L (SDE, 2–3 yrs, est.)";

        assertThat(ResearchService.looksSalesforce("Salesforce Developer", null)).isTrue();
        assertThat(ResearchService.looksSalesforce("Software Engineer", "java, lwc")).isTrue();
        assertThat(ResearchService.looksSalesforce("SFDC Lightning consultant", "")).isTrue();
        assertThat(ResearchService.looksSalesforce("Java Developer", "java, spring boot")).isFalse();
        assertThat(ResearchService.looksSalesforce("Apexon QA engineer", null)).isFalse();      // whole words only

        ResearchService.JobFacts f = ResearchService.choose(true, sf, sde, sdePay);
        assertThat(f.pay()).isEqualTo("₹14–22 L (Salesforce, est.)");
        assertThat(f.rank()).isEqualTo("Salesforce #12 · SDE #40");

        f = ResearchService.choose(false, sf, sde, sdePay);
        assertThat(f.pay()).isEqualTo(sdePay);
        assertThat(f.rank()).isEqualTo("SDE #40 · Salesforce #12");

        // no Salesforce row (or one without pay): the SDE pay stays
        assertThat(ResearchService.choose(true, null, sde, sdePay).pay()).isEqualTo(sdePay);
        assertThat(ResearchService.choose(true, new ResearchService.Hit(1L, ResearchList.SALESFORCE, 3, "Acme", null, null), null, sdePay).pay())
                .isEqualTo(sdePay);
        // no SDE pay from the company table: the SDE research row fills in
        assertThat(ResearchService.choose(false, null, sde, null).pay()).isEqualTo(sdePay);
        assertThat(ResearchService.choose(false, null, null, null)).isEqualTo(new ResearchService.JobFacts(null, null));
    }

    // ------------------------------------------------------------------ bounded work for odd workbooks

    @Test
    void oneLongTextInManyCellsStaysSmall() {
        // One shared text of 100,000 quotes and backslashes in every cell: each row's other columns used to become
        // 152,000 characters of JSON (too long for the column: the whole import failed) and the read-me 8 billion
        String big = "\"\\".repeat(50_000);
        List<Object> head = new ArrayList<>(ResearchImportTest.SF_HEAD);
        for (int i = 1; i <= 25; i++) head.add("Extra " + i);
        List<List<Object>> list = new ArrayList<>();
        list.add(head);
        List<List<Object>> readme = new ArrayList<>();
        for (int r = 0; r < 300; r++) {
            List<Object> row = new ArrayList<>(Collections.nCopies(head.size(), big));
            row.set(1, "Company " + r);
            list.add(row);
        }
        for (int r = 0; r < 2000; r++) readme.add(Collections.<Object>nCopies(40, big));
        byte[] file = new TestXlsx().sheet("Salesforce companies", list).sheet("Read me (Salesforce)", readme).build();

        ResearchService.Parsed p = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
            XlsxReader.Workbook wb = XlsxReader.read(file);
            ResearchService.Parsed parsed = ResearchService.parse(ResearchService.listSheet(wb, ResearchList.SALESFORCE).orElseThrow(),
                    ResearchList.SALESFORCE);
            assertThat(ResearchService.readmeText(wb.sheet("Read me (Salesforce)").orElseThrow())).hasSizeLessThanOrEqualTo(190_000);
            return parsed;
        });
        assertThat(p.rows()).hasSize(300);
        for (ResearchRow r : p.rows()) {
            assertThat(r.getDetails()).hasSizeLessThanOrEqualTo(ResearchService.MAX_DETAILS_JSON);
            assertThat(Json.parse(r.getDetails()).isObject()).isTrue();
            assertThat(r.getPayMin()).isNull();
            assertThat(r.getCareersUrl()).isNull();
        }
    }

    @Test
    void jsonWithinLeavesOutTheColumnsThatDoNotFit() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("a", "short");
        m.put("b", "\"".repeat(2000));                       // 4,000+ characters once escaped
        m.put("c", "also short");
        assertThat(ResearchService.jsonWithin(m, 100)).isEqualTo("{\"a\":\"short\",\"c\":\"also short\"}");
        assertThat(ResearchService.jsonWithin(m, 10_000)).hasSizeGreaterThan(4000);
        assertThat(ResearchService.jsonWithin(Map.of("x", "y".repeat(50)), 10)).isNull();
        assertThat(ResearchService.jsonWithin(Map.of(), 10)).isNull();
    }

    @Test
    void ranksAndPayFromTextNumbersAndNonsense() {
        List<List<Object>> rows = new ArrayList<>();
        rows.add(List.of("Rank", "Company", "Est. CTC min (₹ LPA)", "Est. CTC max (₹ LPA)", "Mid (₹ LPA)"));
        rows.add(Arrays.asList(1, "A", "₹24", "24.5 L", null));
        rows.add(Arrays.asList("#7", "B", "", "n/a", "about 30"));
        rows.add(Arrays.asList(1e300, "C", 12, 18.5, "1" + "0".repeat(400)));
        rows.add(Arrays.asList(null, "   ", 5, 6, 7));                              // no company: not a row
        rows.add(Arrays.asList(null, "D", null, null, null));
        XlsxReader.Workbook wb = XlsxReader.read(new TestXlsx().sheet("Salesforce companies", rows).build());
        List<ResearchRow> p = ResearchService.parse(wb.sheets().get(0), ResearchList.SALESFORCE).rows();
        assertThat(p).extracting(ResearchRow::getCompany).containsExactly("A", "B", "C", "D");
        assertThat(p).extracting(ResearchRow::getRank).containsExactly(1, 7, 3, 4);  // nonsense ranks: the row's place
        assertThat(p.get(0).getPayMin()).isEqualTo(24.0);
        assertThat(p.get(0).getPayMax()).isEqualTo(24.5);
        assertThat(p.get(0).getPayMid()).isEqualTo(24.25);
        assertThat(p.get(1).getPayMin()).isNull();
        assertThat(p.get(1).getPayMax()).isNull();
        assertThat(p.get(1).getPayMid()).isEqualTo(30.0);
        assertThat(p.get(2).getPayMid()).isEqualTo(15.25);    // "1" and 400 zeros used to be stored as Infinity
        assertThat(p.get(3).getPayMin()).isNull();
    }

    @Test
    void aListOfMoreCompaniesThanTheCapIsRefused() {
        List<List<Object>> rows = new ArrayList<>();
        rows.add(List.of("Rank", "Company"));
        for (int i = 1; i <= ResearchService.MAX_LIST_ROWS + 1; i++) rows.add(List.of(i, "Company " + i));
        XlsxReader.Workbook wb = XlsxReader.read(new TestXlsx().sheet("SDE companies", rows).build());
        assertThatThrownBy(() -> ResearchService.parse(wb.sheets().get(0), ResearchList.SDE))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("more than " + ResearchService.MAX_LIST_ROWS);
    }

    @Test
    void companyNamesMatchLikeTheCompanyTable() {
        Map<String, String> keys = Map.of("salesforce", "SF", "goldman sachs", "GS", "ibm", "IBM", "oracle", "O", "oracle health", "OH");
        assertThat(ResearchService.match(keys, "salesforce com")).isEqualTo("SF");     // Salesforce.com
        assertThat(ResearchService.match(keys, "goldman")).isEqualTo("GS");             // shorter name, 4+ letters
        assertThat(ResearchService.match(keys, "ibm")).isEqualTo("IBM");
        assertThat(ResearchService.match(keys, "ibm consulting")).isNull();             // short keys only match exactly
        assertThat(ResearchService.match(keys, "oracle health ehr")).isEqualTo("OH");   // the longest key wins
        assertThat(ResearchService.match(keys, "salesforcex")).isNull();                // whole words only
        assertThat(ResearchService.match(keys, "")).isNull();
        assertThat(ResearchService.fmt(14.0)).isEqualTo("14");
        assertThat(ResearchService.fmt(14.5)).isEqualTo("14.5");
        assertThat(List.of(ResearchList.parse(null), ResearchList.parse("sde"))).containsExactly(ResearchList.SALESFORCE, ResearchList.SDE);
    }
}
