package com.jobhunter.admin;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jobhunter.security.AppUser;

/**
 * Every new admin endpoint is closed to visitors (403) and to nobody logged in (401) on the server, whatever the
 * dashboard shows. The admin gets through (an unknown id then answers 404, so no real search is started).
 */
class AdminAccessTest extends AdminTestSupport {

    /** The new endpoints, each as a fresh request (with a CSRF token, so a refusal is about the role only). */
    private static List<Supplier<MockHttpServletRequestBuilder>> adminEndpoints() {
        return List.of(
                () -> get("/api/admin/overview"),
                () -> get("/api/admin/settings"),
                () -> put("/api/admin/settings").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"backlogPerRefresh\":5}"),
                () -> get("/api/admin/search-backlog"),
                () -> post("/api/admin/search-backlog/999999/fetch").with(csrf()),
                () -> patch("/api/admin/search-backlog/999999").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IGNORED\"}"),
                () -> get("/api/admin/users"));
    }

    @Test
    void aVisitorIsRefusedEveryAdminEndpoint() throws Exception {
        AppUser visitor = visitor("access-visitor");
        for (Supplier<MockHttpServletRequestBuilder> endpoint : adminEndpoints()) {
            mvc.perform(endpoint.get().with(as(visitor))).andExpect(status().isForbidden());
        }
    }

    @Test
    void nobodyLoggedInIsAskedToLogIn() throws Exception {
        for (Supplier<MockHttpServletRequestBuilder> endpoint : adminEndpoints()) {
            mvc.perform(endpoint.get()).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void theAdminGetsThrough() throws Exception {
        mvc.perform(get("/api/admin/overview").with(as(admin))).andExpect(status().isOk());
        mvc.perform(get("/api/admin/settings").with(as(admin))).andExpect(status().isOk());
        mvc.perform(get("/api/admin/search-backlog").with(as(admin))).andExpect(status().isOk());
        mvc.perform(get("/api/admin/users").with(as(admin))).andExpect(status().isOk());
        // an id that does not exist: the endpoint itself answers (and no search starts)
        mvc.perform(post("/api/admin/search-backlog/999999/fetch").with(csrf()).with(as(admin)))
                .andExpect(status().isNotFound());
    }
}
