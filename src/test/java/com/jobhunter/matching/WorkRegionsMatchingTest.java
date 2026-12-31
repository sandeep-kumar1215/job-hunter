package com.jobhunter.matching;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.jobhunter.TestProps;
import com.jobhunter.model.ProfileSetting;
import com.jobhunter.model.Skill;
import com.jobhunter.repo.ProfileSettingRepository;
import com.jobhunter.repo.SkillRepository;
import com.jobhunter.service.MatchService;
import com.jobhunter.source.RawJob;
import com.jobhunter.userdata.CityNames;

/**
 * "Where I want to work": a job abroad can be one of a user's matches only when he picked its region (Europe, USA,
 * Middle East, Japan, ...); for everybody else it stays out of the matches as before. The score never changes, so the
 * admin and every user without regions score every job exactly as before (AdminScoresUnchangedTest). India's places
 * include the cities of the Location filter.
 */
class WorkRegionsMatchingTest {

    private static final Long INDIA_ONLY = 1L;
    private static final Long WANTS_EUROPE = 2L;

    @AfterEach
    void defaultCitiesAgain() {
        CityNames.use(null);
    }

    private static Skill java(Long userId) {
        Skill s = new Skill();
        s.setUserId(userId);
        s.setName("Java");
        s.setKeyName("java");
        s.setWeight(15);
        s.setCore(true);
        return s;
    }

    /** Two Java developers: one who wants India only (no regions saved), one who also wants Europe. */
    private static MatchService matcher() {
        SkillRepository skills = mock(SkillRepository.class);
        ProfileSettingRepository settings = mock(ProfileSettingRepository.class);
        when(skills.findByUserIdOrderByWeightDescNameAsc(INDIA_ONLY)).thenReturn(List.of(java(INDIA_ONLY)));
        when(skills.findByUserIdOrderByWeightDescNameAsc(WANTS_EUROPE)).thenReturn(List.of(java(WANTS_EUROPE)));
        ProfileSetting europe = new ProfileSetting(WANTS_EUROPE);
        europe.setWantedRegions("europe");
        when(settings.findById(INDIA_ONLY)).thenReturn(Optional.of(new ProfileSetting(INDIA_ONLY)));
        when(settings.findById(WANTS_EUROPE)).thenReturn(Optional.of(europe));
        return new MatchService(TestProps.load(), skills, settings);
    }

    private static RawJob job(String title, String location) {
        return RawJob.of("greenhouse").company("Acme").title(title).location(location)
                .description("Java, Spring Boot, 2-4 years of experience").url("https://boards.example.com/acme/jobs/1").build();
    }

    @Test
    void aJobInARegionHeWantsCanBeAMatchAndElsewhereItCannot() {
        MatchService matcher = matcher();

        MatchService.Match berlinForEurope = matcher.evaluateFor(WANTS_EUROPE, job("Java Developer", "Berlin, Germany"));
        MatchService.Match berlinForIndia = matcher.evaluateFor(INDIA_ONLY, job("Java Developer", "Berlin, Germany"));
        MatchService.Match tokyoForEurope = matcher.evaluateFor(WANTS_EUROPE, job("Java Developer", "Tokyo, Japan"));

        assertThat(berlinForEurope.region()).isEqualTo("europe");
        assertThat(berlinForEurope.keep()).isTrue();
        assertThat(berlinForIndia.keep()).isFalse();
        assertThat(tokyoForEurope.region()).isEqualTo("japan");
        assertThat(tokyoForEurope.keep()).isFalse();
    }

    @Test
    void theRegionsNeverChangeAScore() {
        MatchService matcher = matcher();

        for (String place : List.of("Berlin, Germany", "Tokyo, Japan", "Pune", "Remote (US only)", "")) {
            int forEurope = matcher.evaluateFor(WANTS_EUROPE, job("Java Developer", place)).score();
            int forIndia = matcher.evaluateFor(INDIA_ONLY, job("Java Developer", place)).score();
            assertThat(forEurope).as(place).isEqualTo(forIndia);
        }
    }

    @Test
    void jobsInIndiaAreMatchesForBothAsBefore() {
        MatchService matcher = matcher();

        assertThat(matcher.evaluateFor(INDIA_ONLY, job("Java Developer", "Pune")).keep()).isTrue();
        assertThat(matcher.evaluateFor(WANTS_EUROPE, job("Java Developer", "Pune")).keep()).isTrue();
        assertThat(matcher.evaluateFor(WANTS_EUROPE, job("Java Developer", "Pune")).region()).isNull();
    }

    @Test
    void aCityTheAdminAddsToTheLocationFilterIsInIndia() {
        MatchService matcher = new MatchService(TestProps.load());
        assertThat(matcher.evaluate(job("Java Developer", "Kanpur")).overseas()).isTrue();   // not an Indian place yet

        CityNames.use(CityNames.parse(CityNames.DEFAULT_LINES + "\nKanpur = Cawnpore"));

        assertThat(matcher.evaluate(job("Java Developer", "Kanpur")).overseas()).isFalse();
        assertThat(matcher.evaluate(job("Java Developer", "Cawnpore")).india()).isTrue();
    }

    @Test
    void aCityThatIsAPlaceOfARegionStaysInItsRegion() {
        MatchService matcher = new MatchService(TestProps.load());

        CityNames.use(CityNames.parse(CityNames.DEFAULT_LINES + "\nDubai"));

        MatchService.Match dubai = matcher.evaluate(job("Java Developer", "Dubai"));
        assertThat(dubai.overseas()).isTrue();
        assertThat(dubai.region()).isEqualTo("middle-east");
    }
}
