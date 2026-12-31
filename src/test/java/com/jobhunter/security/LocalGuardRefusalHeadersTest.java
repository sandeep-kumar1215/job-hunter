package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.jobhunter.web.LocalGuardFilter;

/** web/LocalGuardFilter: its 403 refusals (another Host, another Origin) carry the safety headers of every answer. */
class LocalGuardRefusalHeadersTest {

    private final LocalGuardFilter guard = new LocalGuardFilter(8080, List.of());

    private MockHttpServletResponse send(String method, String host, String origin) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api/jobs");
        request.addHeader("Host", host);
        if (origin != null) request.addHeader("Origin", origin);
        MockHttpServletResponse response = new MockHttpServletResponse();
        guard.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    void refusalsOfAnotherHostOrOriginCarryEverySafetyHeader() throws Exception {
        List<MockHttpServletResponse> refusals = List.of(
                send("GET", "evil.example.com", null),
                send("POST", "localhost:8080", "http://localhost:3000"));

        for (MockHttpServletResponse refusal : refusals) {
            assertThat(refusal.getStatus()).isEqualTo(403);
            assertThat(refusal.getHeader("Content-Security-Policy")).isEqualTo(LocalGuardFilter.CONTENT_SECURITY_POLICY);
            assertThat(refusal.getHeader("X-Frame-Options")).isEqualTo("DENY");
            assertThat(refusal.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
            assertThat(refusal.getHeader("Referrer-Policy")).isEqualTo("same-origin");
            assertThat(refusal.getHeader("Permissions-Policy")).isEqualTo(SecurityConfig.PERMISSIONS_POLICY);
            assertThat(refusal.getHeader("Cache-Control")).isEqualTo("no-store");
        }
    }
}
