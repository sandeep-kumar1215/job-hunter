package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** FirstStartFilter: before the admin exists, the setup page links to Privacy and Terms, so they open too. */
class FirstStartLegalPagesTest {

    private final AppUserService users = mock(AppUserService.class);
    private final FirstStartFilter filter = new FirstStartFilter(users);

    /** Where the filter sends the browser; null when the request goes on to the page. */
    private String redirectOf(String path) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", path), response, new MockFilterChain());
        return response.getRedirectedUrl();
    }

    @Test
    void beforeTheSetupPrivacyTermsAndTheirStylesheetsOpen() throws Exception {
        when(users.isSetupDone()).thenReturn(false);

        for (String path : List.of("/privacy", "/terms", "/css/app.css", "/css/site.css", "/account.css",
                "/img/contact-icons.svg", "/setup", "/auth.css")) {
            assertThat(redirectOf(path)).as(path).isNull();
        }
        assertThat(redirectOf("/help")).isEqualTo("/setup");
        assertThat(redirectOf("/jobs")).isEqualTo("/setup");
        assertThat(redirectOf("/")).isEqualTo("/setup");
    }

    @Test
    void afterTheSetupTheSetupPageSendsToTheSignInPage() throws Exception {
        when(users.isSetupDone()).thenReturn(true);

        assertThat(redirectOf("/setup")).isEqualTo("/login");
        assertThat(redirectOf("/privacy")).isNull();
    }
}
