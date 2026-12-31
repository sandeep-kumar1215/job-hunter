package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import com.jobhunter.security.protection.AccountStatusMigration;
import com.jobhunter.security.protection.PasswordPolicy;

/**
 * The accounts that existed before today's protection keep working: the password rules apply only when a password
 * is set or changed, and the new status column starts as ACTIVE for every existing account (DISABLED only for the
 * ones the admin had disabled, AccountStatusMigration).
 */
class ExistingAccountsTest extends SecurityTestSupport {

    /** Allowed before today: 8 characters, and on the common-password list. */
    private static final String OLD_SHORT_PASSWORD = "sunshine";

    @Autowired JdbcTemplate jdbc;
    @Autowired AccountStatusMigration statusMigration;

    /** A row as the app stored it before the status column existed (the column is left to its default). */
    private String insertOldAccount(boolean enabled) {
        String username = "old-" + System.nanoTime() % 1000000;
        jdbc.update("insert into app_user (username, password_hash, display_name, role, enabled, created_at) "
                        + "values (?, ?, ?, 'VISITOR', ?, ?)",
                username, new BCryptPasswordEncoder().encode(OLD_SHORT_PASSWORD), "Old Account", enabled,
                Timestamp.from(Instant.now()));
        return username;
    }

    @Test
    void anExistingEightCharacterPasswordStillSignsIn() throws Exception {
        assertThat(PasswordPolicy.problemWith(OLD_SHORT_PASSWORD)).as("too short for a new password").isNotNull();
        String username = insertOldAccount(true);

        mvc.perform(formLogin("/login").user(username).password(OLD_SHORT_PASSWORD)).andExpect(authenticated());
    }

    @Test
    void theRulesApplyWhenTheOldPasswordIsChanged() throws Exception {
        AppUser old = userRepo.findByUsername(insertOldAccount(true)).orElseThrow();

        mvc.perform(post("/api/account/password").with(loggedInAs(old)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + OLD_SHORT_PASSWORD + "\",\"newPassword\":\"password1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(PasswordPolicy.TOO_SHORT));
    }

    @Test
    void existingAccountsStayActiveAndOnlyTheDisabledOnesBecomeDisabled() {
        String active = insertOldAccount(true);
        String disabled = insertOldAccount(false);

        statusMigration.moveDisabledFlagToStatus();   // runs at every start

        assertThat(userRepo.findByUsername(active).orElseThrow().getStatus()).isEqualTo(AccountStatus.ACTIVE);
        AppUser wasDisabled = userRepo.findByUsername(disabled).orElseThrow();
        assertThat(wasDisabled.getStatus()).isEqualTo(AccountStatus.DISABLED);
        assertThat(wasDisabled.isEnabled()).isFalse();
    }
}
