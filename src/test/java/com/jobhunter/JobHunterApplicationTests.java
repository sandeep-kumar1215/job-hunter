package com.jobhunter;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.jobhunter.service.ProfileService;
import com.jobhunter.service.RefreshService;

/** Starts the whole app on a throw-away in-memory database: checks that every part is wired together. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:jobhunter-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml (keys, passwords) in tests
        "jobhunter.refresh-cron=-",            // no scheduled refresh during tests
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",  // tests never read the user's Downloads folder
        "jobhunter.research.file=target/test-research/company-lists.xlsx",
        "logging.file.name="
})
class JobHunterApplicationTests {

    @Autowired
    RefreshService refresh;

    @Autowired
    ProfileService profile;

    @Test
    void contextLoads() {
        assertThat(refresh.sources()).extracting(com.jobhunter.source.JobSource::name)
                .contains("company-feeds", "email-alerts", "rss-feeds", "telegram-bot", "remotive", "hn-hiring")
                .doesNotContain("telegram"); // public channels are not read automatically (Telegram's terms)
        assertThat(profile.list()).isNotEmpty();              // skills seeded from application.yml
        assertThat(profile.searchTerms()).isNotEmpty();
    }
}
