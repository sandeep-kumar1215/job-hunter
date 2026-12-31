package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.jobhunter.web.LocalGuardFilter;

/** The first gate (web/LocalGuardFilter): the Host check, the Origin check of changes, and the safety headers. */
class LocalGuardFilterTest {

    private final LocalGuardFilter guard = new LocalGuardFilter(8080, List.of("Jobs.Example.com"));

    /** What happened to one request: did it go on to the app, and what did the response get. */
    private record Outcome(boolean passed, MockHttpServletResponse response) {}

    private Outcome send(String method, String host) throws Exception {
        return send(method, host, null);
    }

    private Outcome send(String method, String host, String origin) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api/jobs");
        if (host != null) request.addHeader("Host", host);
        if (origin != null) request.addHeader("Origin", origin);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        guard.doFilter(request, response, chain);
        return new Outcome(chain.getRequest() != null, response);
    }

    @Test
    void requestsForThisPcPassWithSafetyHeaders() throws Exception {
        for (String host : List.of("localhost:8080", "127.0.0.1:8080", "[::1]:8080", "LOCALHOST:8080")) {
            Outcome outcome = send("GET", host);

            assertThat(outcome.passed()).as(host).isTrue();
            MockHttpServletResponse response = outcome.response();
            assertThat(response.getHeader("Content-Security-Policy")).isEqualTo(LocalGuardFilter.CONTENT_SECURITY_POLICY);
            assertThat(response.getHeader("X-Frame-Options")).isEqualTo("DENY");
            assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
            // No address is ever sent to other websites; our own pages keep their Origin (see the Origin check)
            assertThat(response.getHeader("Referrer-Policy")).isEqualTo("same-origin");
        }
    }

    @Test
    void otherHostNamesAreBlocked() throws Exception {
        for (String host : List.of("evil.example", "localhost:9999", "localhost")) {
            Outcome outcome = send("GET", host);

            assertThat(outcome.passed()).as(host).isFalse();
            assertThat(outcome.response().getStatus()).isEqualTo(403);
        }
        assertThat(send("GET", null).passed()).isFalse();
    }

    @Test
    void aConfiguredDeploymentHostIsAccepted() throws Exception {
        assertThat(send("GET", "jobs.example.com").passed()).isTrue();
    }

    @Test
    void changesNoLongerNeedTheOldCustomHeader() throws Exception {
        // CSRF tokens (Spring Security) replaced the old "X-JobHunter: 1" rule
        assertThat(send("POST", "localhost:8080").passed()).isTrue();
    }

    @Test
    void changesSentByAPageOfThisAppPass() throws Exception {
        assertThat(send("POST", "localhost:8080", "http://localhost:8080").passed()).isTrue();
        assertThat(send("PATCH", "127.0.0.1:8080", "http://127.0.0.1:8080").passed()).isTrue();
        assertThat(send("DELETE", "jobs.example.com", "https://jobs.example.com").passed()).isTrue();
    }

    @Test
    void changesSentByAnotherWebsiteOrAnotherPortAreBlocked() throws Exception {
        // Cookies are shared by every port of localhost: a page on localhost:3000 can read our XSRF-TOKEN cookie,
        // but the browser still names that page in the Origin header. "null" = a sandboxed or hidden origin.
        for (String origin : List.of("http://localhost:3000", "http://evil.example", "null", "http://localhost:8080.evil.example")) {
            Outcome outcome = send("POST", "localhost:8080", origin);

            assertThat(outcome.passed()).as(origin).isFalse();
            assertThat(outcome.response().getStatus()).isEqualTo(403);
        }
    }

    @Test
    void readingIsNotAffectedByTheOrigin() throws Exception {
        // A GET never changes anything, and the browser does not let the other page read our answer
        assertThat(send("GET", "localhost:8080", "http://localhost:3000").passed()).isTrue();
    }
}
