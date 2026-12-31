package com.jobhunter.source.ats;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.jobhunter.web.ExportControllerAccess;

class AtsDetectorTest {

    @Test
    void workday() {
        AtsDetector.Detected d = AtsDetector.detect("https://visa.wd5.myworkdayjobs.com/en-US/Visa/job/Bangalore/Java_R1").orElseThrow();
        assertThat(d.type()).isEqualTo("workday");
        assertThat(d.params()).containsEntry("tenant", "visa").containsEntry("dc", "wd5").containsEntry("site", "Visa");
    }

    @Test
    void greenhouseLeverAshbyOracle() {
        assertThat(AtsDetector.detect("https://boards.greenhouse.io/embed/job_board?for=towerresearchcapital").orElseThrow().params())
                .containsEntry("token", "towerresearchcapital");
        assertThat(AtsDetector.detect("https://jobs.lever.co/meesho").orElseThrow().type()).isEqualTo("lever");
        assertThat(AtsDetector.detect("https://jobs.ashbyhq.com/snowflake").orElseThrow().type()).isEqualTo("ashby");
        AtsDetector.Detected o = AtsDetector.detect(
                "https://eofe.fa.us2.oraclecloud.com/hcmUI/CandidateExperience/en/sites/BNY-Careers/requisitions").orElseThrow();
        assertThat(o.params()).containsEntry("host", "eofe.fa.us2.oraclecloud.com").containsEntry("site", "BNY-Careers");
    }

    @Test
    void nothingFoundOnAPlainPage() {
        assertThat(AtsDetector.detect("<html><body>Welcome to our careers page</body></html>")).isEmpty();
    }

    @Test
    void csvCellsCannotRunFormulas() {
        assertThat(ExportControllerAccess.cell("=HYPERLINK(\"http://evil\")")).startsWith("\"'=");
        assertThat(ExportControllerAccess.cell("Java \"Spring\" Developer")).isEqualTo("\"Java \"\"Spring\"\" Developer\"");
    }
}
