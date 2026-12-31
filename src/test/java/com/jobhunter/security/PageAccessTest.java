package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import jakarta.servlet.RequestDispatcher;

/**
 * Who may open which page of the multi-page site (web/pages), for every page: nobody signed in, a job seeker (VISITOR)
 * and the admin. The server decides it (SecurityConfig): signed out means the login page first, a job seeker on an
 * admin page gets the 403 page, and the admin on a job seeker's page goes to his own start page /admin.
 * Also: a job seeker's browser never receives the admin's navigation, "View as" shows a job seeker's page to the admin
 * only, and a user who must choose a new password is sent to /change-password from every page.
 */
class PageAccessTest extends SecurityTestSupport {

    // The expected answers in the table below
    private static final String OK = "ok";            // 200 with the page
    private static final String LOGIN = "login";      // sent to the login page
    private static final String HOME = "home";        // sent to the job seeker's start page /home
    private static final String ADMIN = "admin";      // sent to the admin's start page /admin
    private static final String DENIED = "denied";    // the 403 page

    @ParameterizedTest(name = "{0}: nobody {1}, job seeker {2}, admin {3}")
    @CsvSource({
            "/,                   ok,    home,   admin",
            "/privacy,            ok,    ok,     ok",
            "/terms,              ok,    ok,     ok",
            "/help,               ok,    ok,     ok",
            "/home,               login, ok,     admin",
            "/jobs,               login, ok,     admin",
            "/jobs/1,             login, ok,     admin",
            "/saved,              login, ok,     admin",
            "/applications,       login, ok,     admin",
            "/companies,          login, ok,     admin",
            "/hr-directory,       login, ok,     admin",
            "/contacts,           login, ok,     admin",
            "/profile,            login, ok,     admin",
            "/account,            login, ok,     ok",
            "/admin,              login, denied, ok",
            "/admin/users,        login, denied, ok",
            "/admin/jobs,         login, denied, ok",
            "/admin/sources,      login, denied, ok",
            "/admin/companies,    login, denied, ok",
            "/admin/hr-approvals, login, denied, ok",
            "/admin/search,       login, denied, ok",
            "/admin/settings,     login, denied, ok",
    })
    void everyPageAnswersNobodyAJobSeekerAndTheAdminAsDesigned(String page, String nobody, String jobSeeker, String admin)
            throws Exception {
        AppUser visitorAccount = newAccount(UserRole.VISITOR);
        AppUser adminAccount = newAccount(UserRole.ADMIN);

        expect(mvc.perform(get(page)), nobody);
        expect(mvc.perform(get(page).with(loggedInAs(visitorAccount))), jobSeeker);
        expect(mvc.perform(get(page).with(loggedInAs(adminAccount))), admin);
    }

    @Test
    void aJobSeekersPageShowsHisNameAndNeverContainsTheAdminsNavigation() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        String html = mvc.perform(get("/jobs").with(loggedInAs(visitor)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(html).contains(visitor.getDisplayName(), "href=\"/saved\"", "data-role=\"VISITOR\"", "/js/pages/jobs.js");
        assertThat(html).doesNotContain("href=\"/admin/users\"", "data-account-action=\"admin\"");
    }

    @Test
    void theLandingPageExplainsHowYourDataIsProtectedAndOffersSignInAndSignUp() throws Exception {
        newAccount(UserRole.ADMIN);   // the setup is done, so the first-start page is not involved

        String html = mvc.perform(get("/")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(html).contains("How your data is protected", "href=\"/login\"", "href=\"/register\"", "href=\"/privacy\"");
        // the only script on the public landing page is the colour-theme switch (theme.js, a few lines, no data)
        assertThat(html.replace("<script src=\"/theme.js\"></script>", "")).doesNotContain("<script");
    }

    @Test
    void theAdminSeesAJobSeekersPageReadOnlyThroughViewAs() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        AppUser admin = newAccount(UserRole.ADMIN);
        String page = "/admin/view-as/" + visitor.getId() + "/jobs";

        String html = mvc.perform(get(page).with(loggedInAs(admin)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        mvc.perform(get(page).with(loggedInAs(visitor))).andExpect(status().isForbidden());
        mvc.perform(get("/admin/view-as/" + visitor.getId() + "/settings").with(loggedInAs(admin))).andExpect(status().isNotFound());

        assertThat(html).contains("data-view-as-id=\"" + visitor.getId() + "\"", "Viewing as", visitor.getDisplayName());
    }

    @Test
    void aUserWhoMustChooseANewPasswordIsSentToTheChangePasswordPageFromEveryPage() throws Exception {
        AppUser visitor = mustChangePassword(newAccount(UserRole.VISITOR));
        AppUser admin = mustChangePassword(newAccount(UserRole.ADMIN));

        for (String page : List.of("/", "/home", "/jobs", "/jobs/7", "/saved", "/applications", "/profile", "/account")) {
            mvc.perform(get(page).with(loggedInAs(visitor))).andExpect(redirectedUrl(PasswordChangeFilter.CHANGE_PASSWORD_PAGE));
        }
        for (String page : List.of("/admin", "/admin/users", "/admin/view-as/1/jobs")) {
            mvc.perform(get(page).with(loggedInAs(admin))).andExpect(redirectedUrl(PasswordChangeFilter.CHANGE_PASSWORD_PAGE));
        }
    }

    @ParameterizedTest(name = "HTTP {0}")
    @CsvSource({
            "403, You may not open this page",
            "404, This page does not exist",
            "500, Something went wrong on our side",
            "400, Bad Request",
    })
    void theErrorPagesSayWhatHappenedInPlainWords(int code, String text) throws Exception {
        // What the server does after an error: it shows /error with the status (Spring Boot's error controller)
        String html = mvc.perform(get("/error").requestAttr(RequestDispatcher.ERROR_STATUS_CODE, code).accept(MediaType.TEXT_HTML))
                .andExpect(status().is(code)).andReturn().getResponse().getContentAsString();

        assertThat(html).contains(text, "href=\"/help\"").doesNotContain("Whitelabel", "Exception");
    }

    @Test
    void anAddressWithoutAPageAnswers404() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        mvc.perform(get("/no-such-page").with(loggedInAs(visitor))).andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ helpers

    private AppUser mustChangePassword(AppUser user) {
        user.setMustChangePassword(true);
        return userRepo.save(user);
    }

    private static void expect(ResultActions result, String answer) throws Exception {
        switch (answer) {
            case OK -> result.andExpect(status().isOk());
            case LOGIN -> result.andExpect(redirectedUrl("/login"));
            case HOME -> result.andExpect(redirectedUrl("/home"));
            case ADMIN -> result.andExpect(redirectedUrl("/admin"));
            case DENIED -> result.andExpect(status().isForbidden());
            default -> throw new IllegalArgumentException("Unknown answer in the table: " + answer);
        }
    }
}
