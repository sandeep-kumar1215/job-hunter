package com.jobhunter.userdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.jobhunter.model.Skill;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;
import com.jobhunter.service.ProfileService;
import com.jobhunter.service.ProfileService.SkillInput;

/**
 * Every skill of a user is checked against every job when his list is scored, and anybody can sign up: so one user's
 * list has a limit, otherwise a single account could keep every processor core busy.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:userdata-test;DB_CLOSE_DELAY=-1",
        "spring.config.import=",               // never read the real config/local.yml in tests
        "jobhunter.refresh-cron=-",
        "jobhunter.refresh-on-startup=false",
        "jobhunter.first-run-refresh=false",
        "logging.file.name=",
        "jobhunter.research.downloads-file="
})
class SkillLimitTest {

    @Autowired AppUserRepository userRepo;
    @Autowired ProfileService profile;

    private static SkillInput skill(String name, int weight) {
        return new SkillInput(name, weight, false, false, null);
    }

    @Test
    void aUserCannotAddMoreSkillsThanTheLimitButCanStillChangeOne() {
        // Arrange: a visitor who already has the most skills allowed
        AppUser collector = TestData.account(userRepo, UserRole.VISITOR, "collector");
        for (int i = 0; i < ProfileService.MAX_SKILLS; i++) profile.add(collector.getId(), skill("Skill " + i, 5));

        // Act + Assert: one more is refused with a message that says what to do ...
        assertThatThrownBy(() -> profile.add(collector.getId(), skill("One Too Many", 5)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("remove one");
        // ... while the same name again changes the skill he has
        Skill changed = profile.add(collector.getId(), skill("Skill 0", 20));
        assertThat(changed.getWeight()).isEqualTo(20);
        assertThat(profile.list(collector.getId())).hasSize(ProfileService.MAX_SKILLS);
    }
}
