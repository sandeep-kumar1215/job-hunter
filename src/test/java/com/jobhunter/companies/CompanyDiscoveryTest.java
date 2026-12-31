package com.jobhunter.companies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.scheduling.TaskScheduler;

import com.jobhunter.TestProps;
import com.jobhunter.admin.AdminSettings;
import com.jobhunter.config.AppProperties;
import com.jobhunter.model.Company;
import com.jobhunter.model.DiscoveryStatus;
import com.jobhunter.repo.CompanyRepository;
import com.jobhunter.repo.SourceRunRepository;
import com.jobhunter.search.SearchBacklogService;
import com.jobhunter.service.ClosedJobService;
import com.jobhunter.service.IngestService;
import com.jobhunter.service.RefreshService;
import com.jobhunter.source.JobSource;
import com.jobhunter.source.ats.AtsFeeds;
import com.jobhunter.source.ats.CompanyFeedSource;
import com.jobhunter.util.Http;
import com.jobhunter.util.Json;
import com.jobhunter.util.RobotsTxt;

/**
 * The search for the companies' job systems, 25 at a time, without any network: the careers pages come from a fake
 * reader, the robots.txt answers from a fake fetcher, the companies from a list behind a mocked repository.
 */
class CompanyDiscoveryTest {

    private static final Instant NOW = Instant.parse("2026-12-24T10:00:00Z");
    private static final String NO_ROBOTS = "none";

    private final List<Company> stored = new ArrayList<>();
    /** Careers pages by address: an Http.Page, or an exception the reader throws. */
    private final Map<String, Object> pages = new HashMap<>();
    private final List<String> pagesAsked = new ArrayList<>();
    /** robots.txt by address: its text, NO_ROBOTS (HTTP 404) or null (cannot be read); any other host has none. */
    private final Map<String, String> robots = new HashMap<>();
    private final List<String> robotsAsked = new ArrayList<>();
    private Runnable whileReading = () -> {};
    private RobotsTxt previousRobots;
    private CompanyDiscovery discovery;
    /** The admin's "careers pages to check per run". */
    private int perRun = DiscoverySettings.DEFAULT_PER_RUN;
    /** The admin's switch of the source "company-discovery" (Admin -> Sources). */
    private boolean sourceOn = true;

    @BeforeEach
    void setUp() {
        CompanyRepository repo = mock(CompanyRepository.class);
        when(repo.findByEnabledTrueOrderByNameAsc()).thenAnswer(a -> stored.stream().filter(Company::isEnabled).toList());
        when(repo.findAll()).thenAnswer(a -> new ArrayList<>(stored));
        when(repo.findById(anyLong())).thenAnswer(a -> stored.stream().filter(c -> c.getId().equals(a.getArgument(0))).findFirst());
        when(repo.save(any(Company.class))).thenAnswer(a -> a.getArgument(0));
        AppProperties props = TestProps.load();
        props.setPoliteDelayMs(0);
        discovery = new CompanyDiscovery(repo, this::readPage, props, () -> perRun, () -> sourceOn);
        discovery.setClock(Clock.fixed(NOW, ZoneOffset.UTC));
        previousRobots = RobotsTxt.useShared(new RobotsTxt(this::fetchRobots, Clock.fixed(NOW, ZoneOffset.UTC)));
    }

    @AfterEach
    void putTheRealRobotsTxtBack() {
        RobotsTxt.useShared(previousRobots);
    }

    private Http.Page readPage(String url) throws IOException {
        pagesAsked.add(url);
        whileReading.run();
        Object page = pages.get(url);
        if (page instanceof IOException e) throw e;
        if (page instanceof RuntimeException e) throw e;
        if (page == null) throw new IOException("no such page in the test");
        return (Http.Page) page;
    }

    private RobotsTxt.Fetch fetchRobots(String url) {
        robotsAsked.add(url);
        if (!robots.containsKey(url)) return new RobotsTxt.Fetch(404, "", null);
        String text = robots.get(url);
        if (text == null) return new RobotsTxt.Fetch(503, "", null);
        return NO_ROBOTS.equals(text) ? new RobotsTxt.Fetch(404, "", null) : new RobotsTxt.Fetch(200, text, null);
    }

    private Company company(String name, String careersUrl) {
        Company c = new Company();
        c.setId((long) stored.size() + 1);
        c.setName(name);
        c.setCareersUrl(careersUrl);
        stored.add(c);
        return c;
    }

    private void page(String url, String html) {
        pages.put(url, new Http.Page(url, "<html><body>" + html + "</body></html>"));
    }

    // ------------------------------------------------------------------ the source switch

    @Test
    void withTheSourceSwitchedOffARefreshsRunChecksNoCareersPage() throws Exception {
        // Arrange
        Company acme = company("Acme", "https://acme.example.com/careers");
        page("https://acme.example.com/careers", "<a href=\"https://boards.greenhouse.io/acme\">Open roles</a>");
        sourceOn = false;

        // Act
        CompanyDiscovery.BatchResult result = discovery.checkNextBatch();

        // Assert: no request at all, the company still waits
        assertThat(result.checked()).isZero();
        assertThat(pagesAsked).isEmpty();
        assertThat(robotsAsked).isEmpty();
        assertThat(acme.getDiscoveryCheckedAt()).isNull();
        assertThat(discovery.progress().switchedOn()).isFalse();
    }

    @Test
    void withTheSourceSwitchedOffCheckAllNowStartsNothing() {
        // Arrange
        company("Acme", "https://acme.example.com/careers");
        sourceOn = false;

        // Act
        boolean started = discovery.startCheckAll();

        // Assert
        assertThat(started).isFalse();
        assertThat(discovery.isChecking()).isFalse();
        assertThat(discovery.checkAllProgress()).isNull();
        assertThat(pagesAsked).isEmpty();
    }

    // ------------------------------------------------------------------ what one check finds

    @Test
    void aCareersPageThatLinksToGreenhouseGivesTheCompanyItsFeed() throws Exception {
        // Arrange
        Company acme = company("Acme", "https://acme.example.com/careers");
        page("https://acme.example.com/careers", "<a href=\"https://boards.greenhouse.io/acme\">Open roles</a>");

        // Act
        CompanyDiscovery.BatchResult result = discovery.checkNextBatch();

        // Assert
        assertThat(acme.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.DETECTED);
        assertThat(acme.getAtsType()).isEqualTo("greenhouse");
        assertThat(Json.parse(acme.getAtsParams()).path("token").asString("")).isEqualTo("acme");
        assertThat(acme.getDiscoveryNote()).contains("greenhouse").contains("on the careers page");
        assertThat(acme.getDiscoveryCheckedAt()).isEqualTo(NOW);
        assertThat(pagesAsked).containsExactly("https://acme.example.com/careers");
        assertThat(result.checked()).isEqualTo(1);
        assertThat(result.detected()).isEqualTo(1);
    }

    @Test
    void aJobSystemInTheCareersAddressNeedsNoRequestAtAll() throws Exception {
        Company beta = company("Beta", "https://jobs.lever.co/beta/0a1b2c");

        discovery.checkNextBatch();

        assertThat(beta.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.DETECTED);
        assertThat(beta.getAtsType()).isEqualTo("lever");
        assertThat(pagesAsked).isEmpty();
        assertThat(robotsAsked).isEmpty();
    }

    @Test
    void aPageWithoutAKnownSystemStaysALinkAndIsLookedAtAgainAfter30Days() throws Exception {
        Company plain = company("Plain", "https://plain.example.com/careers");
        page("https://plain.example.com/careers", "<h1>Join us</h1><p>Write to us.</p>");

        discovery.checkNextBatch();

        assertThat(plain.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.LINK_ONLY);
        assertThat(plain.getDiscoveryNote()).isEqualTo(CompanyDiscovery.NO_SYSTEM);
        assertThat(plain.getAtsType()).isNull();
        assertThat(discovery.nextBatch()).as("not again the same day").isEmpty();
        assertThat(CompanyDiscovery.isDue(plain, NOW.plus(Duration.ofDays(29)))).isFalse();
        assertThat(CompanyDiscovery.isDue(plain, NOW.plus(Duration.ofDays(30)))).isTrue();
    }

    @Test
    void aSystemTheAppOnlyRecognisesStaysALinkWithTheReason() throws Exception {
        Company gamma = company("Gamma", "https://gamma.example.com/careers");
        page("https://gamma.example.com/careers", "<a href=\"https://gamma.darwinbox.in/ms/candidate/careers\">Jobs</a>");

        discovery.checkNextBatch();

        assertThat(gamma.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.LINK_ONLY);
        assertThat(gamma.getAtsType()).isEqualTo("darwinbox");
        assertThat(gamma.getDiscoveryNote()).contains("no documented public job feed");
    }

    @Test
    void aRobotsTxtThatDisallowsTheCareersPageMeansNoRequestForThePage() throws Exception {
        Company closed = company("Closed", "https://closed.example.com/careers");
        robots.put("https://closed.example.com/robots.txt", "User-agent: *\nDisallow: /careers\n");

        discovery.checkNextBatch();

        assertThat(closed.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.LINK_ONLY);
        assertThat(closed.getDiscoveryNote()).contains("robots.txt of closed.example.com disallows /careers");
        assertThat(pagesAsked).isEmpty();
    }

    @Test
    void aRobotsTxtThatCannotBeReadLeavesTheCompanyForNextTimeAfterTheOthers() throws Exception {
        Company down = company("Down", "https://down.example.com/careers");
        robots.put("https://down.example.com/robots.txt", null);

        discovery.checkNextBatch();
        Company later = company("Later", "https://later.example.com/careers");

        assertThat(down.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.WAITING);
        assertThat(down.getDiscoveryNote()).contains("could not be read");
        assertThat(pagesAsked).isEmpty();
        assertThat(discovery.nextBatch()).as("never-checked companies first").containsExactly(later, down);
    }

    @Test
    void aCloudflareBotCheckIsNeverGotAround() throws Exception {
        Company guarded = company("Guarded", "https://guarded.example.com/careers");
        pages.put("https://guarded.example.com/careers", new Http.Page("https://guarded.example.com/careers",
                "<html><head><title>Just a moment...</title></head><body><script>window._cf_chl_opt={}</script></body></html>"));

        discovery.checkNextBatch();

        assertThat(guarded.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.LINK_ONLY);
        assertThat(guarded.getDiscoveryNote()).isEqualTo(CompanyDiscovery.BOT_CHECK);
        assertThat(pagesAsked).hasSize(1);
    }

    @Test
    void aRefusingSiteIsALinkAGonePageHasFailedAndASiteThatAsksToSlowDownWaits() throws Exception {
        Company refusing = company("Refusing", "https://refusing.example.com/careers");
        Company gone = company("Gone", "https://gone.example.com/careers");
        Company busy = company("Busy", "https://busy.example.com/careers");
        pages.put(refusing.getCareersUrl(), new Http.HttpStatusException(403, refusing.getCareersUrl()));
        pages.put(gone.getCareersUrl(), new Http.HttpStatusException(404, gone.getCareersUrl()));
        pages.put(busy.getCareersUrl(), new Http.HttpStatusException(429, busy.getCareersUrl()));

        CompanyDiscovery.BatchResult result = discovery.checkNextBatch();

        assertThat(refusing.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.LINK_ONLY);
        assertThat(refusing.getDiscoveryNote()).contains("HTTP 403").contains("bot check");
        assertThat(gone.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.FAILED);
        assertThat(gone.getDiscoveryNote()).contains("gone (HTTP 404)");
        assertThat(busy.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.WAITING);
        assertThat(result).isEqualTo(new CompanyDiscovery.BatchResult(3, 0, 1, 1, 1, NOW));
    }

    @Test
    void aNetworkErrorIsAFailureWithItsReason() throws Exception {
        Company offline = company("Offline", "https://offline.example.com/careers");
        pages.put(offline.getCareersUrl(), new IOException("Connection refused"));

        discovery.checkNextBatch();

        assertThat(offline.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.FAILED);
        assertThat(offline.getDiscoveryNote()).isEqualTo("The careers page could not be read: Connection refused");
    }

    @Test
    void anUnexpectedErrorFailsOnlyThatCompanyAndTheRunGoesOn() throws Exception {
        Company odd = company("Odd", "https://odd.example.com/careers");
        pages.put(odd.getCareersUrl(), new IllegalStateException("something nobody expected"));
        Company next = company("Next", "https://next.example.com/careers");
        page(next.getCareersUrl(), "<a href=\"https://boards.greenhouse.io/next\">Jobs</a>");

        CompanyDiscovery.BatchResult result = discovery.checkNextBatch();

        assertThat(odd.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.FAILED);
        assertThat(odd.getDiscoveryNote()).isEqualTo("The careers page could not be checked: something nobody expected");
        assertThat(next.getAtsType()).isEqualTo("greenhouse");
        assertThat(result.checked()).isEqualTo(2);
    }

    @Test
    void aWorkdayAddressIsNeverRequestedHere() throws Exception {
        Company workday = company("Workday Co", "https://workdayco.wd5.myworkdayjobs.com/");

        discovery.checkNextBatch();

        assertThat(workday.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.LINK_ONLY);
        assertThat(workday.getDiscoveryNote()).isEqualTo(CompanyDiscovery.WORKDAY_WITHOUT_SITE);
        assertThat(pagesAsked).isEmpty();
        assertThat(robotsAsked).as("not even its robots.txt").isEmpty();
    }

    @Test
    void aCompanyThatGotAFeedWhileItWasCheckedKeepsThatFeed() throws Exception {
        Company acme = company("Acme", "https://acme.example.com/careers");
        page("https://acme.example.com/careers", "<p>Nothing here</p>");
        whileReading = () -> {            // the admin adds the company's feed by hand meanwhile
            acme.setAtsType("lever");
            acme.setAtsParams("{\"token\":\"acme\"}");
        };

        discovery.checkNextBatch();

        assertThat(acme.getAtsType()).isEqualTo("lever");
        assertThat(acme.getDiscoveryStatus()).isNull();
    }

    // ------------------------------------------------------------------ which companies a run checks

    @Test
    void aRunChecksAsManyCompaniesAsTheAdminChoseThoseNeverCheckedFirst() throws Exception {
        // Arrange: the admin checks 25 careers pages per run
        perRun = 25;
        Company checkedLongAgo = company("Old", "https://old.example.com/careers");
        checkedLongAgo.setDiscoveryStatus(DiscoveryStatus.LINK_ONLY);
        checkedLongAgo.setDiscoveryCheckedAt(NOW.minus(Duration.ofDays(40)));
        for (int i = 1; i <= 30; i++) company("Company " + i, "https://c" + i + ".example.com/careers");

        // Act
        List<Company> batch = discovery.nextBatch();

        // Assert
        assertThat(batch).hasSize(25);
        assertThat(batch).doesNotContain(checkedLongAgo);
        assertThat(batch.get(0).getName()).isEqualTo("Company 1");
        assertThat(discovery.dueCompanies()).as("all of them wait").hasSize(31);
        assertThat(discovery.progress().batchSize()).isEqualTo(25);
    }

    @Test
    void byDefaultARunChecks100CareersPages() {
        for (int i = 1; i <= 120; i++) company("Company " + i, "https://c" + i + ".example.com/careers");

        assertThat(discovery.nextBatch()).hasSize(DiscoverySettings.DEFAULT_PER_RUN).hasSize(100);
    }

    // ------------------------------------------------------------------ which companies are checked again

    @Test
    void companiesWithUnknownNoneOrAGuessedSystemAreCheckedWhenNotCheckedForThirtyDays() {
        // Arrange: no reader, each with a careers page
        Company unknownNever = typed("Unknown never", "unknown", null, null);
        Company noneNever = typed("None never", "none", null, null);
        Company guessNever = typed("Guess never", "successfactors?", null, null);
        Company unknownRecent = typed("Unknown recent", "unknown", DiscoveryStatus.LINK_ONLY, Duration.ofDays(10));
        Company guessRecent = typed("Guess recent", "successfactors?", DiscoveryStatus.FAILED, Duration.ofDays(5));
        Company noneOld = typed("None old", "none", DiscoveryStatus.LINK_ONLY, Duration.ofDays(30));
        Company guessOld = typed("Guess old", "successfactors?", DiscoveryStatus.LINK_ONLY, Duration.ofDays(31));
        Company lostReader = typed("Lost reader", "unknown", DiscoveryStatus.DETECTED, Duration.ofDays(1));
        Company withReader = typed("Reader", "greenhouse", DiscoveryStatus.DETECTED, Duration.ofDays(1));
        Company noPage = typed("No page", "unknown", null, null);
        noPage.setCareersUrl(null);

        // Act
        List<Company> due = discovery.dueCompanies();

        // Assert: never checked or checked 30 days ago or longer; a reader that got lost is looked for at once
        assertThat(due).containsExactlyInAnyOrder(unknownNever, noneNever, guessNever, noneOld, guessOld, lostReader);
        assertThat(due).doesNotContain(unknownRecent, guessRecent, withReader, noPage);
        assertThat(CompanyDiscovery.isDue(unknownRecent, NOW.plus(Duration.ofDays(20)))).isTrue();
        assertThat(CompanyDiscovery.isDue(guessRecent, NOW.plus(Duration.ofDays(25)))).isTrue();
    }

    @Test
    void aCheckReplacesAGuessedSystemWithWhatTheCareersPageShows() throws Exception {
        Company guessed = typed("Guessed", "successfactors?", null, null);
        page(guessed.getCareersUrl(), "<a href=\"https://jobs.lever.co/guessed\">Jobs</a>");
        Company stillUnknown = typed("Still unknown", "successfactors?", null, null);
        page(stillUnknown.getCareersUrl(), "<p>Write to us</p>");

        discovery.checkNextBatch();

        assertThat(guessed.getAtsType()).isEqualTo("lever");
        assertThat(guessed.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.DETECTED);
        assertThat(stillUnknown.getAtsType()).as("no guess is kept").isEqualTo(AtsTypes.UNKNOWN);
        assertThat(stillUnknown.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.LINK_ONLY);
    }

    @Test
    void atStartUpAGuessIsStoredAsUnknownWithTheGuessInItsNoteAndEveryTypeInItsOneSpelling() {
        Company guess = typed("Guess", "successfactors?", null, null);
        Company capital = typed("Capital", " Greenhouse ", null, null);
        Company fine = typed("Fine", "unknown", null, null);
        Company withNote = typed("With note", "phenom?", DiscoveryStatus.LINK_ONLY, Duration.ofDays(3));
        withNote.setDiscoveryNote("Checked by hand");

        int changed = discovery.normaliseStoredTypes();

        assertThat(changed).isEqualTo(3);
        assertThat(guess.getAtsType()).isEqualTo("unknown");
        assertThat(guess.getDiscoveryNote()).isEqualTo(CompanyDiscovery.GUESS_NOTE.formatted("successfactors"));
        assertThat(capital.getAtsType()).isEqualTo("greenhouse");
        assertThat(fine.getAtsType()).isEqualTo("unknown");
        assertThat(withNote.getAtsType()).isEqualTo("unknown");
        assertThat(withNote.getDiscoveryNote()).as("an earlier note stays").isEqualTo("Checked by hand");
    }

    @Test
    void aFoundFeedThatTheSitesRobotsTxtDisallowsStaysALink() throws Exception {
        // Arrange: a SuccessFactors site whose robots.txt disallows the RSS feed the reader needs, not the careers page
        Company sap = company("Sap Co", "https://jobs.sapco.example.com/search/");
        page("https://jobs.sapco.example.com/search/", "<a href=\"/services/rss/job/?locale=en_US\">RSS</a>");
        robots.put("https://jobs.sapco.example.com/robots.txt", "User-agent: *\nDisallow: /services/\n");

        // Act
        discovery.checkNextBatch();

        // Assert: not "read" by every refresh for nothing
        assertThat(sap.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.LINK_ONLY);
        assertThat(sap.getAtsType()).isNull();
        assertThat(sap.getDiscoveryNote()).contains("successfactors").contains("disallows /services/");
        assertThat(pagesAsked).containsExactly("https://jobs.sapco.example.com/search/");
    }

    @Test
    void aFoundFeedThatTheSitesRobotsTxtAllowsIsRead() throws Exception {
        Company sap = company("Open Co", "https://jobs.openco.example.com/search/");
        page("https://jobs.openco.example.com/search/", "<a href=\"/services/rss/job/?locale=en_US\">RSS</a>");

        discovery.checkNextBatch();

        assertThat(sap.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.DETECTED);
        assertThat(sap.getAtsType()).isEqualTo("successfactors");
    }

    // ------------------------------------------------------------------ "Check all now"

    @Test
    void checkAllNowChecksEveryWaitingCompanyAndCountsWhatItFound() throws Exception {
        // Arrange: more companies than one run checks
        perRun = 10;
        Company lever = company("Lever Co", "https://jobs.lever.co/leverco");
        Company linked = company("Linked", "https://linked.example.com/careers");
        page(linked.getCareersUrl(), "<a href=\"https://boards.greenhouse.io/linked\">Jobs</a>");
        Company gone = company("Gone", "https://gone.example.com/careers");
        pages.put(gone.getCareersUrl(), new Http.HttpStatusException(404, gone.getCareersUrl()));
        for (int i = 1; i <= 12; i++) {
            Company plain = company("Plain " + i, "https://plain" + i + ".example.com/careers");
            page(plain.getCareersUrl(), "<p>Write to us</p>");
        }

        // Act
        assertThat(discovery.startCheckAll()).isTrue();
        CompanyDiscovery.CheckAllProgress done = awaitCheckAll();

        // Assert
        assertThat(done.total()).isEqualTo(15);
        assertThat(done.checked()).isEqualTo(15);
        assertThat(done.detected()).isEqualTo(2);
        assertThat(done.linkOnly()).isEqualTo(12);
        assertThat(done.failed()).isEqualTo(1);
        assertThat(done.left()).isZero();
        assertThat(done.stopped()).isFalse();
        assertThat(done.finishedAt()).isEqualTo(NOW);
        assertThat(lever.getAtsType()).isEqualTo("lever");
        assertThat(linked.getAtsType()).isEqualTo("greenhouse");
        assertThat(pagesAsked).as("one request per company, none for the Lever address").hasSize(14);
        assertThat(discovery.dueCompanies()).as("nothing waits any more").isEmpty();
        assertThat(discovery.progress().checkAll()).isEqualTo(done);
        assertThat(discovery.isChecking()).isFalse();
    }

    @Test
    void checkAllNowCanBeStoppedAndMeanwhileNoOtherRunChecksCompanies() throws Exception {
        // Arrange: while the second page is read, the admin presses Stop, a refresh's run and a second "Check all" come
        for (int i = 1; i <= 5; i++) {
            Company plain = company("Plain " + i, "https://plain" + i + ".example.com/careers");
            page(plain.getCareersUrl(), "<p>Write to us</p>");
        }
        List<Object> meanwhile = new ArrayList<>();
        whileReading = () -> {
            if (pagesAsked.size() != 2) return;
            try {
                meanwhile.add(discovery.checkNextBatch().checked());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            meanwhile.add(discovery.startCheckAll());
            meanwhile.add(discovery.stopCheckAll());
            meanwhile.add(discovery.progress().checkAll().stopRequested());
        };

        // Act
        assertThat(discovery.startCheckAll()).isTrue();
        CompanyDiscovery.CheckAllProgress done = awaitCheckAll();

        // Assert: it stopped after the company it was checking; the others wait for the next run
        assertThat(meanwhile).containsExactly(0, false, true, true);
        assertThat(done.checked()).isEqualTo(2);
        assertThat(done.left()).isEqualTo(3);
        assertThat(done.stopped()).isTrue();
        assertThat(done.running()).isFalse();
        assertThat(pagesAsked).hasSize(2);
        assertThat(discovery.dueCompanies()).hasSize(3);
        assertThat(discovery.stopCheckAll()).as("nothing to stop now").isFalse();
        assertThat(discovery.startCheckAll()).as("a new one may start").isTrue();
        assertThat(awaitCheckAll().checked()).isEqualTo(3);
    }

    @Test
    void checkAllNowLeavesACompanyThatGotAReaderMeanwhileAlone() throws Exception {
        Company first = company("First", "https://first.example.com/careers");
        page(first.getCareersUrl(), "<p>Nothing</p>");
        Company second = company("Second", "https://second.example.com/careers");
        page(second.getCareersUrl(), "<p>Nothing</p>");
        whileReading = () -> {             // the admin adds Second's feed by hand while First is checked
            second.setAtsType("lever");
            second.setAtsParams("{\"token\":\"second\"}");
        };

        discovery.startCheckAll();
        CompanyDiscovery.CheckAllProgress done = awaitCheckAll();

        assertThat(done.checked()).isEqualTo(1);
        assertThat(done.left()).isZero();
        assertThat(pagesAsked).containsExactly(first.getCareersUrl());
        assertThat(second.getAtsType()).isEqualTo("lever");
    }

    // ------------------------------------------------------------------ the coverage

    @Test
    void theCoverageLinePutsEveryCompanyInExactlyOneGroup() {
        typed("Reader", "greenhouse", DiscoveryStatus.DETECTED, Duration.ofDays(1));
        typed("Link", "darwinbox", DiscoveryStatus.LINK_ONLY, Duration.ofDays(2));
        typed("Failed", null, DiscoveryStatus.FAILED, Duration.ofDays(2));
        typed("Waiting", "unknown", null, null);
        typed("Waiting too", "successfactors?", null, null);
        Company noPage = typed("No page", null, null, null);
        noPage.setCareersUrl(null);
        Company off = typed("Off", "lever", null, null);
        off.setEnabled(false);

        CompanyCoverage coverage = discovery.progress().coverage();

        assertThat(coverage).isEqualTo(new CompanyCoverage(7, 1, 2, 2, 1, 1, "Companies: 7 total · 1 with a job reader · "
                + "2 link only · 2 waiting · 1 without a careers page · 1 switched off"));
        assertThat(CompanyCoverage.summary(10, 4, 3, 3, 0, 0))
                .isEqualTo("Companies: 10 total · 4 with a job reader · 3 link only · 3 waiting");
    }

    /** A company with a careers page, a job system type and, when given, its last check that long ago. */
    private Company typed(String name, String type, DiscoveryStatus status, Duration checkedAgo) {
        Company c = company(name, "https://" + name.toLowerCase().replace(' ', '-') + ".example.com/careers");
        c.setAtsType(type);
        c.setDiscoveryStatus(status);
        if (checkedAgo != null) c.setDiscoveryCheckedAt(NOW.minus(checkedAgo));
        return c;
    }

    /** Waits (at most 10 s) until "Check all now" has finished, and returns where it ended. */
    private CompanyDiscovery.CheckAllProgress awaitCheckAll() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (discovery.checkAllProgress().running() || discovery.isChecking()) {
            if (System.currentTimeMillis() > deadline) throw new AssertionError("Check all did not finish");
            Thread.sleep(10);
        }
        return discovery.checkAllProgress();
    }

    @Test
    void companiesWithAReaderWithoutACareersPageOrSwitchedOffAreNotChecked() {
        Company read = company("Read", "https://boards.greenhouse.io/read");
        read.setAtsType("greenhouse");
        company("No page", null);
        Company off = company("Off", "https://off.example.com/careers");
        off.setEnabled(false);
        Company waiting = company("Waiting", "https://waiting.example.com/careers");

        assertThat(discovery.nextBatch()).containsExactly(waiting);
    }

    @Test
    void theNumbersCountEveryCheckedCompanyOnce() throws Exception {
        company("Feed", "https://jobs.lever.co/feed");
        company("Plain", "https://plain.example.com/careers");
        page("https://plain.example.com/careers", "<p>Nothing</p>");
        Company gone = company("Gone", "https://gone.example.com/careers");
        pages.put(gone.getCareersUrl(), new Http.HttpStatusException(410, gone.getCareersUrl()));
        company("No page", null);
        discovery.checkNextBatch();
        company("New", "https://new.example.com/careers");

        CompanyDiscovery.Progress progress = discovery.progress();

        assertThat(progress.companies()).isEqualTo(5);
        assertThat(progress.readByRefresh()).isEqualTo(1);
        assertThat(progress.detected()).isEqualTo(1);
        assertThat(progress.linkOnly()).isEqualTo(1);
        assertThat(progress.failed()).isEqualTo(1);
        assertThat(progress.waiting()).isEqualTo(1);
        assertThat(progress.withoutCareersPage()).isEqualTo(1);
        assertThat(progress.lastRun().checked()).isEqualTo(3);
        assertThat(progress.recent()).extracting(CompanyDiscovery.RecentCheck::name).containsExactlyInAnyOrder("Feed", "Plain", "Gone");
        assertThat(progress.running()).isFalse();
    }

    @Test
    void theImportTakesAJobSystemFromTheAddressAloneAndLeavesTheRestForTheRuns() {
        Company zoho = company("Zoho Co", "https://zohoco.zohorecruit.in/jobs/Careers");
        Company own = company("Own", "https://own.example.com/careers");
        Company read = company("Read", "https://jobs.lever.co/other");
        read.setAtsType("greenhouse");
        read.setAtsParams("{\"token\":\"read\"}");

        assertThat(discovery.recogniseFromAddress(zoho)).isTrue();
        assertThat(discovery.recogniseFromAddress(own)).isFalse();
        assertThat(discovery.recogniseFromAddress(read)).as("a company with a reader keeps it").isFalse();

        assertThat(zoho.getAtsType()).isEqualTo("zohorecruit");
        assertThat(zoho.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.DETECTED);
        assertThat(own.getDiscoveryStatus()).isNull();
        assertThat(read.getAtsType()).isEqualTo("greenhouse");
        assertThat(pagesAsked).isEmpty();
    }

    @Test
    void aReaderTheDiscoveryFindsIsReadByTheCompanyFeedsOfTheSameRefresh() throws Exception {
        // Arrange: the company feeds note which companies have a reader when their turn comes
        Company acme = company("Acme", "https://acme.example.com/careers");
        page(acme.getCareersUrl(), "<a href=\"https://boards.greenhouse.io/acme\">Open roles</a>");
        List<String> readAtTheirTurn = new ArrayList<>();
        CompanyFeedSource feeds = mock(CompanyFeedSource.class);
        when(feeds.name()).thenReturn("company-feeds");
        when(feeds.configured()).thenReturn(true);
        when(feeds.completeReads()).thenReturn(List.of());
        when(feeds.fetch()).thenAnswer(a -> {
            for (Company c : stored) if (AtsFeeds.supports(c.getAtsType())) readAtTheirTurn.add(c.getName());
            return List.of();
        });
        IngestService ingest = mock(IngestService.class);
        when(ingest.ingest(any())).thenReturn(new IngestService.Result(0, 0, 0, List.of(), Set.of()));
        RefreshService refresh = new RefreshService(List.of(feeds, new CompanyDiscoveryStep(discovery)), ingest,
                mock(SourceRunRepository.class), TestProps.load(), mock(AdminSettings.class),
                mock(SearchBacklogService.class), mock(ClosedJobService.class), mock(TaskScheduler.class));

        // Act: one refresh of every source
        try {
            assertThat(refresh.start(null)).isTrue();
            long deadline = System.currentTimeMillis() + 10_000;
            while (refresh.running() && System.currentTimeMillis() < deadline) Thread.sleep(10);

            // Assert: the discovery runs first, so the company feeds already read Acme
            assertThat(refresh.sources()).extracting(JobSource::name).containsExactly(CompanyDiscoveryStep.NAME, "company-feeds");
            assertThat(acme.getAtsType()).isEqualTo("greenhouse");
            assertThat(readAtTheirTurn).containsExactly("Acme");
        } finally {
            refresh.stop();
        }
    }

    @Test
    void theRefreshStepChecksTheNextCompaniesAndAddsNoJobs() throws Exception {
        Company beta = company("Beta", "https://jobs.lever.co/beta");
        CompanyDiscoveryStep step = new CompanyDiscoveryStep(discovery);

        assertThat(step.fetch()).isEmpty();
        assertThat(step.name()).isEqualTo("company-discovery");
        assertThat(beta.getDiscoveryStatus()).isEqualTo(DiscoveryStatus.DETECTED);
        assertThat(beta.getAtsType()).isEqualTo("lever");
    }
}
