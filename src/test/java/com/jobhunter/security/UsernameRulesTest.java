package com.jobhunter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Usernames can never look like somebody else's (only a-z 0-9 . _ - are stored), and passwords never show up
 * in a printed request object (log lines). The sign-up form makes the username from the e-mail (SignUpTest);
 * these rules hold for every username, e.g. the admin's on the setup page.
 */
class UsernameRulesTest extends SecurityTestSupport {

    private static final String KELVIN_SIGN = "\u212A";        // looks like K; Java lower-cases it to a plain "k"
    private static final String CYRILLIC_SMALL_A = "\u0430";   // looks like a Latin "a"

    @BeforeEach
    void anAdminExists() {
        newAccount(UserRole.ADMIN); // accounts other than the first admin need the setup to be done
    }

    private AppUser register(String username) {
        return users.registerVisitor(username, null, null, PASSWORD);
    }

    private static String unique(String prefix) {
        return prefix + System.nanoTime() % 1000000;
    }

    @Test
    void capitalsAndOuterSpacesGiveTheSameUsername() {
        String username = unique("karan-");
        register(username);

        assertThatThrownBy(() -> register("  " + username.toUpperCase() + " "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("The username \"" + username + "\" is taken");
    }

    @Test
    void aLookAlikeLetterCannotCopyAnExistingUsername() {
        String username = unique("kiran-");
        register(username);

        // The Kelvin sign becomes a plain "k", so the copy is the same name and is refused as taken
        assertThatThrownBy(() -> register(KELVIN_SIGN + username.substring(1)))
                .hasMessageStartingWith("The username \"" + username + "\" is taken");
        // A Cyrillic letter is not allowed at all
        assertThatThrownBy(() -> register("k" + CYRILLIC_SMALL_A + username.substring(2)))
                .hasMessageStartingWith("Username must be 3-40 characters");
    }

    @ParameterizedTest
    @ValueSource(strings = {"two words", "\u00e9mile", "ab", "name@example.com"})
    void aUsernameWithOtherCharactersOrTooShortIsRefused(String username) {
        assertThatThrownBy(() -> register(username))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("Username must be 3-40 characters");
    }

    @Test
    void aUsernameMayHave40CharactersButNot41() {
        String number = unique("-");
        String forty = "x".repeat(AppUserService.MAX_USERNAME_LENGTH - number.length()) + number;

        assertThat(register(forty).getUsername()).isEqualTo(forty);
        assertThatThrownBy(() -> register(forty + "y")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void printedRequestsNeverShowThePassword() {
        // Spring MVC's debug logging prints request objects; a record prints every field unless told otherwise
        String password = "my-secret-password-1";

        String signUp = new AuthController.RegisterRequest("Priya", "priya@example.com", password, true, "", "puzzle",
                "42", "invite-secret").toString();
        String setup = new AuthController.SetupRequest("owner", "Owner", password, "ABCD-EFGH-JKMN-PQRS").toString();

        assertThat(signUp).doesNotContain(password).doesNotContain("invite-secret").contains("priya@example.com");
        assertThat(setup).doesNotContain(password).doesNotContain("ABCD-EFGH").contains("owner");
    }
}
