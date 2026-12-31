package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.util.PrivateFolder;

/**
 * An online server's first start (SetupCode): before the admin exists, /api/setup needs the one-time code from the
 * server's log. Without it, or with a wrong one, nobody becomes admin; with it the admin is made and the code is gone.
 * Its own empty database.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:online-setup-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",
        "jobhunter.setup-code=on",
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",
        "jobhunter.research.file=target/test-research/company-lists.xlsx",
        "logging.file.name="
})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OnlineSetupCodeTest {

    private static final String PASSWORD = "owner-password-online-1";

    @Autowired WebApplicationContext context;
    @Autowired AppUserService users;
    MockMvc mvc;

    @BeforeEach
    void setUpMockMvc() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    private String setupBody(String code) {
        return "{\"username\":\"owner\",\"displayName\":\"Owner\",\"password\":\"" + PASSWORD + "\",\"setupCode\":"
                + (code == null ? "null" : "\"" + code + "\"") + "}";
    }

    @Test
    @Order(1)
    void withoutTheCodeOrWithAWrongOneNobodyBecomesAdmin() throws Exception {
        mvc.perform(get("/api/auth/options")).andExpect(status().isOk())
                .andExpect(jsonPath("$.setupCodeRequired").value(true));
        mvc.perform(post("/api/setup").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(setupBody(null)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(AuthController.WRONG_SETUP_CODE));
        mvc.perform(post("/api/setup").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(setupBody("AAAA-BBBB-CCCC-DDDD")))
                .andExpect(status().isForbidden());
        assertThat(users.isSetupDone()).isFalse();
    }

    @Test
    @Order(2)
    void theCodeFromThePrivateFolderCreatesTheAdminAndIsThenGone() throws Exception {
        Path file = PrivateFolder.home().resolve(SetupCode.FILE_NAME);
        String code = Files.readString(file).trim().toLowerCase();          // typed in small letters: still fine

        mvc.perform(post("/api/setup").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(setupBody(code)))
                .andExpect(status().isCreated());

        assertThat(users.isSetupDone()).isTrue();
        assertThat(file).doesNotExist();
        mvc.perform(get("/api/auth/options")).andExpect(jsonPath("$.setupCodeRequired").value(false));
    }

    @Test
    @Order(3)
    void aLaptopThatOnlyAnswersItselfNeedsNoCodeAnOpenServerDoes() {
        assertThat(SetupCode.isRequired("auto", "127.0.0.1")).isFalse();
        assertThat(SetupCode.isRequired("auto", "localhost")).isFalse();
        assertThat(SetupCode.isRequired("auto", "0.0.0.0")).isTrue();
        assertThat(SetupCode.isRequired("auto", "")).isTrue();              // no address: every interface
        assertThat(SetupCode.isRequired("off", "0.0.0.0")).isFalse();
        assertThat(SetupCode.isRequired("on", "127.0.0.1")).isTrue();
    }
}
