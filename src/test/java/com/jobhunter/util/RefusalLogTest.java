package com.jobhunter.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.security.AppUser;

/**
 * The log explains refusals: a 400 or 403 the app answers writes "Refused METHOD /path (status): message", and a
 * failed login writes the user name and the reason, never the password.
 */
@ExtendWith(OutputCaptureExtension.class)
class RefusalLogTest extends AdminTestSupport {

    @Test
    void aRefusedRequestWritesItsMethodPathStatusAndReason(CapturedOutput output) throws Exception {
        // Act: a backlog threshold of 0 is refused (the form allows 1 to 100)
        mvc.perform(put("/api/admin/settings").with(as(admin)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"backlogMinResults\":0}"))
                .andExpect(status().isBadRequest());

        // Assert
        assertThat(output).contains("Refused PUT /api/admin/settings (400): ");
    }

    @Test
    void aVisitorRefusedAnAdminAddressIsWrittenToo(CapturedOutput output) throws Exception {
        AppUser visitor = visitor("refusal-visitor");

        mvc.perform(get("/api/admin/users").with(as(visitor))).andExpect(status().isForbidden());

        assertThat(output).contains("Refused GET /api/admin/users (403): You are not allowed to do this");
    }

    @Test
    void aFailedLoginWritesTheUserNameButNeverThePassword(CapturedOutput output) throws Exception {
        mvc.perform(formLogin("/login").user(admin.getUsername()).password("wrong-password-123"));

        assertThat(output).contains("Refused login for user name \"" + admin.getUsername() + "\": Bad credentials")
                .doesNotContain("wrong-password-123");
    }

    @Test
    void aLineBreakInAPathOrMessageCannotFakeASecondLogLine() {
        assertThat(RefusalLog.oneLine("bad input\r\nRefused GET /fake (403)")).isEqualTo("bad input  Refused GET /fake (403)");
        assertThat(RefusalLog.oneLine(null)).isEmpty();
    }
}
