package com.jobhunter.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.jobhunter.admin.AdminTestSupport;
import com.jobhunter.model.MailAccount;
import com.jobhunter.repo.MailAccountRepository;
import com.jobhunter.service.MailAccountService;
import com.jobhunter.service.SettingsStore;
import com.jobhunter.source.community.TelegramBotSource;

/**
 * Saved passwords and tokens never leave the server: the API says that one is saved, never what it is, and an error
 * text that names a key shows it masked. Fake secrets are put together at run time, and nothing here goes online.
 */
class SecretsStayOnTheServerTest extends AdminTestSupport {

    /** The setting the bot token is saved in (TelegramBotSource.TOKEN). */
    private static final String TOKEN_SETTING = "telegram.bot.token";
    private static final String FAKE_BOT_TOKEN = "123456789:" + "B".repeat(35);
    private static final String APP_PASSWORD = "app-password-" + "x".repeat(6);

    @Autowired MailAccountService mail;
    @Autowired MailAccountRepository mailboxes;
    @Autowired SettingsStore settings;
    @Autowired TelegramBotSource bot;

    @Test
    void theMailboxListSaysAPasswordIsSavedButNeverShowsIt() throws Exception {
        MailAccount box = newMailbox();
        try {
            String body = mailboxList();

            assertThat(body).contains("\"hasPassword\":true").doesNotContain(APP_PASSWORD).doesNotContain(box.getPasswordEnc());
            assertThat(box.getPasswordEnc()).startsWith("v1:").doesNotContain(APP_PASSWORD);   // saved encrypted
        } finally {
            mail.delete(box.getId());
        }
    }

    @Test
    void aSavedMailboxErrorIsShownWithItsSecretsMasked() throws Exception {
        MailAccount box = newMailbox();
        box.setLastError("Failed: https://imap.example.com/check?token=" + "t".repeat(10));
        mailboxes.save(box);
        try {
            String body = mailboxList();

            assertThat(body).contains("token=***").doesNotContain("t".repeat(10));
        } finally {
            mail.delete(box.getId());
        }
    }

    @Test
    void theChannelsTabSaysTheBotIsConnectedButNeverShowsItsToken() throws Exception {
        String body;
        String saved;
        // While this test holds the bot's lock, a scheduled poll waits: the fake token never reaches Telegram
        synchronized (bot) {
            settings.setSecret(TOKEN_SETTING, FAKE_BOT_TOKEN);
            try {
                body = mvc.perform(get("/api/channels").with(as(admin))).andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString();
                saved = settings.get(TOKEN_SETTING).orElseThrow();
            } finally {
                settings.set(TOKEN_SETTING, null);
            }
        }

        assertThat(body).contains("\"configured\":true").doesNotContain(FAKE_BOT_TOKEN).doesNotContain(saved);
        assertThat(saved).startsWith("v1:").doesNotContain(FAKE_BOT_TOKEN);   // saved encrypted
    }

    /** A switched-off mailbox (never checked during the test), made the way the Mailboxes tab makes one. */
    private MailAccount newMailbox() {
        return mail.create(admin.getId(), new MailAccountService.AccountInput("Jobs", "gmail", null, null,
                "secrets-test@example.com", APP_PASSWORD, null, null, false, null, null, null));
    }

    private String mailboxList() throws Exception {
        return mvc.perform(get("/api/mail/accounts").with(as(admin))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }
}
