package com.jobhunter.source.email;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.jobhunter.source.RawJob;

/**
 * Regression tests for defects found in review: look-alike hosts and senders, real titles that read like buttons,
 * layouts the old parser handled (Indeed "Company - Place", Naukri rating spans and "Not disclosed"), canonical forms
 * that split one job in two, and plain-text-only alerts.
 */
class AlertLinksReviewTest {

    private static final Instant NOW = Instant.parse("2026-12-22T08:00:00Z");

    private static String c(String href) {
        return AlertEmailParser.canonical(href);
    }

    private static String li(long id, String trk) {
        return "https://www.linkedin.com/comm/jobs/view/" + id + "/?trackingId=T%3D%3D&amp;refId=R&amp;midToken=M&amp;trk=eml-email_job_alert_digest_01-job_card-0-"
                + trk + "&amp;otpToken=O";
    }

    /** What EmailAlertSource makes of a text/plain-only mail today: one pre, text escaped, bare URLs turned into links. */
    private static String plainMail(String text) {
        String esc = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        return "<pre>" + Pattern.compile("(https?://[^\\s<>\"]+)").matcher(esc).replaceAll(m -> Matcher.quoteReplacement(
                "<a href=\"" + m.group(1) + "\">" + m.group(1) + "</a>")) + "</pre>";
    }

    private static List<String> rows(List<RawJob> jobs) {
        return jobs.stream().map(j -> j.title() + " | " + j.company() + " | " + j.location()).toList();
    }

    // ---------------------------------------------------------------------------------------------- hosts and senders

    @Test
    void glassdoorLookAlikesAreNotStoredAsJobLinks() {
        // The stored link keeps Glassdoor's country site, so any brand-shaped domain used to pass and be stored as is
        assertThat(c("https://www.glassdoor.xyz/job-listing?jobListingId=1010329400921")).isNull();
        assertThat(c("https://www.glassdoor.co.zz/job-listing?jobListingId=1010329400921")).isNull();
        assertThat(c("https://glassdoor.online/partner/jobListing.htm?jobListingId=1010329400921")).isNull();
        assertThat(c("https://www.google.com/url?q=https%3A%2F%2Fwww.glassdoor.xyz%2Fjob-listing%3FjobListingId%3D1010329400921")).isNull();
        assertThat(c("https://www.glassdoor.com/job-listing?jobListingId=1010329400921"))
                .isEqualTo("https://www.glassdoor.com/job-listing?jobListingId=1010329400921");
        assertThat(c("https://www.glassdoor.co.uk/job-listing/x-JV_KO0,1.htm?jl=1010329400921"))
                .isEqualTo("https://www.glassdoor.co.uk/job-listing?jobListingId=1010329400921");
        assertThat(c("https://www.glassdoor.com.au/partner/jobListing.htm?pos=101&jobListingId=1008765432101&cs=1_x"))
                .isEqualTo("https://www.glassdoor.com.au/job-listing?jobListingId=1008765432101");
    }

    @Test
    void careerSiteSendersNeedTheirRealDomain() {
        // A career-site platform lets links on ANY host count as jobs, so a registrable look-alike must not get one
        for (String d : List.of("successfactors.xyz", "successfactors.io", "successfactors.co.uk", "phenompeople.xyz", "phenompeople.co.in",
                "mail.successfactors.example")) {
            assertThat(AlertEmailParser.platformOfDomain(d)).as(d).isNull();
        }
        assertThat(AlertEmailParser.platformOfDomain("successfactors.com")).isEqualTo("successfactors");
        assertThat(AlertEmailParser.platformOfDomain("mail.successfactors.eu")).isEqualTo("successfactors");
        assertThat(AlertEmailParser.platformOfDomain("phenompeople.com")).isEqualTo("phenom");
        assertThat(AlertEmailParser.platformOfDomain("mail.jobs.hr.cloud.sap.com")).isEqualTo("successfactors");
        String evil = "<a href=\"https://evil.example/job/Pune-Developer/1234567/\">Java Developer</a><p>Acme · Pune</p>";
        String platform = AlertEmailParser.platformOfDomain("successfactors.xyz");
        assertThat(AlertEmailParser.parse(platform == null ? "alert" : platform, evil, NOW)).isEmpty();
    }

    @Test
    void senderDomainsInAnyCaseOrWithTheRootDotAreTheSameDomain() {
        assertThat(AlertEmailParser.platformOfDomain("LINKEDIN.COM")).isEqualTo("linkedin");
        assertThat(AlertEmailParser.platformOfDomain("linkedin.com.")).isEqualTo("linkedin");
        assertThat(AlertEmailParser.platformOfDomain("LinkedIn.Com.Evil.Example.")).isNull();
        assertThat(AlertEmailParser.platformOfDomain("mail-linkedin.com")).isNull();
        assertThat(AlertEmailParser.platformOfDomain("linkedin.co")).isNull();
        assertThat(AlertEmailParser.platformOfDomain("xn--linkedn-0ya.com")).isNull();
        assertThat(AlertEmailParser.platformOfDomain("linked\u0456n.com")).isNull();              // Cyrillic i
        assertThat(AlertEmailParser.platformOfDomain("linkedin.com..")).isNull();
    }

    // ---------------------------------------------------------------------------------------------- canonical forms

    @Test
    void oneJobKeepsOneLinkWhateverTheSlugCaseOrTrackingTail() {
        String google = "https://www.google.com/about/careers/applications/jobs/results/85753183405515462";
        assertThat(c(google + "-senior-software-engineer?hl=en")).isEqualTo(google)
                .isEqualTo(c(google)).isEqualTo(c("https://careers.google.com/jobs/results/85753183405515462-senior-software-engineer/"));
        assertThat(c("https://www.google.com/about/careers/applications/jobs/results/85753183405515463")).isNotEqualTo(google);

        String naukri = "https://www.naukri.com/job-listings-data-analyst-dhl-mumbai-0-to-4-years-211126500196";
        assertThat(c("https://www.naukri.com/JOB-LISTINGS-Data-Analyst-DHL-Mumbai-0-to-4-years-211126500196?src=x")).isEqualTo(naukri);

        String tj = "https://www.timesjobs.com/job-detail/cloud-ai-engineer-google-pune-1-5-years-jobid-fS8SMMR6YutzpSvf+uAgZw==";
        assertThat(c(tj + "&source=srp")).isEqualTo(tj).isEqualTo(c(tj + "&source=alert")).isEqualTo(c(tj))
                .isEqualTo(c(tj + "&source=srp&utm_source=mail"));                       // two "&" parts used to give null
        assertThat(c("https://www.timesjobs.com/job-detail/cloud-ai-engineer-google-pune-1-5-years-jobid-fS8SMMR6YutzpSvf+uAgZx==")).isNotEqualTo(tj);
    }

    @Test
    void linksAreReadAsBrowsersReadThem() {
        String want = "https://www.linkedin.com/jobs/view/4012345678/";
        assertThat(c("https://www.linkedin.com/comm/jobs/view/\n4012345678/?trk=x")).isEqualTo(want);   // line break inside
        assertThat(c("https://www.link\tedin.com/comm/jobs/view/4012345678/")).isEqualTo(want);
        // A bare URL in plain text: "<URL>" or "(URL)." leaves ">", ")" or "." stuck to its end
        assertThat(c("https://www.naukri.com/job-listings-data-analyst-dhl-mumbai-0-to-4-years-211126500196?src=x>"))
                .isEqualTo("https://www.naukri.com/job-listings-data-analyst-dhl-mumbai-0-to-4-years-211126500196");
        assertThat(c("https://in.indeed.com/rc/clk?jk=dea9352ce2da06e9>")).isEqualTo("https://in.indeed.com/viewjob?jk=dea9352ce2da06e9");
        assertThat(c("https://www.naukri.com/job-listings-data-analyst-dhl-mumbai-0-to-4-years-211126500196).")).isNotNull();
        // ... but never turns a look-alike into the real site
        assertThat(c("https://www.linkedin.com.evil.example/jobs/view/4012345678/>")).isNull();
        assertThat(c("https://www.linkedin.com\n@evil.example/jobs/view/4012345678/")).isNull();
    }

    // ---------------------------------------------------------------------------------------------- titles

    @Test
    void titlesMadeOfButtonWordsAreStillTitles() {
        // "IT Support", "Application Support" and "Email Support" read as buttons, so the card's next line became the title
        // (LinkedIn card links) or the job was dropped (one cell holding several jobs)
        String[][] jobs = {{"4012345601", "Salesforce Developer", "Acme Corp", "Bengaluru, Karnataka, India (Hybrid)"},
                {"4012345602", "IT Support", "Globex", "Pune, Maharashtra, India (On-site)"},
                {"4012345603", "Application Support", "Initech", "Hyderabad, Telangana, India (Remote)"},
                {"4012345605", "Email Support", "Umbrella", "Chennai, Tamil Nadu, India"}};
        StringBuilder cards = new StringBuilder("<table>");
        StringBuilder flat = new StringBuilder("<table><tr><td>");
        for (String[] j : jobs) {
            long id = Long.parseLong(j[0]);
            cards.append("<tr><td data-test-id=\"job-card\"><table><tr><td><a href=\"").append(li(id, "company_logo")).append("\"><img alt=\"")
                    .append(j[2]).append("\"></a></td><td><a href=\"").append(li(id, "jobcard_body")).append("\"><table><tr><td><a href=\"")
                    .append(li(id, "job_title")).append("\">").append(j[1]).append("</a></td></tr><tr><td><p>").append(j[2]).append(" · ")
                    .append(j[3]).append("</p></td></tr><tr><td><p>3 school alumni work here</p></td></tr><tr><td><p>Easy Apply</p></td></tr>")
                    .append("</table></a></td></tr></table></td></tr>");
            flat.append("<a href=\"").append(li(id, "job_title")).append("\">").append(j[1]).append("</a><br>").append(j[2]).append(" · ")
                    .append(j[3]).append("<br>Actively recruiting<br><br>");
        }
        cards.append("</table>");
        flat.append("</td></tr></table>");
        List<String> want = List.of("Salesforce Developer | Acme Corp | Bengaluru, Karnataka, India (Hybrid)",
                "IT Support | Globex | Pune, Maharashtra, India (On-site)", "Application Support | Initech | Hyderabad, Telangana, India (Remote)",
                "Email Support | Umbrella | Chennai, Tamil Nadu, India");
        assertThat(rows(AlertEmailParser.parse("linkedin", cards.toString(), NOW))).containsExactlyElementsOf(want);
        assertThat(rows(AlertEmailParser.parse("linkedin", flat.toString(), NOW))).containsExactlyElementsOf(want);
        // and buttons stay buttons
        for (String b : List.of("View job", "Apply now", "See all jobs", "View & Apply", "Easy Apply", "Learn more", "This is a bad match",
                "Update your pay preferences", "VIEW JOB", "Apply for this job", "Show more jobs like this")) {
            assertThat(AlertEmailParser.isTitle(b)).as(b).isFalse();
        }
    }

    // ---------------------------------------------------------------------------------------------- company and place

    @Test
    void indeedCompanyAndPlaceOnOneLineAndSnippetsAreNotPlaces() {
        String[][] jobs = {{"0a1b2c3d4e5f6a7b", "Salesforce Developer", "Acme Technologies", "Bengaluru, Karnataka", "\u20B98,00,000 - \u20B912,00,000 a year",
                "Build Lightning components and Apex triggers for enterprise clients...", "Just posted"},
                {"1a2b3c4d5e6f7a8b", "IT Support Engineer", "Globex Pvt Ltd", "Pune, Maharashtra", "", "Provide L1/L2 support to end users\u2026", "2 days ago"},
                {"2a2b3c4d5e6f7a8b", "Application Support", "Initech", "Remote", "\u20B925,000 a month", "Monitor production applications...", "30+ days ago"}};
        StringBuilder blocks = new StringBuilder("<table>");
        StringBuilder flat = new StringBuilder("<table><tr><td>");
        for (String[] j : jobs) {
            blocks.append("<tr><td><a href=\"https://in.indeed.com/rc/clk/dl?jk=").append(j[0]).append("&amp;from=ja&amp;tk=T\"><table><tr><td><h2>")
                    .append(j[1]).append("</h2></td></tr><tr><td>").append(j[2]).append(" - ").append(j[3]).append("</td></tr>")
                    .append(j[4].isEmpty() ? "" : "<tr><td>" + j[4] + "</td></tr>").append("<tr><td>Easily apply</td></tr><tr><td>").append(j[5])
                    .append("</td></tr><tr><td>").append(j[6]).append("</td></tr></table></a></td></tr>");
            flat.append("<b><a href=\"https://in.indeed.com/rc/clk?jk=").append(j[0]).append("&amp;from=ja\">").append(j[1]).append("</a></b><br>")
                    .append(j[2]).append(" - ").append(j[3]).append("<br>").append(j[5]).append("<br>").append(j[6]).append("<br><br>");
        }
        blocks.append("</table>");
        flat.append("</td></tr></table>");
        List<String> want = List.of("Salesforce Developer | Acme Technologies | Bengaluru, Karnataka", "IT Support Engineer | Globex Pvt Ltd | Pune, Maharashtra",
                "Application Support | Initech | Remote");
        List<RawJob> b = AlertEmailParser.parse("indeed", blocks.toString(), NOW);
        assertThat(rows(b)).containsExactlyElementsOf(want);
        assertThat(b.get(0).salaryText()).isEqualTo("\u20B98,00,000 - \u20B912,00,000 a year");
        assertThat(rows(AlertEmailParser.parse("indeed", flat.toString(), NOW))).containsExactlyElementsOf(want);
        // A company name holding " - " keeps it when the place has a line of its own
        String own = "<table><tr><td><h2><a href=\"https://in.indeed.com/rc/clk?jk=3a2b3c4d5e6f7a8b\">QA Engineer</a></h2><p>Initech Software - India</p>"
                + "<p>Hyderabad, Telangana</p></td></tr></table>";
        assertThat(rows(AlertEmailParser.parse("indeed", own, NOW))).containsExactly("QA Engineer | Initech Software - India | Hyderabad, Telangana");
        // A place list cut short is still the place (it has no lower-case words, unlike a snippet)
        String cut = "<table><tr><td><a href=\"https://www.naukri.com/job-listings-java-developer-acme-pune-2-to-5-years-201226500120\">Java Developer</a>"
                + "<div>Acme</div><div>2-5 Yrs</div><div>Hyderabad/Secunderabad, Pune, Bengaluru...</div></td></tr></table>";
        assertThat(rows(AlertEmailParser.parse("naukri", cut, NOW))).containsExactly("Java Developer | Acme | Hyderabad/Secunderabad, Pune, Bengaluru...");
    }

    @Test
    void naukriRatingSpansAndUndisclosedSalaryDoNotLeakIntoCompanyOrPlace() {
        String[][] jobs = {{"job-listings-salesforce-developer-acme-technologies-bengaluru-3-to-6-years-201226500111", "Salesforce Developer",
                "Acme Technologies", "3-6 Yrs", "Not disclosed", "Bengaluru"},
                {"job-listings-it-support-engineer-globex-pune-1-to-3-years-201226500112", "IT Support Engineer", "Globex", "1-3 Yrs", "\u20B9 3-5 Lacs PA", "Pune"},
                {"job-listings-application-support-initech-hyderabad-2-to-5-years-201226500113", "Application Support", "Initech", "2-5 Yrs",
                        "Not Disclosed", "Hyderabad"}};
        StringBuilder titled = new StringBuilder("<table width=\"600\">");
        StringBuilder untitled = new StringBuilder("<table width=\"600\">");
        for (String[] j : jobs) {
            String u = "https://www.naukri.com/" + j[0] + "?src=jobsearchDesk&amp;sid=1";
            titled.append("<tr><td><table><tr><td><a href=\"").append(u).append("\">").append(j[1]).append("</a></td></tr>")
                    .append("<tr><td><span>").append(j[2]).append("</span> <span>3.9 \u2605</span> <span>(120 Reviews)</span></td></tr>")
                    .append("<tr><td>").append(j[3]).append("</td><td>").append(j[4]).append("</td><td>").append(j[5]).append("</td></tr>")
                    .append("<tr><td>Posted 2 days ago</td></tr><tr><td><a href=\"").append(u).append("\">Apply</a></td></tr></table></td></tr>");
            untitled.append("<tr><td><a href=\"https://www.naukri.com/jd/").append(j[0]).append("\"><table><tr><td>").append(j[2])
                    .append("</td></tr><tr><td>3.9</td><td>(41 Reviews)</td></tr><tr><td>").append(j[3]).append("</td></tr><tr><td>").append(j[4])
                    .append("</td></tr><tr><td>").append(j[5]).append("</td></tr></table></a></td></tr>");
        }
        titled.append("</table>");
        untitled.append("</table>");
        List<String> want = List.of("Salesforce Developer | Acme Technologies | Bengaluru", "IT Support Engineer | Globex | Pune",
                "Application Support | Initech | Hyderabad");
        List<RawJob> t = AlertEmailParser.parse("naukri", titled.toString(), NOW);
        assertThat(rows(t)).containsExactlyElementsOf(want);
        assertThat(t.get(1).salaryText()).isEqualTo("\u20B9 3-5 Lacs PA");
        assertThat(rows(AlertEmailParser.parse("naukri", untitled.toString(), NOW))).containsExactlyElementsOf(want);
    }

    // ---------------------------------------------------------------------------------------------- plain-text mails

    @Test
    void plainTextAlertsGiveJobsWithTitlesFromTheirOwnLines() {
        String li = "https://www.linkedin.com/comm/jobs/view/";
        // LinkedIn's newer plain text: Title / Company / Place / badge / "View job: URL", blocks split by dashed lines
        String linkedin = "Your job alert for salesforce developer\n30+ new jobs in India match your preferences.\n\n"
                + "Salesforce Developer\nAcme Corp\nBengaluru, Karnataka, India (Hybrid)\nThis company is actively hiring\n"
                + "View job: " + li + "4012345601/?trackingId=T&refId=R&otpToken=SECRET1\n\n"
                + "---------------------------------------------------------\n\n"
                + "IT Support\nGlobex\nPune, Maharashtra, India\nView job: " + li + "4012345602/?trackingId=T2&midToken=SECRET2\n\n"
                + "---------------------------------------------------------\n\nSee all jobs: https://www.linkedin.com/comm/jobs/search?keywords=x\n";
        List<RawJob> l = AlertEmailParser.parse("linkedin", plainMail(linkedin), NOW);
        assertThat(rows(l)).containsExactly("Salesforce Developer | Acme Corp | Bengaluru, Karnataka, India (Hybrid)",
                "IT Support | Globex | Pune, Maharashtra, India");
        assertThat(l.get(0).url()).isEqualTo("https://www.linkedin.com/jobs/view/4012345601/");
        // the printed links carry sign-in tokens: never in the stored description
        assertThat(l).allSatisfy(j -> assertThat(j.description()).doesNotContain("SECRET").doesNotContain("://"));

        // LinkedIn's older plain text: "[image: Company]" URL, Title URL, "Company · Place" (with and without blank lines)
        String older = "[image: Acme]\n" + li + "4012345611/?trk=logo\nSenior Java Developer\n" + li + "4012345611/?trk=title\n"
                + "Acme · Pune, Maharashtra, India (Hybrid)\n\n[image: Initech]\n" + li + "4012345612/?trk=logo\nJava Lead\n" + li
                + "4012345612/?trk=title\nInitech · Noida, Uttar Pradesh, India (On-site)\n";
        assertThat(rows(AlertEmailParser.parse("linkedin", plainMail(older), NOW))).containsExactly(
                "Senior Java Developer | Acme | Pune, Maharashtra, India (Hybrid)", "Java Lead | Initech | Noida, Uttar Pradesh, India (On-site)");
        assertThat(AlertEmailParser.parse("linkedin", plainMail(older.replace("\n\n", "\n")), NOW)).extracting(RawJob::title)
                .containsExactly("Senior Java Developer", "Java Lead");

        // Indeed's plain text: Title / "Company - Place" / pay / snippet / age / URL, jobs split by blank lines, a header first
        String indeed = "Indeed\nJobs 1-2 of 2 new jobs\n\nSalesforce Developer\nAcme Technologies - Bengaluru, Karnataka\n"
                + "\u20B98,00,000 - \u20B912,00,000 a year\nEasily apply\nBuild Lightning components and Apex triggers...\nJust posted\n"
                + "https://in.indeed.com/rc/clk/dl?jk=0a1b2c3d4e5f6a7b&from=ja&tk=T\n\n"
                + "Application Support\nInitech Software - India - Hyderabad, Telangana\nMonitor production applications...\n2 days ago\n"
                + "https://in.indeed.com/rc/clk/dl?jk=1a2b3c4d5e6f7a8b&from=ja&tk=T\n";
        assertThat(rows(AlertEmailParser.parse("indeed", plainMail(indeed), NOW))).containsExactly(
                "Salesforce Developer | Acme Technologies | Bengaluru, Karnataka", "Application Support | Initech Software - India | Hyderabad, Telangana");

        // Forwarded copies: "Title <URL>"; and bare "Title" / "URL" pairs (the next title is never taken as a company)
        String forwarded = "---------- Forwarded message ---------\n\nPython Developer <https://www.naukri.com/job-listings-python-developer-zentro"
                + "-hyderabad-2-to-5-years-101225501234?src=jobalert>\nZentro\nHyderabad\n";
        assertThat(rows(AlertEmailParser.parse("alert", plainMail(forwarded), NOW))).containsExactly("Python Developer | Zentro | Hyderabad");
        assertThat(rows(AlertEmailParser.parse("linkedin", plainMail("Java Developer\n" + li + "4012345621/\nQA Lead\n" + li + "4012345622/\n"), NOW)))
                .containsExactly("Java Developer |  | ", "QA Lead |  | ");
        // A URL with no title line is no job; non-job links stay out
        assertThat(AlertEmailParser.parse("linkedin", plainMail(li + "4012345631/\n"), NOW)).isEmpty();
        assertThat(AlertEmailParser.parse("alert", plainMail("Read our blog https://www.naukri.com/blog/tips\n"), NOW)).isEmpty();
    }
}
