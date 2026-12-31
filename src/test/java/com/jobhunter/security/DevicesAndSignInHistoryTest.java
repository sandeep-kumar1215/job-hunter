package com.jobhunter.security;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.jobhunter.security.protection.InviteService;

import jakarta.servlet.http.Cookie;

/**
 * Devices, "Sign out everywhere", stolen "Keep me signed in" cookies (security test list 7), the sign-in history,
 * "Last sign-in" and the admin's security log.
 */
class DevicesAndSignInHistoryTest extends SecurityTestSupport {

    private static final String CHROME_ON_WINDOWS =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36";
    private static final String FIREFOX_ON_LINUX = "Mozilla/5.0 (X11; Linux x86_64; rv:133.0) Gecko/20100101 Firefox/133.0";

    @Autowired InviteService invites;

    private MvcResult signIn(MockHttpSession browser, AppUser user, boolean keepMeSignedIn, String userAgent) throws Exception {
        var login = post("/login").session(browser).with(csrf()).header("User-Agent", userAgent)
                .param("username", user.getUsername()).param("password", PASSWORD);
        if (keepMeSignedIn) login.param("remember-me", "on");
        MvcResult result = mvc.perform(login).andReturn();
        // The first page view (a browser sends its User-Agent every time): the device list now knows this session
        mvc.perform(get("/api/me").session(browser).header("User-Agent", userAgent)).andExpect(status().isOk());
        return result;
    }

    private ResultActions me(MockHttpSession browser) throws Exception {
        return mvc.perform(get("/api/me").session(browser));
    }

    private ResultActions me(Cookie keepMeSignedIn) throws Exception {
        return mvc.perform(get("/api/me").cookie(keepMeSignedIn));
    }

    /**
     * A sign-in through the login form and nothing after it: no page, no API call. That is how somebody who has the
     * password could keep a session in the background, unseen.
     */
    private void signInQuietly(MockHttpSession browser, AppUser user) throws Exception {
        mvc.perform(post("/login").session(browser).with(csrf()).header("User-Agent", FIREFOX_ON_LINUX)
                        .param("username", user.getUsername()).param("password", PASSWORD))
                .andExpect(redirectedUrl("/"));
    }

    // ------------------------------------------------------------------ devices

    @Test
    void signOutEverywhereEndsEveryOtherSessionAndKeepMeSignedInCookie() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        MockHttpSession laptop = new MockHttpSession();
        signIn(laptop, visitor, false, CHROME_ON_WINDOWS);
        MockHttpSession phone = new MockHttpSession();
        Cookie phoneCookie = signIn(phone, visitor, true, FIREFOX_ON_LINUX).getResponse().getCookie("remember-me");

        mvc.perform(post("/api/account/devices/sign-out-everywhere").session(laptop).with(csrf()))
                .andExpect(status().isNoContent());

        me(laptop).andExpect(status().isOk());
        me(phone).andExpect(status().isUnauthorized());
        me(phoneCookie).andExpect(status().isUnauthorized());
    }

    @Test
    void theDevicesListShowsEachDeviceAndSigningOutOneEndsOnlyThatOne() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        MockHttpSession laptop = new MockHttpSession();
        signIn(laptop, visitor, false, CHROME_ON_WINDOWS);
        MockHttpSession phone = new MockHttpSession();
        Cookie phoneCookie = signIn(phone, visitor, true, FIREFOX_ON_LINUX).getResponse().getCookie("remember-me");

        String devices = mvc.perform(get("/api/account/devices").session(laptop))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.kind == 'SESSION' && @.thisDevice == true)].device").value("Chrome on Windows"))
                .andExpect(jsonPath("$[?(@.kind == 'KEEP_SIGNED_IN')].device").value("Firefox on Linux"))
                .andReturn().getResponse().getContentAsString();
        List<String> phoneSession = JsonPath.read(devices, "$[?(@.kind == 'SESSION' && @.device == 'Firefox on Linux')].id");

        mvc.perform(post("/api/account/devices/" + phoneSession.get(0) + "/sign-out").session(laptop).with(csrf()))
                .andExpect(status().isNoContent());

        me(phone).andExpect(status().isUnauthorized());
        me(phoneCookie).andExpect(status().isUnauthorized());     // its "Keep me signed in" ended with it
        me(laptop).andExpect(status().isOk());
    }

    @Test
    void aStolenKeepMeSignedInCookieUsedTwiceSignsTheOwnerOutEverywhere() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        MockHttpSession ownersBrowser = new MockHttpSession();
        Cookie ownersCookie = signIn(ownersBrowser, visitor, true, CHROME_ON_WINDOWS).getResponse().getCookie("remember-me");

        // A thief uses a copy of the cookie: it works once, and its token changes
        MvcResult thiefsVisit = me(ownersCookie).andExpect(status().isOk()).andReturn();
        MockHttpSession thiefsSession = (MockHttpSession) thiefsVisit.getRequest().getSession(false);
        Cookie thiefsNewCookie = thiefsVisit.getResponse().getCookie("remember-me");
        me(thiefsSession).andExpect(status().isOk());

        // The owner's browser comes back with the old token: Spring sees that the cookie was copied
        me(ownersCookie).andExpect(status().isUnauthorized());

        me(thiefsSession).andExpect(status().isUnauthorized());
        me(thiefsNewCookie).andExpect(status().isUnauthorized());
        me(ownersBrowser).andExpect(status().isUnauthorized());
        AppUser admin = newAccount(UserRole.ADMIN);
        mvc.perform(get("/api/admin/security-log").param("type", "REMEMBER_ME_THEFT").param("user", visitor.getUsername())
                        .with(loggedInAs(admin)))
                .andExpect(jsonPath("$.total").value(1));
    }

    @Test
    void theAdminCanSignAnAccountOutEverywhere() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        MockHttpSession browser = new MockHttpSession();
        Cookie keepMeSignedIn = signIn(browser, visitor, true, CHROME_ON_WINDOWS).getResponse().getCookie("remember-me");
        AppUser admin = newAccount(UserRole.ADMIN);

        mvc.perform(post("/api/admin/users/" + visitor.getId() + "/sign-out-everywhere").with(loggedInAs(admin)).with(csrf()))
                .andExpect(status().isNoContent());

        me(browser).andExpect(status().isUnauthorized());
        me(keepMeSignedIn).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/admin/users/" + admin.getId() + "/sign-out-everywhere").with(loggedInAs(visitor)).with(csrf()))
                .andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------ sessions that send nothing after the sign-in

    @Test
    void signOutEverywhereAlsoEndsASessionThatSentNothingSinceItsSignIn() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        MockHttpSession owner = new MockHttpSession();
        signIn(owner, visitor, false, CHROME_ON_WINDOWS);
        MockHttpSession quietStranger = new MockHttpSession();
        signInQuietly(quietStranger, visitor);

        // The quiet session is in the Devices list at once, with its browser
        mvc.perform(get("/api/account/devices").session(owner))
                .andExpect(jsonPath("$[?(@.kind == 'SESSION')]", hasSize(2)))
                .andExpect(jsonPath("$[?(@.kind == 'SESSION' && @.thisDevice == false)].device").value("Firefox on Linux"));
        mvc.perform(post("/api/account/devices/sign-out-everywhere").session(owner).with(csrf()))
                .andExpect(status().isNoContent());

        me(quietStranger).andExpect(status().isUnauthorized());
        me(owner).andExpect(status().isOk());
    }

    @Test
    void theAdminsSignOutEverywhereAlsoEndsAQuietSession() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        MockHttpSession quietBrowser = new MockHttpSession();
        signInQuietly(quietBrowser, visitor);
        AppUser admin = newAccount(UserRole.ADMIN);

        mvc.perform(post("/api/admin/users/" + visitor.getId() + "/sign-out-everywhere").with(loggedInAs(admin)).with(csrf()))
                .andExpect(status().isNoContent());

        me(quietBrowser).andExpect(status().isUnauthorized());
    }

    @Test
    void aStolenKeepMeSignedInCookieAlsoEndsTheAccountsQuietSessions() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        Cookie ownersCookie = signIn(new MockHttpSession(), visitor, true, CHROME_ON_WINDOWS).getResponse().getCookie("remember-me");
        MockHttpSession quietBrowser = new MockHttpSession();
        signInQuietly(quietBrowser, visitor);

        me(ownersCookie).andExpect(status().isOk());             // a thief's copy works once
        me(ownersCookie).andExpect(status().isUnauthorized());   // the owner's browser comes back: the copy is seen

        me(quietBrowser).andExpect(status().isUnauthorized());
    }

    @Test
    void aSessionSignedInByAnInviteSignUpIsListedAtOnce() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        String link = invites.create(admin.getId(), null, Instant.now()).link();
        String email = "invited-" + System.nanoTime() % 1000000 + "@example.com";
        MockHttpSession newcomersBrowser = new MockHttpSession();
        mvc.perform(post("/api/register").session(newcomersBrowser).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(TestPuzzles.signUpJson("Invited", email, PASSWORD, solvedPuzzle(Duration.ofSeconds(10)),
                                link.substring(link.indexOf('#') + 1))))
                .andExpect(status().isCreated());
        AppUser newcomer = userRepo.findByEmailIgnoreCase(email).orElseThrow();

        mvc.perform(post("/api/admin/users/" + newcomer.getId() + "/sign-out-everywhere").with(loggedInAs(admin)).with(csrf()))
                .andExpect(status().isNoContent());

        me(newcomersBrowser).andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------------ sign-in history

    @Test
    void theHistoryHasEverySignInAndWrongPasswordWithTheBrowser() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        mvc.perform(formLogin("/login").user(visitor.getUsername()).password("wrong-password-1"));
        MockHttpSession browser = new MockHttpSession();

        signIn(browser, visitor, false, CHROME_ON_WINDOWS);

        mvc.perform(get("/api/account/sign-ins").session(browser))
                .andExpect(jsonPath("$[0].result").value("SUCCESS"))
                .andExpect(jsonPath("$[0].device").value("Chrome on Windows"))
                .andExpect(jsonPath("$[1].result").value("WRONG_PASSWORD"))
                .andExpect(jsonPath("$[1].success").value(false));
    }

    @Test
    void lastSignInShowsThePreviousSignInOnceAfterSigningIn() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        signIn(new MockHttpSession(), visitor, false, FIREFOX_ON_LINUX);
        MockHttpSession browser = new MockHttpSession();
        signIn(browser, visitor, false, CHROME_ON_WINDOWS);

        mvc.perform(get("/api/account/last-sign-in").session(browser))
                .andExpect(jsonPath("$.show").value(true))
                .andExpect(jsonPath("$.device").value("Firefox on Linux"));
        mvc.perform(get("/api/account/last-sign-in").session(browser)).andExpect(jsonPath("$.show").value(false));
    }

    // ------------------------------------------------------------------ the admin's security log

    @Test
    void theSecurityLogIsForTheAdminOnlyAndShowsFailedSignIns() throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);
        AppUser admin = newAccount(UserRole.ADMIN);
        mvc.perform(formLogin("/login").user(visitor.getUsername()).password("wrong-password-2"));

        mvc.perform(get("/api/admin/security-log")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/security-log").with(loggedInAs(visitor))).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/security-log").param("type", "SIGN_IN_FAILED").param("user", visitor.getUsername())
                        .with(loggedInAs(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].type").value("SIGN_IN_FAILED"))
                .andExpect(jsonPath("$.items[0].username").value(visitor.getUsername()));
        mvc.perform(get("/api/admin/security-log").param("type", "NO_SUCH_TYPE").with(loggedInAs(admin)))
                .andExpect(status().isBadRequest());
    }

    private AppUser signUpRequest() {
        AppUser waiting = newAccount(UserRole.VISITOR);
        waiting.setStatus(AccountStatus.PENDING);
        return userRepo.save(waiting);
    }

    private void adminDoes(AppUser admin, String action, AppUser user) throws Exception {
        mvc.perform(post("/api/admin/users/" + user.getId() + "/" + action).with(loggedInAs(admin)).with(csrf()))
                .andExpect(status().isOk());
    }

    private void expectInTheLog(AppUser admin, String type, AppUser user) throws Exception {
        mvc.perform(get("/api/admin/security-log").param("type", type).param("user", user.getUsername())
                        .with(loggedInAs(admin)))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].username").value(user.getUsername()))
                .andExpect(jsonPath("$.items[0].actor").value(admin.getUsername()));
    }

    @Test
    void theAdminsApprovalsRefusalsLocksAndUnlocksAreInTheSecurityLog() throws Exception {
        AppUser admin = newAccount(UserRole.ADMIN);
        AppUser approved = signUpRequest();
        AppUser turnedDown = signUpRequest();
        AppUser locked = newAccount(UserRole.VISITOR);

        adminDoes(admin, "approve", approved);
        adminDoes(admin, "reject", turnedDown);
        adminDoes(admin, "lock", locked);
        adminDoes(admin, "unlock", locked);

        expectInTheLog(admin, "ACCOUNT_APPROVED", approved);
        expectInTheLog(admin, "ACCOUNT_REJECTED", turnedDown);
        expectInTheLog(admin, "ACCOUNT_DISABLED", locked);
        expectInTheLog(admin, "ACCOUNT_ENABLED", locked);
    }
}
