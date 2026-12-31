package com.jobhunter.source.community;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Feeds that would read a Telegram channel are refused when added and skipped when old rows still exist. */
class TelegramFeedUrlTest {

    @Test
    void telegramChannelFeedsAreRecognised() {
        assertThat(TelegramSource.isTelegramFeedUrl("https://t.me/s/java_jobs_india")).isTrue();
        assertThat(TelegramSource.isTelegramFeedUrl("https://telegram.me/java_jobs_india")).isTrue();
        assertThat(TelegramSource.isTelegramFeedUrl("https://telegram.dog/s/jobs")).isTrue();
        assertThat(TelegramSource.isTelegramFeedUrl("HTTPS://T.ME/jobs")).isTrue();
        assertThat(TelegramSource.isTelegramFeedUrl("https://rsshub.app/telegram/channel/java_jobs_india")).isTrue();
    }

    @Test
    void ordinaryFeedsAreNot() {
        assertThat(TelegramSource.isTelegramFeedUrl("https://weworkremotely.com/remote-jobs.rss")).isFalse();
        assertThat(TelegramSource.isTelegramFeedUrl("https://hasjob.co/feed")).isFalse();
        assertThat(TelegramSource.isTelegramFeedUrl("https://www.google.com/alerts/feeds/123/456")).isFalse();
        assertThat(TelegramSource.isTelegramFeedUrl("https://example.com/meet.me/feed")).isFalse();
        assertThat(TelegramSource.isTelegramFeedUrl(null)).isFalse();
    }
}
