package com.jobhunter.security;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AccountStatusUserDetailsChecker;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.rememberme.RememberMeAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

import com.jobhunter.security.protection.AccountPendingException;
import com.jobhunter.security.protection.LoginThrottle;
import com.jobhunter.security.protection.PuzzleService;
import com.jobhunter.security.protection.SignInGuardFilter;
import com.jobhunter.security.sessions.DeviceService;
import com.jobhunter.security.sessions.DeviceSessionFilter;
import com.jobhunter.security.sessions.JpaRememberMeTokens;
import com.jobhunter.security.sessions.RememberMeTokenRepository;
import com.jobhunter.security.sessions.RevocableRememberMe;
import com.jobhunter.security.sessions.SecurityEvents;
import com.jobhunter.security.sessions.SignInHistory;
import com.jobhunter.security.sessions.SignedInDevices;
import com.jobhunter.security.twostep.PendingSignInEntryPoint;
import com.jobhunter.security.twostep.SignInSteps;
import com.jobhunter.security.twostep.TwoStepSetupFilter;
import com.jobhunter.security.twostep.TwoStepSignInController;
import com.jobhunter.service.SettingsStore;

/**
 * All URL rules and login settings in one place.
 * - Public: the login / sign-up / setup pages, their files, and the few APIs those pages call.
 * - ADMIN only: everything that manages sources, starts fetching, or manages users.
 * - Pages (web/pages): the landing page, Privacy, Terms and Help for everybody; a job seeker's pages for a VISITOR
 *   (the admin is sent to /admin instead, SeekerPageDenied); /admin/** for the ADMIN.
 * - Everything else: any logged-in user (CurrentUser then picks that user's own data).
 * Logins: username + password (BCrypt hashes), "Keep me signed in" for 30 days (revocable per device), and
 * "Continue with Google" when a Google client is configured; then the 2-step code when it is on, and for an admin
 * the 2-step setup when it is not (twostep/SignInSteps). A failed login goes back to the login page with a message code
 * (LoginFailureHandler); after the admin reset a password, PasswordChangeFilter asks for a new one first.
 * Changes need a CSRF token: the pages copy the XSRF-TOKEN cookie
 * into the X-XSRF-TOKEN header, which another website cannot do. (Pages on other ports of the same host can read
 * the cookie, so web/LocalGuardFilter also checks the Origin header of every change.)
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    static final int REMEMBER_ME_SECONDS = (int) Duration.ofDays(30).toSeconds();
    static final String REMEMBER_ME_KEY_SETTING = "security.remember-me-key";
    private static final int REMEMBER_ME_KEY_BYTES = 32;

    private static final String[] PUBLIC_PAGES = {
            "/login", "/register", "/setup", "/login.html", "/register.html", "/setup.html",
            // Sign-up's "waiting for approval", invite and "sign-up closed" pages (security/protection)
            "/pending", "/invite", "/signup-closed", "/pending.html", "/invite.html", "/signup-closed.html",
            "/auth.css", "/auth.js", "/theme.js", "/favicon.svg", "/oauth2/**", "/login/oauth2/**", "/error",
            // The pages for everybody (web/pages/PublicPages), the stylesheets every page uses (layout.html) and the
            // icons of the footer's contact details (admin/SiteContactService)
            "/", "/privacy", "/terms", "/help", "/contact", "/css/**", "/account.css", "/img/**"};

    /** The job seeker's pages (web/pages/SeekerPages): VISITOR only; the admin is sent to /admin (SeekerPageDenied). */
    static final String[] SEEKER_PAGES = {
            "/home", "/jobs", "/jobs/*", "/saved", "/applications", "/companies", "/hr-directory", "/contacts", "/profile"};

    /** The admin's pages (web/pages/AdminPages), "View as" included. */
    static final String[] ADMIN_PAGES = {"/admin", "/admin/**"};

    /**
     * The files of the old single-page dashboard, replaced by the pages above (docs/MULTI-PAGE-DESIGN.md, step 3).
     * They are no longer in the sources, but a build without "clean" still packs them from target/classes
     * (BuildOutputTest stops such a build when the tests run): refused for everybody, so the old page never comes back.
     */
    static final String[] RETIRED_FILES = {
            "/index.html", "/app.js", "/app.css", "/admin.css", "/contacts.js", "/contacts.css", "/pager.js",
            "/preferences.js", "/preferences.css", "/research.js", "/research.css"};

    /** The browser features no page of this app needs: another script on a page can never switch them on. */
    public static final String PERMISSIONS_POLICY = "camera=(), microphone=(), geolocation=()";

    /** Every API address. AccountCheckFilter uses the same matcher, so both see an address the same way. */
    static final RequestMatcher API_REQUESTS = PathPatternRequestMatcher.pathPattern("/api/**");

    /** Loads accounts for password logins and "Keep me signed in" cookies (not a bean on purpose: see passwordLogins). */
    private final AppUserDetailsService userDetails;
    private final AppUserRepository userRepo;

    public SecurityConfig(AppUserRepository userRepo) {
        this.userDetails = new AppUserDetailsService(userRepo);
        this.userRepo = userRepo;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * The password login. Spring's default checks "disabled" BEFORE the password, so anybody who types a username
     * would learn that this account exists and is disabled. Here nothing is checked before the password, and the
     * account's status only after it: only somebody who knows the password hears "This account is disabled".
     * It is the app's only AuthenticationProvider bean, so Spring uses it for every password login.
     */
    @Bean
    public DaoAuthenticationProvider passwordLogins(PasswordEncoder passwordEncoder) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetails);
        provider.setPasswordEncoder(passwordEncoder);
        provider.setPreAuthenticationChecks(account -> { });     // nothing before the password check
        AccountStatusUserDetailsChecker statusChecks = new AccountStatusUserDetailsChecker();
        provider.setPostAuthenticationChecks(account -> {
            // A sign-up request that the admin has not approved yet opens its own page (/pending), not "disabled"
            if (account instanceof AppUserDetails details && details.isWaitingForApproval()) throw new AccountPendingException();
            statusChecks.check(account);
        });
        return provider;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http, AppUserService users, GoogleUserService google,
                                           LoginThrottle throttle, PuzzleService puzzles, RevocableRememberMe rememberMe,
                                           SignInSteps signInSteps, SignedInDevices devices,
                                           SecurityEvents securityEvents, SignInHistory history)
            throws Exception {
        JsonSecurityErrors jsonErrors = new JsonSecurityErrors();
        LoginFailureHandler loginFailures = new LoginFailureHandler(throttle, userRepo, securityEvents, history);
        http
            .authorizeHttpRequests(rules -> rules
                .requestMatchers(RETIRED_FILES).denyAll()
                .requestMatchers(PUBLIC_PAGES).permitAll()
                // The 2-step step of signing in: nobody is signed in yet (twostep/TwoStepSignInController)
                .requestMatchers(TwoStepSignInController.PUBLIC_ADDRESSES).permitAll()
                .requestMatchers(HttpMethod.POST, "/api/register", "/api/setup", "/api/auth/invite-check").permitAll()
                // (and the site's contact details for the footer of the sign-in pages: web/SiteContactController, and the
                // site's name, texts and suggestions the admin set: web/SiteSettingsController)
                .requestMatchers(HttpMethod.GET, "/api/auth/options", "/api/auth/puzzle", "/api/site/contact",
                        "/api/site/settings").permitAll()
                // Only the admin manages users, sources and fetching
                .requestMatchers("/api/admin/**", "/api/mail/**", "/api/channels/**", "/api/export/jobs.csv").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/refresh", "/api/explore", "/api/paste",
                        "/api/research/import", "/api/research/upload", "/api/companies/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.PATCH, "/api/companies/**").hasRole("ADMIN")
                // The pages: the server decides who may open which page (signed out: the login page first)
                .requestMatchers(SEEKER_PAGES).hasRole("VISITOR")
                .requestMatchers(ADMIN_PAGES).hasRole("ADMIN")
                .anyRequest().authenticated())
            .formLogin(form -> form
                .loginPage("/login")
                .loginProcessingUrl("/login")
                // Then the 2-step code when it is on (or its setup, for an admin); after that always "/", which sends
                // each user to his start page (/home or /admin) (twostep/SignInSteps)
                .successHandler(signInSteps)
                .failureHandler(loginFailures)
                .permitAll())
            .rememberMe(remember -> remember
                .key(rememberMe.getKey())
                .rememberMeServices(rememberMe))
            .logout(logout -> logout
                .logoutUrl("/logout")
                .logoutSuccessUrl("/login?logout"))
            // A new session id at every login, so an attacker cannot plant a session id he already knows
            .sessionManagement(session -> session.sessionFixation(fixation -> fixation.changeSessionId()))
            .csrf(csrf -> csrf
                .csrfTokenRepository(csrfCookie())
                .csrfTokenRequestHandler(plainCsrfHandler()))
            .exceptionHandling(errors -> errors
                // API calls get a JSON 401 / 403 (the page's JavaScript reacts to it); pages are sent to /login
                .defaultAuthenticationEntryPointFor(jsonErrors, API_REQUESTS)
                // (a sign-in that waits for its 2-step code goes back to that step instead)
                .defaultAuthenticationEntryPointFor(new PendingSignInEntryPoint(), AnyRequestMatcher.INSTANCE)
                .defaultAccessDeniedHandlerFor(jsonErrors, API_REQUESTS)
                // The admin opening a job seeker's page goes to /admin; any other refused page shows the 403 page
                .defaultAccessDeniedHandlerFor(new SeekerPageDenied(), seekerPageRequests()))
            .addFilterAfter(new FirstStartFilter(users), CsrfFilter.class)
            .addFilterBefore(new AccountCheckFilter(users), AnonymousAuthenticationFilter.class)
            .addFilterAfter(new PasswordChangeFilter(users), AnonymousAuthenticationFilter.class)
            // The first start's admin sets up 2-step verification before anything else (twostep/TwoStepSetupFilter)
            .addFilterAfter(new TwoStepSetupFilter(users, appPages(), API_REQUESTS), AnonymousAuthenticationFilter.class)
            // Devices: notes each signed-in session, ends the ones signed out from another device (sessions/)
            .addFilterAfter(new DeviceSessionFilter(devices), RememberMeAuthenticationFilter.class)
            // Paused accounts, busy network addresses and a missing bot puzzle never reach the password check
            .addFilterBefore(new SignInGuardFilter(throttle, puzzles), UsernamePasswordAuthenticationFilter.class)
            // web/LocalGuardFilter sets the Content-Security-Policy (with frame-ancestors none), X-Frame-Options,
            // nosniff and Referrer-Policy on every answer; this adds: no camera, microphone or location for any page
            .headers(headers -> headers.permissionsPolicyHeader(permissions -> permissions.policy(PERMISSIONS_POLICY)));

        if (google.isConfigured()) {
            http.oauth2Login(login -> login
                .loginPage("/login")
                .successHandler(signInSteps)
                .failureHandler(loginFailures)
                .userInfoEndpoint(userInfo -> userInfo.oidcUserService(google)));
        }
        return http.build();
    }

    /** The app's pages of a signed-in user (SEEKER_PAGES, ADMIN_PAGES, "/" and My account), for TwoStepSetupFilter. */
    private static RequestMatcher appPages() {
        List<RequestMatcher> pages = new ArrayList<>();
        for (String page : SEEKER_PAGES) pages.add(PathPatternRequestMatcher.pathPattern(page));
        for (String page : ADMIN_PAGES) pages.add(PathPatternRequestMatcher.pathPattern(page));
        pages.add(PathPatternRequestMatcher.pathPattern("/"));
        pages.add(PathPatternRequestMatcher.pathPattern("/account"));
        return new OrRequestMatcher(pages);
    }

    /** The addresses of SEEKER_PAGES as one matcher, for SeekerPageDenied. */
    private static RequestMatcher seekerPageRequests() {
        List<RequestMatcher> pages = new ArrayList<>();
        for (String page : SEEKER_PAGES) pages.add(PathPatternRequestMatcher.pathPattern(page));
        return new OrRequestMatcher(pages);
    }

    /** The CSRF token lives in the XSRF-TOKEN cookie, readable by the pages' JavaScript (not by other websites). */
    private static CookieCsrfTokenRepository csrfCookie() {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieCustomizer(cookie -> cookie.sameSite("Lax"));
        return repository;
    }

    /**
     * "Keep me signed in" for 30 days, revocable device by device: Spring's persistent tokens in the
     * persistent_logins table (sessions/RevocableRememberMe). A password change (My account, admin reset) ends the
     * tokens of every device, a token used twice signs the account out everywhere.
     * Spring already makes the cookie HttpOnly; SameSite=Lax is added like on the session cookie, so the browser does
     * not send it along when another website makes it call this app.
     */
    @Bean
    public RevocableRememberMe keepMeSignedIn(SettingsStore settings, JpaRememberMeTokens tokenStore,
                                              RememberMeTokenRepository tokens, DeviceService devices,
                                              SignInHistory history, SecurityEvents securityEvents) {
        RevocableRememberMe rememberMe = new RevocableRememberMe(rememberMeKey(settings), userDetails, tokenStore,
                tokens, userRepo, devices, history, securityEvents);
        rememberMe.setTokenValiditySeconds(REMEMBER_ME_SECONDS);
        rememberMe.setCookieCustomizer(cookie -> cookie.setAttribute("SameSite", "Lax"));
        return rememberMe;
    }

    /**
     * The plain handler accepts the cookie's value as it is in the X-XSRF-TOKEN header (or the _csrf form field).
     * Attribute name null = load the token on every request, so the cookie is always there when a page needs it.
     */
    private static CsrfTokenRequestAttributeHandler plainCsrfHandler() {
        CsrfTokenRequestAttributeHandler handler = new CsrfTokenRequestAttributeHandler();
        handler.setCsrfRequestAttributeName(null);
        return handler;
    }

    /**
     * The secret of "Keep me signed in" logins (Spring checks with it that a remember-me login was made by this app):
     * random, made once and saved in the database, encrypted like every other secret (util/SecretBox), so it stays the
     * same after a restart. A key saved in plain text by an older version is read and saved again encrypted.
     */
    private static String rememberMeKey(SettingsStore settings) {
        Optional<String> saved = settings.getSecret(REMEMBER_ME_KEY_SETTING);
        String key = saved.orElseGet(SecurityConfig::newRememberMeKey);
        settings.setSecret(REMEMBER_ME_KEY_SETTING, key);
        return key;
    }

    private static String newRememberMeKey() {
        byte[] random = new byte[REMEMBER_ME_KEY_BYTES];
        new SecureRandom().nextBytes(random);
        return Base64.getEncoder().encodeToString(random);
    }
}
