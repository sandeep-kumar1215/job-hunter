package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.web.access.WebInvocationPrivilegeEvaluator;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.ServletRequestPathUtils;

/**
 * The authorization matrix of DESIGN.md section 1, checked for EVERY endpoint the app has, also the ones other
 * features add later: nobody logged in / a visitor / the admin.
 * Spring Security's rule checker (WebInvocationPrivilegeEvaluator) answers "would SecurityConfig let this request
 * through?" without running the endpoint, so the test never starts a refresh or changes data.
 * The expected answers below are typed from DESIGN.md, not copied from SecurityConfig.
 */
class AuthorizationMatrixTest extends SecurityTestSupport {

    /**
     * DESIGN.md: the only endpoints open without login (the account pages are static files, checked separately),
     * and MULTI-PAGE-DESIGN.md: the landing page, Privacy, Terms and Help.
     */
    private static final Set<String> PUBLIC_ENDPOINTS = Set.of(
            "POST /api/register", "POST /api/setup", "GET /api/auth/options", "GET /error",
            "GET /", "GET /privacy", "GET /terms", "GET /help",
            // the site's contact details: the Contact page and, for the sign-in pages' footer, its JSON (no secrets)
            "GET /contact", "GET /api/site/contact",
            // the site's name, texts and suggestions the admin set (Admin → Settings), for the sign-in pages (no secrets)
            "GET /api/site/settings",
            // the bot puzzle and the invite check of the sign-up, sign-in and invite pages (SECURE-ACCOUNTS-DESIGN.md)
            "GET /api/auth/puzzle", "POST /api/auth/invite-check",
            // the 2-step step of signing in: nobody is signed in yet; the calls need the sign-in waiting in the
            // session (SECURE-ACCOUNTS-DESIGN.md, TwoStepSignInTest)
            "GET /api/sign-in/two-step", "POST /api/sign-in/two-step", "GET /api/sign-in/two-step/qr.png",
            "POST /api/sign-in/two-step/setup", "POST /api/sign-in/two-step/setup/confirm",
            "POST /api/sign-in/two-step/cancel");
    /** DESIGN.md: ADMIN only, whatever the method; MULTI-PAGE-DESIGN.md: the admin's pages /admin/**. */
    private static final List<String> ADMIN_ONLY_FOLDERS = List.of("/api/admin", "/api/mail", "/api/channels", "/admin");
    /** MULTI-PAGE-DESIGN.md: the job seeker's pages. The admin does not apply: they refuse him (he is sent to /admin). */
    private static final Set<String> JOB_SEEKER_PAGES = Set.of("GET /home", "GET /jobs", "GET /jobs/1", "GET /saved",
            "GET /applications", "GET /companies", "GET /hr-directory", "GET /contacts", "GET /profile");
    /** DESIGN.md: ADMIN only, these exact endpoints. */
    private static final Set<String> ADMIN_ONLY_ENDPOINTS = Set.of(
            "POST /api/refresh", "POST /api/explore", "POST /api/paste",
            "POST /api/research/import", "POST /api/research/upload", "GET /api/export/jobs.csv");
    /** DESIGN.md: POST|PATCH /api/companies/** is ADMIN only (reading the list is for everybody). */
    private static final Set<String> ADMIN_ONLY_COMPANY_METHODS = Set.of("POST", "PATCH");
    /** The app has about 60 endpoints today; fewer would mean the list below was not read correctly. */
    private static final int AT_LEAST_ENDPOINTS = 50;

    @Autowired WebInvocationPrivilegeEvaluator securityRules;
    @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping endpointMappings;

    private final Authentication nobody = new AnonymousAuthenticationToken(
            "test", "anonymous", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"));
    private final Authentication visitor = loggedIn(UserRole.VISITOR);
    private final Authentication admin = loggedIn(UserRole.ADMIN);

    private static Authentication loggedIn(UserRole role) {
        return UsernamePasswordAuthenticationToken.authenticated(
                role.name().toLowerCase(), null, AuthorityUtils.createAuthorityList(role.authority()));
    }

    @Test
    void everyEndpointFollowsTheDesignForNobodyVisitorAndAdmin() {
        List<String> problems = new ArrayList<>();
        Set<String> endpoints = allEndpoints();

        for (String endpoint : endpoints) {
            String method = methodOf(endpoint);
            String path = pathOf(endpoint);
            boolean isPublic = PUBLIC_ENDPOINTS.contains(endpoint);
            boolean isAdminOnly = isAdminOnly(method, path);

            expect(problems, endpoint, "nobody", isPublic, securityRules.isAllowed("", path, method, nobody));
            expect(problems, endpoint, "a visitor", !isAdminOnly, securityRules.isAllowed("", path, method, visitor));
            expect(problems, endpoint, "the admin", !JOB_SEEKER_PAGES.contains(endpoint),
                    securityRules.isAllowed("", path, method, admin));
        }

        assertThat(endpoints).hasSizeGreaterThan(AT_LEAST_ENDPOINTS);
        assertThat(problems).as("endpoints that break the rules of DESIGN.md").isEmpty();
    }

    @Test
    void theDashboardFilesNeedALoginAndTheAccountPagesDoNot() {
        for (String page : List.of("/home", "/account", "/js/common/api.js", "/js/pages/jobs.js", "/admin.js", "/account.js")) {
            assertThat(securityRules.isAllowed("", page, "GET", nobody)).as(page).isFalse();
            assertThat(securityRules.isAllowed("", page, "GET", visitor)).as(page).isTrue();
        }
        for (String page : List.of("/login", "/register", "/setup", "/login.html", "/register.html", "/setup.html",
                "/auth.css", "/auth.js", "/favicon.svg", "/oauth2/authorization/google", "/login/oauth2/code/google",
                "/", "/privacy", "/terms", "/help", "/css/app.css", "/css/site.css")) {
            assertThat(securityRules.isAllowed("", page, "GET", nobody)).as(page).isTrue();
        }
    }

    @Test
    void aSlightlyDifferentAddressDoesNotOpenAnAdminOnlyEndpoint() throws Exception {
        List<String> problems = new ArrayList<>();
        for (String endpoint : allEndpoints()) {
            String method = methodOf(endpoint);
            String path = pathOf(endpoint);
            if (!isAdminOnly(method, path)) continue;

            // A trailing slash, and "%61" (an encoded "a") that Spring decodes before it picks the endpoint
            for (String variant : List.of(path + "/", path.replaceFirst("^/api/", "/%61pi/"))) {
                if (reachesAnEndpoint(method, variant) && securityRules.isAllowed("", variant, method, visitor)) {
                    problems.add(method + " " + variant);
                }
            }
        }
        assertThat(problems).as("admin-only endpoints a visitor reaches through another spelling").isEmpty();
    }

    // ------------------------------------------------------------------ helpers

    /** "METHOD /path" for every @GetMapping, @PostMapping, ... of the app, with {id}-style parts filled with 1. */
    private Set<String> allEndpoints() {
        Set<String> endpoints = new TreeSet<>();
        for (RequestMappingInfo mapping : endpointMappings.getHandlerMethods().keySet()) {
            Set<RequestMethod> methods = mapping.getMethodsCondition().getMethods();
            for (String pattern : mapping.getPathPatternsCondition().getPatternValues()) {
                String path = pattern.replaceAll("\\{[^}]+}", "1");
                if (methods.isEmpty()) endpoints.add("GET " + path);   // e.g. /error answers every method
                for (RequestMethod method : methods) endpoints.add(method.name() + " " + path);
            }
        }
        return endpoints;
    }

    private static boolean isAdminOnly(String method, String path) {
        for (String folder : ADMIN_ONLY_FOLDERS) {
            if (path.equals(folder) || path.startsWith(folder + "/")) return true;
        }
        if (path.equals("/api/companies") || path.startsWith("/api/companies/")) {
            return ADMIN_ONLY_COMPANY_METHODS.contains(method);
        }
        return ADMIN_ONLY_ENDPOINTS.contains(method + " " + path);
    }

    /** True when Spring MVC would run one of our endpoints for this address (also when only the method is wrong). */
    private boolean reachesAnEndpoint(String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        ServletRequestPathUtils.parseAndCache(request);
        try {
            return endpointMappings.getHandler(request) != null;
        } catch (Exception patternMatchedButNotTheMethodOrBody) {
            return true;
        }
    }

    private static void expect(List<String> problems, String endpoint, String who, boolean allowed, boolean actual) {
        if (allowed != actual) problems.add(endpoint + ": " + who + (allowed ? " is refused" : " is let through"));
    }

    private static String methodOf(String endpoint) {
        return endpoint.substring(0, endpoint.indexOf(' '));
    }

    private static String pathOf(String endpoint) {
        return endpoint.substring(endpoint.indexOf(' ') + 1);
    }
}
