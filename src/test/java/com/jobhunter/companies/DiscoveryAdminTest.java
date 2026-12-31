package com.jobhunter.companies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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

import com.jobhunter.contacts.TestUsers;
import com.jobhunter.model.Company;
import com.jobhunter.model.DiscoveryStatus;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.AppUserService;
import com.jobhunter.service.SettingsStore;
import com.jobhunter.service.SourceSwitches;

/**
 * Admin → Companies → Finding the companies' job systems, through the API: the careers pages per run (ADMIN only,
 * within its limits), "Check all now" with its progress and Stop, and the coverage line. The whole app on its own
 * in-memory database (the same one as ImportFolderTest); the only company has its job system in its address, so
 * nothing goes online.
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
class DiscoveryAdminTest {

    private static final String DISCOVERY = "/api/admin/companies/discovery";

    @Autowired WebApplicationContext context;
    @Autowired AppUserService users;
    @Autowired AppUserRepository userRepo;
    @Autowired CompanyRepository companies;
    @Autowired CompanyDiscovery discovery;
    @Autowired DiscoverySettings settings;
    @Autowired SettingsStore store;
    @Autowired SourceSwitches switches;
    private MockMvc mvc;
    private AppUser admin;

    @BeforeEach
    void cleanDatabaseAndLogIn() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        admin = TestUsers.admin(users);
        companies.deleteAll();
        store.set(DiscoverySettings.PER_RUN, null);           // back to the default
        switches.set(CompanyDiscoveryStep.NAME, true);
    }

    private ResultActions changePerRun(AppUser user, String body) throws Exception {
        return mvc.perform(put(DISCOVERY + "/settings").with(TestUsers.as(user)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private Company company(String name, String careersUrl) {
        Company c = new Company();
        c.setName(name);
        c.setCareersUrl(careersUrl);
        return companies.save(c);
    }

    @Test
    void theAdminChoosesHowManyCareersPagesEachRunChecksWithinTheLimits() throws Exception {
        // Arrange + Assert: 100 until the admin chooses
        mvc.perform(get(DISCOVERY).with(TestUsers.as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.batchSize").value(DiscoverySettings.DEFAULT_PER_RUN))
                .andExpect(jsonPath("$.minPerRun").value(DiscoverySettings.MIN_PER_RUN))
                .andExpect(jsonPath("$.maxPerRun").value(DiscoverySettings.MAX_PER_RUN));

        // Act
        changePerRun(admin, "{\"perRun\":250}").andExpect(status().isOk()).andExpect(jsonPath("$.batchSize").value(250));

        // Assert: saved, and used by the runs; numbers outside 10..500 are refused with what to do
        assertThat(settings.perRun()).isEqualTo(250);
        assertThat(discovery.perRun()).isEqualTo(250);
        changePerRun(admin, "{\"perRun\":5}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(Matchers.containsString("between 10 and 500")));
        changePerRun(admin, "{\"perRun\":501}").andExpect(status().isBadRequest());
        changePerRun(admin, "{}").andExpect(status().isBadRequest());
        assertThat(settings.perRun()).isEqualTo(250);
    }

    @Test
    void aNumberEditedByHandInTheDatabaseIsKeptWithinTheLimits() {
        store.set(DiscoverySettings.PER_RUN, "5000");
        assertThat(settings.perRun()).isEqualTo(DiscoverySettings.MAX_PER_RUN);
        store.set(DiscoverySettings.PER_RUN, "many");
        assertThat(settings.perRun()).isEqualTo(DiscoverySettings.DEFAULT_PER_RUN);
    }

    @Test
    void onlyAnAdminMayChangeTheSettingOrStartStopOrReadAfterACheck() throws Exception {
        AppUser visitor = TestUsers.visitor(users, userRepo, "discovery-visitor");

        changePerRun(visitor, "{\"perRun\":200}").andExpect(status().isForbidden());
        mvc.perform(post(DISCOVERY + "/check-all").with(TestUsers.as(visitor)).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(DISCOVERY + "/check-all/stop").with(TestUsers.as(visitor)).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(DISCOVERY + "/read-new").with(TestUsers.as(visitor)).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get(DISCOVERY).with(TestUsers.as(visitor))).andExpect(status().isForbidden());
        assertThat(settings.perRun()).isEqualTo(DiscoverySettings.DEFAULT_PER_RUN);
        assertThat(discovery.isChecking()).isFalse();
    }

    @Test
    void checkAllNowChecksTheWaitingCompaniesInTheBackgroundAndShowsItsProgress() throws Exception {
        // Arrange: the job system shows in the careers address, so no request is needed
        Company acme = company("Acme Folio", "https://jobs.lever.co/acmefolio");
        company("No page", null);

        // Act
        mvc.perform(post(DISCOVERY + "/check-all").with(TestUsers.as(admin)).with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.started").value(true))
                .andExpect(jsonPath("$.checkAll.total").value(1));
        awaitIdle();

        // Assert
        mvc.perform(get(DISCOVERY).with(TestUsers.as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.checkAll.running").value(false))
                .andExpect(jsonPath("$.checkAll.checked").value(1))
                .andExpect(jsonPath("$.checkAll.detected").value(1))
                .andExpect(jsonPath("$.checkAll.left").value(0))
                .andExpect(jsonPath("$.coverage.summary").value("Companies: 2 total · 1 with a job reader · 0 link only · "
                        + "0 waiting · 1 without a careers page"));
        Company checked = companies.findById(acme.getId()).orElseThrow();
        assertThat(checked.getAtsType()).isEqualTo("lever");
        assertThat(checked.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.DETECTED);
        mvc.perform(post(DISCOVERY + "/check-all/stop").with(TestUsers.as(admin)).with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.stopping").value(false));
    }

    @Test
    void withCompanyDiscoverySwitchedOffInSourcesBothButtonsStartNothingAndSayWhy() throws Exception {
        // Arrange: a company that waits for its check
        Company acme = company("Acme Folio", "https://jobs.lever.co/acmefolio");
        switches.set(CompanyDiscoveryStep.NAME, false);

        // Act + Assert: "Check the next ... now" and "Check all now" answer with the reason
        for (String button : new String[] {"/check", "/check-all"}) {
            mvc.perform(post(DISCOVERY + button).with(TestUsers.as(admin)).with(csrf())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.started").value(false))
                    .andExpect(jsonPath("$.switchedOff").value(true))
                    .andExpect(jsonPath("$.message").value(CompanyDiscovery.SWITCHED_OFF));
        }
        mvc.perform(get(DISCOVERY).with(TestUsers.as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.switchedOn").value(false));
        assertThat(discovery.isChecking()).isFalse();
        assertThat(companies.findById(acme.getId()).orElseThrow().getDiscoveryCheckedAt()).isNull();
    }

    private void awaitIdle() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (discovery.isChecking()) {
            if (System.currentTimeMillis() > deadline) throw new AssertionError("Check all did not finish");
            Thread.sleep(20);
        }
    }
}
