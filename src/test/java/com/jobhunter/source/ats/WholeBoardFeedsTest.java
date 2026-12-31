package com.jobhunter.source.ats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Json;

/** Boards that hand over every open job in one feed: Personio, Teamtailor, JazzHR (XML) and Pinpoint (JSON). */
class WholeBoardFeedsTest {

    // ---------------------------------------------------------------- Personio

    @Test
    void personioPositionsWithEveryOffice() {
        List<RawJob> jobs = PersonioFeed.parse(AtsFixtures.read("personio.xml"), "personio.jobs.personio.de", "Personio");
        assertThat(jobs).hasSize(2);
        RawJob first = jobs.get(0);
        assertThat(first.title()).isEqualTo("(Junior) Account Manager - Small Business DACH (d/f/m)");
        assertThat(first.location()).isEqualTo("Munich");
        assertThat(first.url()).isEqualTo("https://personio.jobs.personio.de/job/2919702");
        assertThat(first.description()).contains("The Role: How you");
        assertThat(first.postedAt()).isEqualTo(Instant.parse("2026-12-03T10:48:46Z"));
        assertThat(first.source()).isEqualTo("personio");
        assertThat(first.company()).isEqualTo("Personio");
        assertThat(jobs.get(1).location()).isEqualTo("Munich / Berlin");
    }

    @Test
    void personioWithoutApplyLinkOrCombinedDescription() {
        String xml = "<workzag-jobs><position><id>77</id><name>Java Developer</name><office>Pune</office>"
                + "<jobDescriptions><jobDescription><name>Tasks</name><value><![CDATA[<p>Build APIs</p>]]></value></jobDescription>"
                + "</jobDescriptions><yearsOfExperience>2-4</yearsOfExperience><createdAt>2026-12-01T09:00:00+01:00</createdAt>"
                + "</position><position><id></id><name>No id</name></position></workzag-jobs>";
        List<RawJob> jobs = PersonioFeed.parse(xml, "acme.jobs.personio.com", "Acme");
        assertThat(jobs).hasSize(1);
        RawJob j = jobs.get(0);
        assertThat(j.url()).isEqualTo("https://acme.jobs.personio.com/job/77");
        assertThat(j.description()).contains("<h3>Tasks</h3>").contains("Build APIs").endsWith("Experience: 2-4 years.");
        assertThat(j.postedAt()).isEqualTo(Instant.parse("2026-12-01T08:00:00Z"));
    }

    // ---------------------------------------------------------------- Teamtailor

    @Test
    void teamtailorRssWithPlaces() {
        List<RawJob> jobs = TeamtailorFeed.parse(AtsFixtures.read("teamtailor.rss"), "Teamtailor");
        assertThat(jobs).hasSize(2);
        RawJob j = jobs.get(0);
        assertThat(j.title()).isEqualTo("Senior Designer");
        assertThat(j.url()).isEqualTo("https://career.teamtailor.com/jobs/8909987-senior-designer");
        assertThat(j.location()).isEqualTo("Stockholm, Sweden");
        assertThat(j.postedAt()).isEqualTo(Instant.parse("2026-12-18T09:07:01Z"));
        assertThat(j.remote()).isFalse();                  // "hybrid"
        assertThat(j.description()).contains("Used by more than 13,000 companies");
    }

    @Test
    void teamtailorFullyRemoteAndPlaceNames() {
        String rss = "<rss xmlns:tt=\"https://teamtailor.com/locations\"><channel><item><title>Java Developer</title>"
                + "<link>https://careers.acme.com/jobs/1-java-developer</link><remoteStatus>fully</remoteStatus>"
                + "<tt:locations><tt:location><tt:name>Bengaluru office</tt:name></tt:location>"
                + "<tt:location><tt:city>Pune</tt:city><tt:country>India</tt:country></tt:location></tt:locations></item>"
                + "<item><title></title><link>https://careers.acme.com/jobs/2</link></item></channel></rss>";
        List<RawJob> jobs = TeamtailorFeed.parse(rss, "Acme");
        assertThat(jobs).hasSize(1);
        assertThat(jobs.get(0).remote()).isTrue();
        assertThat(jobs.get(0).location()).isEqualTo("Bengaluru office / Pune, India");
    }

    // ---------------------------------------------------------------- JazzHR

    @Test
    void jazzHrExportFeed() {
        List<RawJob> jobs = JazzHrFeed.parse(AtsFixtures.read("jazzhr.xml"), "Snapsheet");
        assertThat(jobs).hasSize(2);
        RawJob j = jobs.get(0);
        assertThat(j.title()).isEqualTo("Senior Account Executive");
        assertThat(j.url()).isEqualTo("https://snapsheet.applytojob.com/apply/zbmXAVAZXm/Senior-Account-Executive");
        assertThat(j.location()).isEqualTo("Chicago, IL, United States");
        // no date in the feed: the job id starts with its creation time
        assertThat(j.postedAt()).isEqualTo(Instant.parse("2026-06-10T01:02:53Z"));
        assertThat(j.description()).endsWith("Experience: Experienced.");
        assertThat(JazzHrFeed.createdAt("not-an-id")).isNull();
        assertThat(JazzHrFeed.createdAt(null)).isNull();
    }

    @Test
    void jazzHrSkipsClosedJobsAndOddLinks() {
        String xml = "<jobs><job><title>Java Developer</title><status>Closed</status><url>https://a.applytojob.com/apply/x/y</url></job>"
                + "<job><title>Java Developer</title><status>Open</status><url>javascript:alert(1)</url></job>"
                + "<job><title>Remote Java Developer</title><url>https://a.applytojob.com/apply/z/Java</url></job></jobs>";
        List<RawJob> jobs = JazzHrFeed.parse(xml, "A");
        assertThat(jobs).extracting(RawJob::url).containsExactly("https://a.applytojob.com/apply/z/Java");
        assertThat(jobs.get(0).remote()).isTrue();
    }

    // ---------------------------------------------------------------- Pinpoint

    @Test
    void pinpointPostings() {
        List<RawJob> jobs = PinpointFeed.parse(Json.parse(AtsFixtures.read("pinpoint.json")), "Pinpoint");
        assertThat(jobs).hasSize(2);
        RawJob j = jobs.get(0);
        assertThat(j.title()).isEqualTo("Senior Technical Success Engineer");
        assertThat(j.url()).isEqualTo("https://workwithus.pinpointhq.com/en/postings/6fc547ee-7139-41eb-92c8-add28d89e8c5");
        assertThat(j.location()).isEqualTo("London, Remote");
        assertThat(j.remote()).isTrue();
        assertThat(j.description()).contains("We build and sell software");
        // the location's name carries the country, so a US city is not taken for an unknown place
        assertThat(jobs.get(1).location()).isEqualTo("Washington, DC, Maryland, United States");
        assertThat(PinpointFeed.parse(Json.parse("{\"data\":[{\"title\":\"X\",\"url\":\"http://plain.example.com\"}]}"), "A")).isEmpty();
    }

    // ---------------------------------------------------------------- settings

    @Test
    void missingOrUnsafeBoardNamesAreReportedAsIncomplete() {
        FeedContext cx = AtsFixtures.context(u -> false, 0);
        assertThatThrownBy(() -> PersonioFeed.read(cx, Json.parse("{}"))).hasMessage("feed parameters missing");
        assertThatThrownBy(() -> TeamtailorFeed.read(cx, Json.parse("{\"host\":\"https://127.0.0.1/\"}"))).hasMessage("feed parameters missing");
        assertThatThrownBy(() -> JazzHrFeed.read(cx, Json.parse("{\"token\":\"../admin\"}"))).hasMessage("feed parameters missing");
        assertThatThrownBy(() -> PinpointFeed.read(cx, Json.parse("{\"host\":\"10.0.0.1\"}"))).hasMessage("feed parameters missing");
    }
}
