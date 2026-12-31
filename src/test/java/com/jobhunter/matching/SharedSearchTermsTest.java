package com.jobhunter.matching;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import com.jobhunter.TestProps;
import com.jobhunter.model.ProfileSetting;
import com.jobhunter.model.Skill;
import com.jobhunter.repo.ProfileSettingRepository;
import com.jobhunter.repo.SkillRepository;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserService;
import com.jobhunter.security.CurrentUser;
import com.jobhunter.security.UserRole;
import com.jobhunter.service.ProfileService;
import com.jobhunter.service.ProfileService.PreferencesInput;
import com.jobhunter.util.Text;

/**
 * The refresh searches with the admin's own words first, then with the target roles and skills that most users
 * share (at most ProfileService.MAX_SHARED_TERMS more), so the catalogue also fills up for visitors in other fields.
 * No Spring and no database: the repositories hand ProfileService the accounts, profiles and skills below.
 */
class SharedSearchTermsTest {

    private final SkillRepository skills = mock(SkillRepository.class);
    private final ProfileSettingRepository settings = mock(ProfileSettingRepository.class);
    private final AppUserService users = mock(AppUserService.class);
    private final ProfileService profile = new ProfileService(skills, settings, TestProps.load(), mock(CurrentUser.class),
            users, mock(ApplicationEventPublisher.class));
    private final List<AppUser> accounts = new ArrayList<>();
    private final Map<Long, ProfileSetting> profiles = new HashMap<>();
    private final Map<Long, List<Skill>> skillsByUser = new HashMap<>();
    private long nextId = 1;

    @BeforeEach
    void setUp() {
        when(users.listUsers()).thenAnswer(call -> accounts);
        when(users.findById(anyLong())).thenAnswer(call -> accounts.stream().filter(u -> u.getId().equals(call.getArgument(0))).findFirst());
        when(settings.findAll()).thenAnswer(call -> new ArrayList<>(profiles.values()));
        when(settings.findById(anyLong())).thenAnswer(call -> Optional.ofNullable(profiles.get(call.<Long>getArgument(0))));
        when(settings.save(any())).thenAnswer(call -> {
            ProfileSetting saved = call.getArgument(0);
            profiles.put(saved.getUserId(), saved);
            return saved;
        });
        when(skills.findAll()).thenAnswer(call -> skillsByUser.values().stream().flatMap(List::stream).toList());
        when(skills.findByUserIdOrderByWeightDescNameAsc(anyLong()))
                .thenAnswer(call -> skillsByUser.getOrDefault(call.<Long>getArgument(0), List.of()));
    }

    // ------------------------------------------------------------------ the accounts

    private AppUser account(UserRole role) {
        AppUser u = new AppUser();
        u.setId(nextId++);
        u.setUsername("user" + u.getId());
        u.setRole(role);
        u.setEnabled(true);
        accounts.add(u);
        if (role == UserRole.ADMIN) when(users.admin()).thenReturn(u);
        return u;
    }

    /** A visitor whose "What jobs do you want?" lists these target roles. */
    private AppUser visitorWanting(String targetRoles) {
        AppUser u = account(UserRole.VISITOR);
        ProfileSetting ps = new ProfileSetting(u.getId());
        ps.setTargetRoles(targetRoles);
        profiles.put(u.getId(), ps);
        return u;
    }

    /** Gives the user a skill that is also a search word ("Java" searches "Java developer"). */
    private void searchSkill(AppUser u, String name) {
        Skill s = new Skill();
        s.setUserId(u.getId());
        s.setName(name);
        s.setKeyName(Text.norm(name));
        s.setSearchable(true);
        skillsByUser.computeIfAbsent(u.getId(), id -> new ArrayList<>()).add(s);
    }

    // ------------------------------------------------------------------ the tests

    @Test
    void theRefreshSearchesTheAdminsWordsFirstThenTheRolesMostUsersShare() {
        searchSkill(account(UserRole.ADMIN), "Java");
        visitorWanting("Accountant");
        visitorWanting("Staff Nurse, Data Analyst");
        visitorWanting("Data Analyst");
        visitorWanting("data analyst, Staff Nurse");
        searchSkill(account(UserRole.VISITOR), "Python");   // no target roles: his search skills count

        List<String> terms = profile.searchTerms();

        assertThat(terms).containsExactly("Java developer", "Data Analyst", "Staff Nurse", "Accountant", "Python developer");
    }

    @Test
    void theSharedWordsAreBoundedToTheMostCommonOnes() {
        searchSkill(account(UserRole.ADMIN), "Java");
        for (int i = 1; i <= 20; i++) visitorWanting(String.format("Role %02d", i));
        visitorWanting("Data Analyst");
        visitorWanting("Data Analyst");

        List<String> terms = profile.searchTerms();

        assertThat(terms).hasSize(1 + ProfileService.MAX_SHARED_TERMS);
        assertThat(terms.get(0)).isEqualTo("Java developer");
        assertThat(terms.get(1)).isEqualTo("Data Analyst");   // two users share it: first after the admin's words
        assertThat(terms).contains("Role 01", "Role 14").doesNotContain("Role 15", "Role 20");
    }

    @Test
    void theRolesOfADisabledAccountAreNotSearched() {
        searchSkill(account(UserRole.ADMIN), "Java");
        visitorWanting("Pilot").setEnabled(false);

        assertThat(profile.searchTerms()).doesNotContain("Pilot");
    }

    @Test
    void newPreferencesAreSearchedAtTheNextRefreshWithoutWaitingForTheCache() {
        searchSkill(account(UserRole.ADMIN), "Java");
        AppUser chef = account(UserRole.VISITOR);
        assertThat(profile.searchTerms()).doesNotContain("Chef");   // counted (and kept for a few minutes)

        profile.updatePreferences(chef.getId(), new PreferencesInput("Chef", null, null, null, null));

        assertThat(profile.searchTerms()).contains("Chef");
    }

    @Test
    void aVisitorsOwnSearchWordsAreHisTargetRolesNotHisSkills() {
        AppUser analyst = visitorWanting("Data Analyst, Business Analyst");
        searchSkill(analyst, "Excel");

        assertThat(profile.searchTerms(analyst.getId())).containsExactly("Data Analyst", "Business Analyst");
    }

    @Test
    void beforeTheFirstAccountTheRefreshSearchesApplicationYmlsWords() {
        assertThat(profile.searchTerms()).isEqualTo(TestProps.load().getSearchTerms());
    }
}
