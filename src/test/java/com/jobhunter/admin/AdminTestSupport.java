package com.jobhunter.admin;

import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jobhunter.contacts.TestUsers;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.AppUserService;

/**
 * Shared set-up for the admin and search-backlog tests: the whole app on its own in-memory database, without the
 * real config, without a scheduled refresh and without a research workbook; MockMvc with the security filters; the
 * first admin and visitors by name. The test classes share one Spring context (same settings), so a test cleans
 * the tables it counts and puts back the settings it changes.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:admin-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml (keys, passwords) in tests
        "jobhunter.refresh-cron=-",            // no scheduled refresh unless a test plans one (far in the future)
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "jobhunter.research.downloads-file=",
        "jobhunter.research.file=target/admin-test/no-workbook.xlsx",
        "logging.file.name="
})
public abstract class AdminTestSupport {

    @Autowired protected WebApplicationContext context;
    @Autowired protected AppUserService users;
    @Autowired protected AppUserRepository userRepo;
    protected MockMvc mvc;
    protected AppUser admin;

    @BeforeEach
    protected void setUpMockMvcAndAdmin() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        admin = TestUsers.admin(users);
    }

    /** A visitor account with this user name (made the first time). */
    protected AppUser visitor(String username) {
        return TestUsers.visitor(users, userRepo, username);
    }

    /** MockMvc: the request runs as this user, as after a real login. */
    protected static RequestPostProcessor as(AppUser user) {
        return TestUsers.as(user);
    }
}
