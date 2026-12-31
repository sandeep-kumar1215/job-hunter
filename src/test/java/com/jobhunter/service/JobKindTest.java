package com.jobhunter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.jobhunter.TestProps;
import com.jobhunter.model.ProfileSetting.JobType;
import com.jobhunter.service.Regions.Region;
import com.jobhunter.source.RawJob;

/**
 * What kind of job a posting is (JobKind): the admin's region abroad (Regions, RegionClassifier), the years it asks
 * for (ExperienceClassifier) and its type (JobTypeClassifier), from realistic titles, places and texts, with the
 * default regions (Europe, USA, Middle East, Japan). Where a job is at all (India, abroad, unknown) MatchService
 * decides first, as when a job is stored.
 */
class JobKindTest {

    private final MatchService matcher = new MatchService(TestProps.load());

    /** The kind the catalogue gives a posting, as IngestService works it out. */
    private JobKind kindOf(String title, String location, String description) {
        boolean remote = location != null && location.toLowerCase().contains("remote");
        RawJob r = RawJob.of("greenhouse").company("Acme").title(title).location(location).description(description)
                .url("https://boards.example.com/acme/jobs/" + Math.abs((title + location).hashCode())).remote(remote).build();
        return JobKind.of(r, matcher.evaluate(r));
    }

    @ParameterizedTest(name = "{0} | {1}")
    @CsvSource(delimiter = '|', nullValues = "-", textBlock = """
            # title                                  | location                         | text                                              | region      | min | max | type
            Software Engineering Intern - Tokyo      | Tokyo, Japan                     | -                                                 | japan       | 0   | 0   | INTERNSHIP
            Graduate Analyst, Dubai                  | Dubai, United Arab Emirates      | -                                                 | middle-east | 0   | 1   | FULL_TIME
            SDE-1 (0-2 years) Bengaluru              | Bengaluru, India                 | -                                                 | -           | 0   | 2   | FULL_TIME
            Senior Backend Engineer, Berlin (Hybrid) | Berlin, Germany (Hybrid)         | -                                                 | europe      | 4   | -   | FULL_TIME
            Contract Java Developer - Remote US      | Remote US                        | -                                                 | usa         | -   | -   | CONTRACT
            Data Science Intern                      | London, UK                       | -                                                 | europe      | 0   | 0   | INTERNSHIP
            Summer Analyst 2026                      | New York, NY                     | -                                                 | usa         | 0   | 0   | INTERNSHIP
            Software Engineer, New Grad              | San Francisco, CA                | -                                                 | usa         | 0   | 1   | FULL_TIME
            Junior Frontend Developer                | Amsterdam, Netherlands           | -                                                 | europe      | 0   | 2   | FULL_TIME
            Werkstudent Software Development (m/w/d) | München, Germany                 | -                                                 | europe      | 0   | 1   | PART_TIME
            Part-time Customer Support Associate     | Dublin, Ireland                  | -                                                 | europe      | -   | -   | PART_TIME
            Lead Data Engineer                       | Riyadh, Saudi Arabia             | -                                                 | middle-east | 6   | -   | FULL_TIME
            Principal Software Engineer              | Seattle, WA                      | -                                                 | usa         | 10  | -   | FULL_TIME
            Engineering Manager                      | Zürich, Switzerland              | -                                                 | europe      | 5   | -   | FULL_TIME
            Java Developer                           | Pune, India                      | 3+ years of experience in Java                    | -           | 3   | -   | FULL_TIME
            Python Developer (2-4 Yrs)               | Hyderabad                        | -                                                 | -           | 2   | 4   | FULL_TIME
            Trainee Accountant                       | Mumbai                           | -                                                 | -           | 0   | 0   | INTERNSHIP
            Graduate Engineer Trainee - Mechanical   | Chennai                          | -                                                 | -           | 0   | 1   | FULL_TIME
            Management Trainee                       | Gurugram                         | -                                                 | -           | 0   | 1   | FULL_TIME
            Apprentice - IT Support                  | Manchester, United Kingdom       | -                                                 | europe      | 0   | 0   | INTERNSHIP
            Co-op Student, Software                  | Remote                           | -                                                 | -           | 0   | 0   | INTERNSHIP
            Marketing Intern                         | Doha, Qatar                      | -                                                 | middle-east | 0   | 0   | INTERNSHIP
            Freelance Content Writer                 | Remote (worldwide)               | -                                                 | -           | -   | -   | CONTRACT
            Temporary Office Assistant               | Kuwait City, Kuwait              | -                                                 | middle-east | -   | -   | CONTRACT
            Software Engineer II                     | Austin, TX                       | -                                                 | usa         | 2   | 5   | FULL_TIME
            Staff Software Engineer                  | Tokyo                            | -                                                 | japan       | 8   | -   | FULL_TIME
            SDE III                                  | Bengaluru                        | -                                                 | -           | 5   | -   | FULL_TIME
            Associate Software Engineer              | Noida                            | We build products. Freshers welcome.              | -           | 0   | 1   | FULL_TIME
            Campus Hire - Software Developer 2026    | Bengaluru                        | -                                                 | -           | 0   | 1   | FULL_TIME
            Entry Level Data Analyst                 | Chicago, IL                      | -                                                 | usa         | 0   | 1   | FULL_TIME
            Fresher - Customer Service               | Kolkata                          | -                                                 | -           | 0   | 1   | FULL_TIME
            Business Analyst                         | Abu Dhabi                        | Minimum 5 years of experience in banking.         | middle-east | 5   | -   | FULL_TIME
            Cloud Architect                          | Paris, France                    | -                                                 | europe      | 8   | -   | FULL_TIME
            Director of Engineering                  | Boston, MA                       | -                                                 | usa         | 12  | -   | FULL_TIME
            Head of Marketing                        | Singapore                        | -                                                 | -           | 10  | -   | FULL_TIME
            Software Engineer                        | Toronto, Canada                  | -                                                 | -           | -   | -   | FULL_TIME
            Contract Manager                         | Pune                             | -                                                 | -           | 5   | -   | FULL_TIME
            React Developer                          | Remote - Europe                  | This is a 6 month contract role.                  | europe      | -   | -   | CONTRACT
            Product Designer                         | Osaka, Japan                     | Employment type: Part-time                        | japan       | -   | -   | PART_TIME
            Software Developer                       | Lisbon, Portugal                 | Employment Type: Internship. Duration 6 months    | europe      | 0   | 0   | INTERNSHIP
            Sr. QA Engineer                          | Jeddah                           | -                                                 | middle-east | 4   | -   | FULL_TIME
            Customer Success Manager                 | Remote (US only)                 | -                                                 | usa         | 5   | -   | FULL_TIME
            Interior Designer                        | Dubai                            | -                                                 | middle-east | -   | -   | FULL_TIME
            Internal Auditor                         | Mumbai                           | -                                                 | -           | -   | -   | FULL_TIME
            Data Engineer - 6 Months Internship      | Bengaluru                        | -                                                 | -           | 0   | 0   | INTERNSHIP
            Software Engineer                        | Bengaluru / London               | -                                                 | -           | -   | -   | FULL_TIME
            Machine Learning Engineer                | Kyoto                            | -                                                 | japan       | -   | -   | FULL_TIME
            Backend Developer                        | New York / London                | -                                                 | usa         | -   | -   | FULL_TIME
            """)
    void everyPostingGetsItsRegionYearsAndType(String title, String location, String text, String region,
                                                Integer min, Integer max, JobType type) {
        JobKind kind = kindOf(title, location, text);

        assertThat(kind.region()).as("region").isEqualTo(region);
        assertThat(kind.expMinYears()).as("fewest years").isEqualTo(min);
        assertThat(kind.expMaxYears()).as("most years").isEqualTo(max);
        assertThat(kind.jobType()).as("type").isEqualTo(type);
    }

    @Test
    void internshipsAndJobsAskingAtMostAYearAreForBeginners() {
        assertThat(kindOf("Software Engineering Intern", "Tokyo, Japan", null).forBeginners()).isTrue();
        assertThat(kindOf("Graduate Analyst", "Dubai", null).forBeginners()).isTrue();
        assertThat(kindOf("Java Developer", "Berlin", "0-1 years of experience").forBeginners()).isTrue();
        assertThat(kindOf("Junior Developer", "Berlin", null).forBeginners()).isFalse();    // 0-2 years
        assertThat(kindOf("Senior Backend Engineer", "Berlin", null).forBeginners()).isFalse();
        assertThat(kindOf("Software Engineer", "Berlin", null).forBeginners()).isFalse();   // does not say
    }

    @Test
    void theYearsWrittenInThePostingBeatWhatItsTitleSuggests() {
        assertThat(kindOf("Senior Java Developer", "Pune", "2-4 years of experience").expMinYears()).isEqualTo(2);
        assertThat(kindOf("Junior Developer", "Pune", "Minimum 3 years of experience").expMinYears()).isEqualTo(3);
        // an internship asks for no years, whatever its text says
        assertThat(kindOf("Java Intern", "Pune", "1-2 years of experience").expMaxYears()).isEqualTo(0);
    }

    @Test
    void wordsThatOnlyLookLikeTheTypesDoNotCount() {
        assertThat(JobTypeClassifier.typeOf("International Sales Executive", null)).isEqualTo(JobType.FULL_TIME);
        assertThat(JobTypeClassifier.typeOf("Contracts Specialist", null)).isEqualTo(JobType.FULL_TIME);
        assertThat(JobTypeClassifier.typeOf("Software Engineer", "We also run an internship programme every summer."))
                .isEqualTo(JobType.FULL_TIME);
        assertThat(JobTypeClassifier.typeOf("Software Engineer", "Smart contracts on Ethereum")).isEqualTo(JobType.FULL_TIME);
        assertThat(ExperienceClassifier.levelOf("lead generation executive")).isEqualTo(ExperienceClassifier.Years.UNKNOWN);
    }

    // ------------------------------------------------------------------ the regions

    @Test
    void theDefaultRegionsAreEuropeUsaMiddleEastAndJapanInThatOrder() {
        assertThat(Regions.defaults()).extracting(Region::key).containsExactly("europe", "usa", "middle-east", "japan");
        assertThat(Regions.defaults()).extracting(Region::label).containsExactly("Europe", "USA", "Middle East", "Japan");
        // the box shows the default list exactly as written, so "the default" is recognised when it is saved again
        assertThat(Regions.textOf(Regions.parse(Regions.DEFAULT_LINES))).isEqualTo(Regions.DEFAULT_LINES);
    }

    @Test
    void aPlaceCountsAsWholeWordsWithoutAccentsAndTheFirstNamedRegionWins() {
        RegionClassifier regions = new RegionClassifier(Regions.defaults());

        assertThat(regions.regionOf("Austin, Texas")).isEqualTo("usa");     // never "us" inside "austin"
        assertThat(regions.regionOf("Zürich")).isEqualTo("europe");
        assertThat(regions.regionOf("Remote (U.S.)")).isEqualTo("usa");
        assertThat(regions.regionOf("London / New York")).isEqualTo("europe");
        assertThat(regions.regionOf("Sydney, Australia")).isNull();
        assertThat(regions.regionOf("")).isNull();
        assertThat(regions.regionOf(null)).isNull();
    }

    @Test
    void onlyAJobAbroadHasARegion() {
        assertThat(Regions.regionOf("Berlin", true)).isEqualTo("europe");
        assertThat(Regions.regionOf("Berlin", false)).isNull();   // e.g. "Bengaluru / Berlin": in India
        assertThat(Regions.regionOf("Berlin", null)).isNull();
    }

    @Test
    void theAdminsRegionsGetKeysFromTheirNames() {
        List<Region> regions = Regions.parse("Middle East = Dubai\nAsia Pacific = Singapore, Sydney\nZürich Area = Zug");

        assertThat(regions).extracting(Region::key).containsExactly("middle-east", "asia-pacific", "zurich-area");
        assertThat(regions.get(1).places()).containsExactly("Asia Pacific", "Singapore", "Sydney");
        assertThat(new RegionClassifier(regions).regionOf("Sydney NSW")).isEqualTo("asia-pacific");
    }

    @Test
    void aBoxThatBreaksARuleIsRefusedNamingTheLine() {
        assertThatThrownBy(() -> Regions.parse("Europe = London\nIndia = Mumbai"))
                .hasMessageStartingWith("Line 2: \"India\" is a list of the Jobs page already");
        assertThatThrownBy(() -> Regions.parse("All = Anywhere")).hasMessageStartingWith("Line 1: \"All\"");
        assertThatThrownBy(() -> Regions.parse("Europe = London, Dubai\nGulf = Dubai"))
                .hasMessage("Line 2: \"Dubai\" is in Europe already: a place belongs to one region");
        assertThatThrownBy(() -> Regions.parse("Middle East = Dubai\nMiddle-East = Doha"))
                .hasMessageStartingWith("Line 2: \"Middle-East\" and \"Middle East\" are the same name");
        assertThatThrownBy(() -> Regions.parse("Europe = <script>")).hasMessageStartingWith("Line 1:");
        assertThatThrownBy(() -> Regions.parse(" \n ")).hasMessage("Type at least one region, one per line");
    }
}
