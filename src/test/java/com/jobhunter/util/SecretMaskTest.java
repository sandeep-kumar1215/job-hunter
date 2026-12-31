package com.jobhunter.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;

import org.junit.jupiter.api.Test;

/**
 * SecretMask hides keys, tokens and passwords in text that is logged, saved as an error or shown, and leaves the rest
 * readable. Also checks the messages of Http and RefusalLog, which use it. Fake secrets are put together at run time,
 * so that this file holds nothing that looks like a real one (make-share-zip refuses such files).
 */
class SecretMaskTest {

    private static final String FAKE_BOT_TOKEN = "123456789:" + "A".repeat(35);
    private static final String BOT_ADDRESS = "https://api.telegram.org/bot" + FAKE_BOT_TOKEN + "/getUpdates?offset=7";

    @Test
    void aTelegramBotTokenInAnAddressBecomesBotStars() {
        String masked = SecretMask.mask(BOT_ADDRESS);

        assertThat(masked).isEqualTo("https://api.telegram.org/bot***/getUpdates?offset=7").doesNotContain(FAKE_BOT_TOKEN);
    }

    @Test
    void aBotTokenAnywhereInATextIsHidden() {
        assertThat(SecretMask.mask("Telegram refused " + FAKE_BOT_TOKEN + " today")).isEqualTo("Telegram refused *** today");
    }

    @Test
    void theValuesOfSecretQueryParametersAreHiddenAndTheOthersStay() {
        String adzuna = "https://api.adzuna.com/v1/api/jobs/in/search/1?app_id=abc123&app_key=" + "K".repeat(20) + "&what=java";

        assertThat(SecretMask.mask(adzuna))
                .isEqualTo("https://api.adzuna.com/v1/api/jobs/in/search/1?app_id=abc123&app_key=***&what=java");
    }

    @Test
    void everySecretParameterNameIsHiddenWhateverItsCase() {
        for (String name : new String[] {"key", "app_key", "api_key", "apikey", "token", "secret", "password", "code",
                "client_secret", "API_KEY", "Password", "access_token"}) {
            assertThat(SecretMask.mask("https://example.com/a?x=1&" + name + "=v4lue-123")).as(name)
                    .isEqualTo("https://example.com/a?x=1&" + name + "=***");
        }
    }

    @Test
    void aRequestLogLineKeepsItsPathButNotTheGoogleLoginCode() {
        String line = "127.0.0.1 - - [24/Dec/2026:10:04:00 +0530] \"GET /login/oauth2/code/google?state=st4te&code=4/0AbCd-EfG"
                + "&scope=email HTTP/1.1\" 302 - 12";

        assertThat(SecretMask.mask(line)).isEqualTo("127.0.0.1 - - [24/Dec/2026:10:04:00 +0530] "
                + "\"GET /login/oauth2/code/google?state=st4te&code=***&scope=email HTTP/1.1\" 302 - 12");
    }

    @Test
    void theJoobleKeyInTheAddressIsHidden() {
        assertThat(SecretMask.mask("HTTP 403 from https://jooble.org/api/abcd-1234-efgh")).isEqualTo("HTTP 403 from https://jooble.org/api/***");
    }

    @Test
    void aPasswordInsideAnAddressIsHidden() {
        assertThat(SecretMask.mask("jdbc:postgresql://jobhunter:pa55word@localhost:5432/jobhunter"))
                .isEqualTo("jdbc:postgresql://***@localhost:5432/jobhunter");
    }

    @Test
    void harmlessTextEmptyValuesAndNullStayAsTheyAre() {
        String harmless = "HTTP 404 from https://example.com:8443/jobs/12?page=2 at 24/Dec/2026:10:04:00";

        assertThat(SecretMask.mask(harmless)).isEqualTo(harmless);
        assertThat(SecretMask.mask("https://example.com/?code=&page=2")).isEqualTo("https://example.com/?code=&page=2");
        assertThat(SecretMask.mask((String) null)).isNull();
        assertThat(SecretMask.mask("")).isEmpty();
    }

    @Test
    void anExceptionIsShownWithItsClassAndAMaskedMessage() {
        IOException e = new IOException("failed: " + BOT_ADDRESS);

        assertThat(SecretMask.mask(e)).isEqualTo("java.io.IOException: failed: https://api.telegram.org/bot***/getUpdates?offset=7");
    }

    @Test
    void httpMessagesNeverShowTheTokenOrTheQuery() {
        assertThat(Http.shorten(BOT_ADDRESS)).isEqualTo("https://api.telegram.org/bot***/getUpdates");
        assertThat(new Http.HttpStatusException(401, BOT_ADDRESS).getMessage()).isEqualTo("HTTP 401 from https://api.telegram.org/bot***/getUpdates");
    }

    @Test
    void aMalformedAddressIsRefusedWithoutRepeatingItsSecrets() {
        // a space is not allowed in an address: the JDK's own message would repeat the whole address
        String malformed = "https://api.telegram.org/bot" + FAKE_BOT_TOKEN + "/send Message?token=" + "T".repeat(12);

        assertThatThrownBy(() -> Http.get(malformed))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Not a valid web address")
                .hasMessageNotContaining(FAKE_BOT_TOKEN)
                .hasMessageNotContaining("T".repeat(12));
    }

    @Test
    void theRefusalLogHidesSecretsInPathsAndMessages() {
        assertThat(RefusalLog.oneLine("Could not read that feed: https://example.com/rss?token=t0ken-value"))
                .isEqualTo("Could not read that feed: https://example.com/rss?token=***");
    }
}
