package com.jobhunter.source.email;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jobhunter.source.RawJob;

/**
 * Whole alert e-mails (synthetic, built on the layouts and link formats the research verified) turned into jobs:
 * title, company and place come from the card around each link, never made up.
 */
class AlertLinksParseTest {

    private static final Instant NOW = Instant.parse("2026-12-22T08:00:00Z");

    @Test
    void linkedinCardsWhereTheWholeCardIsOneLink() {
        // As in LinkedIn's "Jobs that match your profile" mails: <a> around logo, title, "Company · Place", pay, badge
        String html = "<table><tr><td>"
                + "<a href=\"https://www.linkedin.com/comm/jobs/view/4472850165/?trackingId=t1&amp;refId=r1&amp;lipi=l1&amp;"
                + "midToken=m1&amp;trk=eml-email_job_alert_digest_01-job_card-0-jobcard_body&amp;otpToken=o1\">"
                + "<table><tr><td><img src=\"https://media.licdn.com/logo.png\" alt=\"Acme Design Co\"></td>"
                + "<td><table><tr><td><div> Senior Designer </div></td></tr>"
                + "<tr><td><p> Acme Design Co · Bengaluru, Karnataka, India (Hybrid) </p></td></tr>"
                + "<tr><td><p>\u20B912L/yr - \u20B918L/yr</p></td></tr>"
                + "<tr><td>Easy Apply</td></tr></table></td></tr></table></a>"
                + "</td></tr><tr><td>"
                + "<a href=\"https://www.linkedin.com/comm/jobs/view/4475508686/?trackingId=t2&amp;trk=x\">"
                + "<table><tr><td><img alt=\"Nen Creative\"></td><td><div>Manager - Brand Design</div>"
                + "<p>Nen Creative · Pune, Maharashtra, India (Remote)</p></td></tr></table></a>"
                + "</td></tr></table>"
                + "<a href=\"https://www.linkedin.com/comm/jobs/search-results/?keywords=designer\">See all jobs</a>"
                + "<a href=\"https://www.linkedin.com/comm/mypreferences/u/emailunsub?action=x\">Unsubscribe</a>";
        List<RawJob> jobs = AlertEmailParser.parse("linkedin", html, NOW);
        assertThat(jobs).hasSize(2);
        assertThat(jobs.get(0).title()).isEqualTo("Senior Designer");
        assertThat(jobs.get(0).company()).isEqualTo("Acme Design Co");
        assertThat(jobs.get(0).location()).isEqualTo("Bengaluru, Karnataka, India (Hybrid)");
        assertThat(jobs.get(0).salaryText()).isEqualTo("\u20B912L/yr - \u20B918L/yr");
        assertThat(jobs.get(0).url()).isEqualTo("https://www.linkedin.com/jobs/view/4472850165/");
        assertThat(jobs.get(0).source()).isEqualTo("email:linkedin");
        // A title starting with a button-like word ("Manager") is still a title
        assertThat(jobs.get(1).title()).isEqualTo("Manager - Brand Design");
        assertThat(jobs.get(1).company()).isEqualTo("Nen Creative");
        assertThat(jobs.get(1).location()).isEqualTo("Pune, Maharashtra, India (Remote)");
    }

    @Test
    void indeedMatchMailWithEveryLinkWrapped() throws Exception {
        String view = AlertLinksCanonicalTest.cts("{\"u\":\"https://www.indeed.com/rc/clk?jk=dea9352ce2da06e9&from=em&tk=T1&bb=B\","
                + "\"m\":{\"clickThrough\":\"true\",\"clickType\":\"viewjob\"}}");
        String learn = AlertLinksCanonicalTest.cts("{\"u\":\"https://www.indeed.com/rc/clk?jk=dea9352ce2da06e9&from=em&tk=T2\"}");
        String bad = AlertLinksCanonicalTest.cts("{\"u\":\"https://match.indeed.com/invitations/not-interested?tk=T1\"}");
        String pay = AlertLinksCanonicalTest.cts("{\"u\":\"https://profile.indeed.com/preferences?from=x&open=pay\"}");
        String html = "<div style=\"display:none\">$25 - $34 an hour. Hi, your background could be a good match for this role.</div>"
                + "<table><tr><td><a href=\"" + view + "\" aria-label=\"View US English Transcriber job\"><img alt=\" \"></a></td></tr>"
                + "<tr><td><h2><a href=\"" + view + "\">US English Transcriber</a></h2></td></tr>"
                + "<tr><td><table><tr><td><p>Lionbridge</p></td></tr><tr><td><p>Remote</p></td></tr></table></td></tr>"
                + "<tr><td>Salary</td></tr><tr><td>$25 - $34 an hour</td></tr><tr><td>Job type</td></tr><tr><td>Freelance</td></tr>"
                + "<tr><td><a href=\"" + learn + "\">Learn more</a></td></tr>"
                + "<tr><td><a href=\"" + bad + "\">This is a bad match</a></td></tr>"
                + "<tr><td><a href=\"" + pay + "\">Update your pay preferences</a></td></tr></table>"
                + "<a href=\"https://www.facebook.com/Indeed\">Facebook</a>";
        List<RawJob> jobs = AlertEmailParser.parse("indeed", html, NOW);
        assertThat(jobs).hasSize(1);
        RawJob j = jobs.get(0);
        assertThat(j.title()).isEqualTo("US English Transcriber");
        assertThat(j.company()).isEqualTo("Lionbridge");
        assertThat(j.location()).isEqualTo("Remote");
        assertThat(j.salaryText()).isEqualTo("$25 - $34 an hour");
        assertThat(j.url()).isEqualTo("https://in.indeed.com/viewjob?jk=dea9352ce2da06e9");
    }

    @Test
    void indeedAlertWithTitleLinkThenCompanyAndPlace() {
        String html = "<table><tr><td><h2><a class=\"strong-text-link\" href=\"https://in.indeed.com/rc/clk/dl?jk=0a1b2c3d4e5f6a7b"
                + "&amp;from=ja&amp;tk=x&amp;alid=y\">Java Backend Developer</a></h2><p>Initech Software - India</p><p>Hyderabad, Telangana</p>"
                + "<p>Just posted</p></td></tr><tr><td><h2><a href=\"https://in.indeed.com/rc/clk?jk=1a2b3c4d5e6f7a8b&amp;from=ja\">"
                + "QA Engineer</a></h2><p>Globex</p><p>Pune, Maharashtra</p><p>3 days ago</p></td></tr></table>";
        List<RawJob> jobs = AlertEmailParser.parse("indeed", html, NOW);
        assertThat(jobs).extracting(RawJob::title).containsExactly("Java Backend Developer", "QA Engineer");
        assertThat(jobs.get(0).company()).isEqualTo("Initech Software - India");          // " - " inside a name is not split
        assertThat(jobs.get(0).location()).isEqualTo("Hyderabad, Telangana");
        assertThat(jobs.get(1).company()).isEqualTo("Globex");
        assertThat(jobs.get(1).url()).isEqualTo("https://in.indeed.com/viewjob?jk=1a2b3c4d5e6f7a8b");
    }

    @Test
    void naukriCardsWithoutTitleTakeItFromTheLink() {
        // Card links show company, rating, experience and place; the title is only in the link's slug
        String html = "<table width=\"600\"><tr><td>"
                + "<a href=\"https://www.naukri.com/jd/job-listings-full-stack-developer-brightloop-technologies-bengaluru-0-to-2-years"
                + "-161226500111?src=jobsearchDesk&amp;sid=17345&amp;xp=1&amp;px=1\">"
                + "<table><tr><td class=\"cart_heading\">Brightloop Technologies</td></tr>"
                + "<tr><td><a href=\"https://www.ambitionbox.com/reviews/brightloop-reviews\">3.9</a></td><td>(41 Reviews)</td></tr>"
                + "<tr><td>0-2 Yrs</td></tr><tr><td class=\"cart_subheading\">Bengaluru</td></tr></table></a>"
                + "</td></tr><tr><td>"
                + "<a href=\"https://www.naukri.com/jd/job-listings-intern-software-development-quanta-labs-pune-hybrid-0-to-1-years"
                + "-151226004422?src=jobsearchDesk\"><table><tr><td class=\"cart_heading\">Quanta Labs</td></tr>"
                + "<tr><td>0-1 Yrs</td></tr><tr><td class=\"cart_subheading\">Pune(Hybrid)</td></tr></table></a>"
                + "</td></tr><tr><td>"
                + "<table><tr><td><a href=\"https://www.naukri.com/jd/job-listings-react-developer-pixelmint-chennai-1-to-3-years"
                + "-141226907788?src=jobsearchDesk\">React Developer</a></td></tr></table>"
                + "<a href=\"https://www.naukri.com/jd/job-listings-react-developer-pixelmint-chennai-1-to-3-years-141226907788\">"
                + "<table><tr><td class=\"cart_heading\">PixelMint</td></tr><tr><td>1-3 Yrs</td></tr>"
                + "<tr><td class=\"cart_subheading\">Chennai</td></tr></table></a>"
                + "</td></tr></table>"
                + "<a href=\"https://www.naukri.com/mnjuser/recommendedjobs\">View all jobs</a>"
                + "<a href=\"https://www.naukri.com/mnjuser/unsubscribe\">Unsubscribe</a>";
        List<RawJob> jobs = AlertEmailParser.parse("naukri", html, NOW);
        assertThat(jobs).extracting(RawJob::title)
                .containsExactly("Full Stack Developer", "Intern Software Development", "React Developer");
        assertThat(jobs).extracting(RawJob::company).containsExactly("Brightloop Technologies", "Quanta Labs", "PixelMint");
        assertThat(jobs).extracting(RawJob::location).containsExactly("Bengaluru", "Pune(Hybrid)", "Chennai");
        assertThat(jobs.get(0).url())
                .isEqualTo("https://www.naukri.com/job-listings-full-stack-developer-brightloop-technologies-bengaluru-0-to-2-years-161226500111");
    }

    @Test
    void naukriCardsWithTitleLinks() {
        String html = "<div class=\"jobs\"><table><tr><td>"
                + "<a href=\"https://www.naukri.com/job-listings-python-developer-zentro-hyderabad-2-to-5-years-101225501234?src=jobalert"
                + "&amp;sid=1\">Python Developer</a><div>Zentro</div><div>2-5 Yrs</div><div>\u20B9 8-14 Lacs PA</div><div>Hyderabad</div>"
                + "<a href=\"https://www.naukri.com/job-listings-python-developer-zentro-hyderabad-2-to-5-years-101225501234?src=jobalert\">"
                + "Apply</a></td></tr></table>"
                + "<table><tr><td><a href=\"https://www.naukri.com/job-listings-backend-developer-kitebox-chennai-1-to-3-years-091225009876"
                + "?src=jobalert\">Backend Developer</a><div>Kitebox Technologies Private Limited</div><div>1-3 Yrs</div>"
                + "<div>Chennai</div></td></tr></table></div>"
                + "<a href=\"https://www.naukri.com/mnjuser/profile\">Update profile</a>";
        List<RawJob> jobs = AlertEmailParser.parse("naukri", html, NOW);
        assertThat(jobs).hasSize(2);
        assertThat(jobs.get(0).title()).isEqualTo("Python Developer");
        assertThat(jobs.get(0).company()).isEqualTo("Zentro");
        assertThat(jobs.get(0).location()).isEqualTo("Hyderabad");
        assertThat(jobs.get(0).salaryText()).isEqualTo("\u20B9 8-14 Lacs PA");
        assertThat(jobs.get(1).title()).isEqualTo("Backend Developer");
        assertThat(jobs.get(1).company()).isEqualTo("Kitebox Technologies Private Limited");
        assertThat(jobs.get(1).location()).isEqualTo("Chennai");
    }

    @Test
    void flatListOfJobsInOneCell() {
        String html = "<td><b><a href=\"https://www.naukri.com/job-listings-sap-abap-consultant-acme-pune-3-to-6-years-201226000001\">"
                + "SAP ABAP Consultant (3-6 yrs.)</a></b><br>Acme Consulting<br>(Pune)<br>Good knowledge of ABAP...<br>"
                + "<a href=\"https://www.naukri.com/job-listings-sap-abap-consultant-acme-pune-3-to-6-years-201226000001\">View &amp; Apply</a><br>"
                + "<b><a href=\"https://www.naukri.com/job-listings-java-lead-globex-noida-8-to-12-years-201226000002\">"
                + "Java Lead (8-12 yrs.)</a></b><br>Globex<br>(Noida)<br></td>";
        List<RawJob> jobs = AlertEmailParser.parse("naukri", "<table><tr>" + html + "</tr></table>", NOW);
        assertThat(jobs).extracting(RawJob::title).containsExactly("SAP ABAP Consultant (3-6 yrs.)", "Java Lead (8-12 yrs.)");
        assertThat(jobs).extracting(RawJob::company).containsExactly("Acme Consulting", "Globex");
        assertThat(jobs).extracting(RawJob::location).containsExactly("Pune", "Noida");
    }

    @Test
    void internshalaDigestThroughAmazonSesLinks() {
        String ses = "https://et.internshala.com/CL0/https:%2F%2Finternshala.com%2Fjob%2Fdetail%2Fbackend-engineer-nodejs-job-at-habyt"
                + "1782174614%3Futm_source=student_digest/1/010901a28eab9559-91ffefff-431d-45d5-80fa-eda0e0dde058-000000/tsa7Y8T7c6";
        String html = "<table><tr><td><a href=\"" + ses + "\">Backend Engineer (Node.js)</a><div>Habyt</div><div>Remote</div></td></tr>"
                + "<tr><td><a href=\"https://et.internshala.com/CL0/https:%2F%2Finternshala.com%2Fjobs%3Futm_source=student_digest/1/0109/x\">"
                + "View all jobs</a></td></tr></table>";
        List<RawJob> jobs = AlertEmailParser.parse("internshala", html, NOW);
        assertThat(jobs).hasSize(1);
        assertThat(jobs.get(0).title()).isEqualTo("Backend Engineer (Node.js)");
        assertThat(jobs.get(0).company()).isEqualTo("Habyt");
        assertThat(jobs.get(0).url()).isEqualTo("https://internshala.com/job/detail/backend-engineer-nodejs-job-at-habyt1782174614");
    }

    @Test
    void companyCareerSiteAlerts() {
        String workday = "<p>New jobs for your alert</p><ul><li><a href=\"https://utaustin.wd1.myworkdayjobs.com/UTstaff/job/AUSTIN-TX/"
                + "Software-Developer_R_00012345?source=JobAlert\">Software Developer</a> - AUSTIN, TX</li></ul>";
        List<RawJob> wd = AlertEmailParser.parse("workday", "myworkday.com", workday, NOW);
        assertThat(wd).hasSize(1);
        assertThat(wd.get(0).url()).isEqualTo("https://utaustin.wd1.myworkdayjobs.com/UTstaff/job/AUSTIN-TX/Software-Developer_R_00012345");

        String sf = "<table><tr><td><a href=\"https://jobs.fraunhofer.de/job/Chemnitz-Initiativbewerbung-administrative-Fachkr%C3%A4fte-09126"
                + "/765197101/?feedId=1\">Initiativbewerbung administrative Fachkr\u00e4fte</a></td></tr><tr><td>Chemnitz, DE</td></tr></table>";
        assertThat(AlertEmailParser.parse("successfactors", "mail.jobs.hr.cloud.sap.com", sf, NOW)).hasSize(1);
        assertThat(AlertEmailParser.parse("alert", "evil.example", sf, NOW)).isEmpty();     // generic shape, unrelated sender

        String phenom = "<div><a href=\"https://careers.adobe.com/us/en/job/R174156/Senior-Partner-Sales-Manager?utm_source=alert\">"
                + "Senior Partner Sales Manager</a></div><div>Bangalore, India</div>";
        List<RawJob> ph = AlertEmailParser.parse("alert", "adobe.com", phenom, NOW);
        assertThat(ph).hasSize(1);
        assertThat(ph.get(0).url()).isEqualTo("https://careers.adobe.com/us/en/job/R174156/Senior-Partner-Sales-Manager");
        assertThat(AlertEmailParser.parse("alert", phenom, NOW)).isEmpty();
    }

    @Test
    void sameJobInTwoAlertsGetsTheSameLinkAndDifferentJobsStayApart() {
        String a = "<a href=\"https://www.linkedin.com/comm/jobs/view/4012345678/?trackingId=AAA&amp;refId=1\">Java Developer</a><p>Acme · Pune</p>";
        String b = "<a href=\"https://in.linkedin.com/jobs/view/java-developer-at-acme-4012345678?refId=2&amp;trk=x\">Java Developer</a>"
                + "<p>Acme · Pune</p>";
        String other = "<a href=\"https://www.linkedin.com/comm/jobs/view/4012345679/?trackingId=AAA\">Java Developer</a><p>Acme · Pune</p>";
        String u1 = AlertEmailParser.parse("linkedin", a, NOW).get(0).url();
        String u2 = AlertEmailParser.parse("linkedin", b, NOW).get(0).url();
        String u3 = AlertEmailParser.parse("linkedin", other, NOW).get(0).url();
        assertThat(u1).isEqualTo(u2).isNotEqualTo(u3);
        assertThat(u1).doesNotContain("trackingId").doesNotContain("refId");
    }

    @Test
    void mailsWithoutJobLinksGiveNothing() {
        String html = "<p>Your weekly newsletter</p><a href=\"https://www.naukri.com/blog/interview-tips\">Read more</a>"
                + "<a href=\"https://www.linkedin.com/comm/feed/\">Home</a><a href=\"https://play.google.com/store/apps/details?id=x\">App</a>"
                + "<a href=\"https://evil.example/www.linkedin.com/jobs/view/4012345678/\">Java Developer</a>";
        assertThat(AlertEmailParser.parse("alert", html, NOW)).isEmpty();
        assertThat(AlertEmailParser.parse("linkedin", "", NOW)).isEmpty();
    }
}
