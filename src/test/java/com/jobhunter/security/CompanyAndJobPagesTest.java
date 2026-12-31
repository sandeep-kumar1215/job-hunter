package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;

/**
 * What the Companies and Jobs pages send to the browser: a job seeker's Companies page is the plain directory (no
 * technical columns), the admin's keeps the technical table, and the Jobs page has the Location filter and the row
 * for the filters in use.
 */
class CompanyAndJobPagesTest extends SecurityTestSupport {

    private String html(String page, AppUser user) throws Exception {
        return mvc.perform(get(page).with(loggedInAs(user))).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
    }

    @Test
    void aJobSeekersCompaniesPageIsThePlainDirectoryWithoutTechnicalColumns() throws Exception {
        String page = html("/companies", newAccount(UserRole.VISITOR));

        assertThat(page).contains("id=\"directoryTable\"", "/js/pages/company-directory.js", "Open jobs", "companyListsMount");
        assertThat(page).doesNotContain("Job system", "SDE pay", "Java fit", "Last read", "companiesTable", "/js/pages/companies.js");
    }

    @Test
    void theAdminsCompaniesPageKeepsTheTechnicalTable() throws Exception {
        String page = html("/admin/companies", newAccount(UserRole.ADMIN));

        assertThat(page).contains("id=\"companiesTable\"", "Job system", "SDE pay (est.)", "<th>Read</th>", "/js/pages/companies.js",
                "companyListsMount");
        assertThat(page).doesNotContain("directoryTable");
    }

    @Test
    void theJobsPageOffersTheLocationFilterWithTheMainCities() throws Exception {
        String page = html("/jobs", newAccount(UserRole.VISITOR));

        assertThat(page).contains("id=\"loc\"", "<option>Bengaluru</option>", "<option>Delhi NCR</option>",
                "<option>Thiruvananthapuram</option>", "Another city", "id=\"locOther\"", "id=\"activeFilters\"");
    }
}
