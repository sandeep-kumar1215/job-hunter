package com.jobhunter.source.ats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jobhunter.source.RawJob;
import com.jobhunter.util.Json;

import tools.jackson.databind.JsonNode;

/** Boards read from their careers pages: Zoho Recruit, Freshteam and Jobvite. */
class HtmlBoardFeedsTest {

    // ---------------------------------------------------------------- Zoho Recruit

    @Test
    void zohoCareersPageCarriesItsJobsAsJson() {
        List<JsonNode> jobs = ZohoRecruitFeed.jobsFromPage(AtsFixtures.read("zohorecruit-careers.html"));
        assertThat(jobs).hasSize(2);
        RawJob j = ZohoRecruitFeed.toJob(jobs.get(0), "https://careers.zohocorp.com/jobs/Careers", "Zoho").build();
        assertThat(j.title()).isEqualTo("Technical Support Engineers");
        assertThat(j.location()).isEqualTo("India");
        assertThat(j.url()).isEqualTo("https://careers.zohocorp.com/jobs/Careers/193779000024445975/Technical-Support-Engineers");
        assertThat(j.description()).startsWith("Provide voice-based support");
        assertThat(j.remote()).isFalse();
        assertThat(ZohoRecruitFeed.jobsFromPage("<html><body>Oops! It does not exist</body></html>")).isEmpty();
    }

    @Test
    void zohoJobPageHasTheWholeDescription() {
        JsonNode full = ZohoRecruitFeed.recordFromJobPage(AtsFixtures.read("zohorecruit-job.html"));
        assertThat(Json.str(full, "id")).isEqualTo("193779000024445975");
        String desc = Json.str(full, "Job_Description");
        assertThat(desc).contains("Should be willing to work night shifts.").contains("<li class=\"align-justify\"")
                .doesNotContain("\\x22");
        assertThat(desc.length()).isGreaterThan(1000);
        assertThat(ZohoRecruitFeed.recordFromJobPage("<script>JSON.parse('[1,2]')</script>").isMissingNode()).isTrue();
    }

    @Test
    void zohoFieldsOfARicherTenant() {
        JsonNode j = Json.parse("{\"id\":\"421829000008174004\",\"Posting_Title\":\"Java Developer\",\"City\":\"Pune\",\"State\":null,"
                + "\"Country\":\"India\",\"Date_Opened\":\"2026-11-19\",\"Remote_Job\":true,\"Work_Experience\":\"2-3 years\"}");
        RawJob r = ZohoRecruitFeed.toJob(j, "https://acme.zohorecruit.com/jobs/Careers", "Acme").build();
        assertThat(r.location()).isEqualTo("Pune, India");
        assertThat(r.postedAt()).isEqualTo(Instant.parse("2026-11-18T18:30:00Z"));
        assertThat(r.remote()).isTrue();
        assertThat(r.description()).contains("Experience: 2-3 years.");
    }

    // ---------------------------------------------------------------- Freshteam

    @Test
    void freshteamJobsPageListsEachJobOnce() {
        List<RawJob> jobs = FreshteamFeed.parseList(AtsFixtures.read("freshteam-jobs.html"), "https://dextragroup.freshteam.com/jobs", "Dextra")
                .stream().map(RawJob.Builder::build).toList();
        assertThat(jobs).extracting(RawJob::title).containsExactly("AFS Engineer- South", "Product Manager Post-Tensioning");
        assertThat(jobs.get(0).location()).isEqualTo("Chennai, India");
        assertThat(jobs.get(0).url()).isEqualTo("https://dextragroup.freshteam.com/jobs/V8_tBPbfNrfX/afs-engineer-south");
        assertThat(jobs.get(0).remote()).isFalse();
        assertThat(FreshteamFeed.isBoard(AtsFixtures.read("freshteam-jobs.html"))).isTrue();
        assertThat(FreshteamFeed.isBoard("<html><body><h2>We couldn't find the page you're looking for</h2></body></html>")).isFalse();
    }

    @Test
    void freshteamJobPageData() {
        JobPostingLd.Posting p = JobPostingLd.read(AtsFixtures.read("freshteam-job.html")).orElseThrow();
        assertThat(p.posted()).isEqualTo(Instant.parse("2026-08-27T08:57:07Z"));
        assertThat(p.description()).contains("After Sales Service Engineer");
        assertThat(p.location()).contains("India");
    }

    // ---------------------------------------------------------------- Jobvite

    @Test
    void jobviteSearchRowsWithoutTheFeaturedBox() {
        List<RawJob> jobs = JobviteFeed.parseSearch(AtsFixtures.read("jobvite-search.html"), "Nutanix", "engineer")
                .stream().map(RawJob.Builder::build).toList();
        assertThat(jobs).hasSize(3);
        assertThat(jobs).extracting(RawJob::title).doesNotContain("AI Sales Specialist");
        assertThat(jobs.get(0).location()).isEqualTo("3 Locations");
        assertThat(jobs.get(2).location()).isEqualTo("Pune, India");
        assertThat(jobs.get(2).url()).isEqualTo("https://jobs.jobvite.com/nutanix/job/oFAVAfwu");
        assertThat(jobs.get(2).searchTerm()).isEqualTo("engineer");
    }

    @Test
    void jobviteJobPagePlaceAndDescription() {
        JobviteFeed.Detail d = JobviteFeed.parseJobPage(AtsFixtures.read("jobvite-job.html"));
        assertThat(d.location()).isEqualTo("Bangalore, India");
        assertThat(d.description()).contains("Nutanix AHV builds on top of the open-source x86-KVM stack");
        assertThat(JobviteFeed.parseJobPage("<p class=\"jv-job-detail-meta\">Pune, India <span class='jv-inline-separator'></span>Req.Num.: 1</p>")
                .location()).isEqualTo("Pune, India");
    }

    @Test
    void missingBoardNamesAreReportedAsIncomplete() {
        FeedContext cx = AtsFixtures.context(u -> false, 0);
        assertThatThrownBy(() -> ZohoRecruitFeed.read(cx, Json.parse("{}"))).hasMessage("feed parameters missing");
        assertThatThrownBy(() -> FreshteamFeed.read(cx, Json.parse("{\"token\":\"\"}"))).hasMessage("feed parameters missing");
        assertThatThrownBy(() -> JobviteFeed.read(cx, Json.parse("{\"token\":\"../x\"}"), List.of("java"))).hasMessage("feed parameters missing");
    }
}
