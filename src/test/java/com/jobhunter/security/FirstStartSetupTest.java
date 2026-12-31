package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;
import com.jobhunter.security.protection.PasswordPolicy;
import com.jobhunter.security.twostep.Base32;
import com.jobhunter.security.twostep.Totp;

/**
 * The very first start: no account exists, every page goes to /setup, and POST /api/setup creates the ADMIN
 * exactly once. Its own empty database; the tests run in the order of a real first start.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:first-start-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",
        "jobhunter.research.file=target/test-research/company-lists.xlsx",
        "logging.file.name="
})
@RecordApplicationEvents
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FirstStartSetupTest {

    static final String PASSWORD = "owner-password-1";

    @Autowired WebApplicationContext context;
    @Autowired AppUserRepository userRepo;
    @Autowired AppUserService users;
    @Autowired ApplicationEvents events;
    MockMvc mvc;

    @BeforeEach
    void setUpMockMvc() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    /** Account & security -> 2-step verification, as the new admin does it with his phone's authenticator app. */
    private void setUpTwoStep(MockHttpSession session) throws Exception {
        String setup = mvc.perform(post("/api/account/two-step/setup").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String key = JsonPath.<String>read(setup, "$.key").replace(" ", "");
        String code = Totp.code(Base32.decode(key), Totp.stepAt(Instant.now()));
        mvc.perform(post("/api/account/two-step/confirm").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk());
    }

    @Test
    @Order(1)
    void beforeSetupEveryPageGoesToTheSetupPage() throws Exception {
        assertThat(userRepo.count()).isZero();

        mvc.perform(get("/")).andExpect(redirectedUrl("/setup"));
        mvc.perform(get("/login")).andExpect(redirectedUrl("/setup"));
        mvc.perform(get("/register")).andExpect(redirectedUrl("/setup"));
        mvc.perform(get("/setup")).andExpect(status().isOk()).andExpect(forwardedUrl("/setup.html"));
        mvc.perform(get("/auth.css")).andExpect(status().isOk());
        mvc.perform(get("/auth.js")).andExpect(status().isOk());
        // API calls follow the normal rules: nobody can be logged in yet
        mvc.perform(get("/api/jobs")).andExpect(status().isUnauthorized());
    }

    @Test
    @Order(2)
    void signUpIsClosedUntilTheAdminExists() throws Exception {
        mvc.perform(post("/api/register").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"early-bird\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("The admin account does not exist yet: open /setup first"));
        assertThat(userRepo.count()).isZero();
    }

    @Test
    @Order(3)
    void setupChecksItsInputToo() throws Exception {
        mvc.perform(post("/api/setup").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"owner\",\"password\":\"short\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(PasswordPolicy.TOO_SHORT));
        mvc.perform(post("/api/setup").contentType(MediaType.APPLICATION_JSON) // no CSRF token
                        .content("{\"username\":\"owner\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isForbidden());
        assertThat(userRepo.count()).isZero();
    }

    @Test
    @Order(4)
    void setupCreatesTheAdminAndLogsHimIn() throws Exception {
        MvcResult result = mvc.perform(post("/api/setup").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"Owner\",\"displayName\":\"The Owner\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.username").value("owner"))
                .andExpect(jsonPath("$.role").value("ADMIN"))
                .andReturn();

        // Logged in, but 2-step verification is required for admins: everything else waits for its setup
        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        mvc.perform(get("/api/me").session(session)).andExpect(jsonPath("$.role").value("ADMIN"));
        mvc.perform(get("/api/admin/users").session(session)).andExpect(status().isForbidden());
        mvc.perform(get("/admin").session(session)).andExpect(redirectedUrl("/account/security"));
        setUpTwoStep(session);
        mvc.perform(get("/api/admin/users").session(session)).andExpect(status().isOk());

        // The one-time migration of the old single-user data hears about the new admin
        AppUser admin = userRepo.findByUsername("owner").orElseThrow();
        assertThat(events.stream(FirstAdminCreatedEvent.class)).containsExactly(new FirstAdminCreatedEvent(admin.getId()));
        assertThat(users.admin().getId()).isEqualTo(admin.getId());
    }

    @Test
    @Order(5)
    void aSecondSetupIsRefusedAndTheSetupPageIsClosed() throws Exception {
        mvc.perform(post("/api/setup").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"intruder\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("The admin account already exists: log in instead"));

        mvc.perform(get("/setup")).andExpect(redirectedUrl("/login"));
        mvc.perform(get("/login")).andExpect(status().isOk()).andExpect(forwardedUrl("/login.html"));
        assertThat(userRepo.findByUsername("intruder")).isEmpty();
        assertThat(events.stream(FirstAdminCreatedEvent.class)).isEmpty();
    }

    @Test
    @Order(6)
    void theLastEnabledAdminAlwaysRemains() {
        // Arrange: the owner is the only admin; the acting account lost its admin rights in the meantime
        AppUser owner = userRepo.findByUsername("owner").orElseThrow();
        AppUser formerAdmin = new AppUser();
        formerAdmin.setUsername("former-admin");
        formerAdmin.setDisplayName("Former admin");
        formerAdmin.setRole(UserRole.VISITOR);
        formerAdmin.setCreatedAt(Instant.now());
        userRepo.save(formerAdmin);

        // Act + Assert
        assertThatThrownBy(() -> users.updateUser(formerAdmin.getId(), owner.getId(), UserRole.VISITOR, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("At least one enabled admin must remain");
        assertThatThrownBy(() -> users.updateUser(formerAdmin.getId(), owner.getId(), null, false))
                .hasMessage("At least one enabled admin must remain");
        AppUser unchanged = userRepo.findById(owner.getId()).orElseThrow();
        assertThat(unchanged.isAdmin()).isTrue();
        assertThat(unchanged.isEnabled()).isTrue();
    }
}
