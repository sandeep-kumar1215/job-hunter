package com.jobhunter.companies;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.jobhunter.model.Company;

/** Which known company a workbook row is about: name, LinkedIn page, similar name, careers website. */
class CompanyMatcherTest {

    private static Company known(String name, String careersUrl, String linkedinUrl) {
        Company c = new Company();
        c.setName(name);
        c.setCareersUrl(careersUrl);
        c.setLinkedinUrl(linkedinUrl);
        return c;
    }

    private static CompanyWorkbook.CompanyRow row(String name, String careersUrl, String linkedinUrl) {
        return new CompanyWorkbook.CompanyRow(7, name, careersUrl, linkedinUrl, null, null);
    }

    private static Optional<CompanyMatcher.Match> find(List<Company> known, CompanyWorkbook.CompanyRow row) {
        return new CompanyMatcher(known, List.of(row)).find(row);
    }

    @Test
    void theSameNameMatchesWhateverItsCase() {
        Company ixigo = known("Ixigo", null, null);

        Optional<CompanyMatcher.Match> match = find(List.of(ixigo), row("ixigo", null, null));

        assertThat(match).contains(new CompanyMatcher.Match(ixigo, CompanyMatcher.How.NAME));
    }

    @Test
    void aNameWithPvtLtdOrTechnologiesMatchesTheShortName() {
        Company linearloop = known("Linearloop", null, null);

        Optional<CompanyMatcher.Match> match = find(List.of(linearloop), row("Linearloop Technologies Pvt Ltd", null, null));

        assertThat(match).contains(new CompanyMatcher.Match(linearloop, CompanyMatcher.How.SIMILAR_NAME));
    }

    @Test
    void theSameLinkedinPageMatchesWhenTheNamesDiffer() {
        Company tcs = known("Tata Consultancy Services", null, "https://www.linkedin.com/company/tata-consultancy-services/");

        Optional<CompanyMatcher.Match> match = find(List.of(tcs),
                row("TCS", null, "https://www.linkedin.com/company/tata-consultancy-services/"));

        assertThat(match).contains(new CompanyMatcher.Match(tcs, CompanyMatcher.How.LINKEDIN_PAGE));
    }

    @Test
    void theSameCareersWebsiteMatchesWhenTheNamesDiffer() {
        Company tcs = known("Tata Consultancy Services", "https://www.tcs.com/careers", null);

        Optional<CompanyMatcher.Match> match = find(List.of(tcs), row("TCS", "https://careers.tcs.com/jobs", null));

        assertThat(match).contains(new CompanyMatcher.Match(tcs, CompanyMatcher.How.CAREERS_WEBSITE));
    }

    @Test
    void aJobPlatformSaysNothingAboutWhoACompanyIs() {
        Company acme = known("Acme Robotics", "https://acme.freshteam.com/jobs", null);
        Company beta = known("Beta Foods", "https://beta.jobsoid.com/", null);

        assertThat(find(List.of(acme), row("Zeta Labs", "https://zeta.freshteam.com/jobs", null))).isEmpty();
        assertThat(find(List.of(beta), row("Gamma Soft", "https://gamma.jobsoid.com/", null))).isEmpty();
    }

    @Test
    void aWebsiteThatTwoRowsOfTheFileUseMatchesNeither() {
        Company group = known("Group Holdings", "https://www.group.example.com/careers", null);
        CompanyWorkbook.CompanyRow first = row("Group Retail", "https://group.example.com/retail-careers", null);
        CompanyWorkbook.CompanyRow second = row("Group Energy", "https://group.example.com/energy-careers", null);

        CompanyMatcher matcher = new CompanyMatcher(List.of(group), List.of(first, second));

        assertThat(matcher.find(first)).isEmpty();
        assertThat(matcher.find(second)).isEmpty();
    }

    @Test
    void aCompanyAnEarlierRowTookIsOnlyMatchedAgainByItsVeryName() {
        Company acme = known("Acme", null, null);
        CompanyWorkbook.CompanyRow similar = row("Acme Pvt Ltd", null, null);
        CompanyWorkbook.CompanyRow alsoSimilar = row("Acme Technologies", null, null);
        CompanyWorkbook.CompanyRow sameName = row("ACME", null, null);
        CompanyMatcher matcher = new CompanyMatcher(List.of(acme), List.of(similar, alsoSimilar, sameName));

        Optional<CompanyMatcher.Match> first = matcher.find(similar);
        matcher.take(acme);

        assertThat(first).contains(new CompanyMatcher.Match(acme, CompanyMatcher.How.SIMILAR_NAME));
        assertThat(matcher.find(alsoSimilar)).as("two companies of one file never become one").isEmpty();
        assertThat(matcher.find(sameName)).contains(new CompanyMatcher.Match(acme, CompanyMatcher.How.NAME));
    }

    @Test
    void twoKnownCompaniesWithTheSameShortNameAreNotGuessedBetween() {
        Company one = known("Acme Solutions", null, null);
        Company two = known("Acme Systems", null, null);

        assertThat(find(List.of(one, two), row("Acme Pvt Ltd", null, null))).isEmpty();
    }

    @Test
    void theWebsiteOfACareersPageKeepsTheCountryLevel() {
        assertThat(CompanyMatcher.website("https://careers.acme.co.in/jobs")).isEqualTo("acme.co.in");
        assertThat(CompanyMatcher.website("https://www.sbi.bank.in/careers")).isEqualTo("sbi.bank.in");
        assertThat(CompanyMatcher.website("https://jobs.example.com/open")).isEqualTo("example.com");
        assertThat(CompanyMatcher.website("https://jobs.lever.co/acme")).as("a job board AtsDetector knows").isNull();
        assertThat(CompanyMatcher.website(null)).isNull();
    }
}
