package com.jobhunter.source.email;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jobhunter.model.ApplicationEvent.Kind;
import com.jobhunter.source.RawJob;

class EmailParsingTest {

    @Test
    void linkedinAndIndeedLinksAreMadeStable() {
        assertThat(AlertEmailParser.canonical("https://www.linkedin.com/comm/jobs/view/4012345678/?trackingId=abc&refId=x"))
                .isEqualTo("https://www.linkedin.com/jobs/view/4012345678/");
        assertThat(AlertEmailParser.canonical("https://in.indeed.com/rc/clk?jk=0a1b2c3d4e5f&from=ja"))
                .isEqualTo("https://in.indeed.com/viewjob?jk=0a1b2c3d4e5f");
        assertThat(AlertEmailParser.canonical("https://www.linkedin.com/feed/")).isNull();
    }

    @Test
    void senderIsTrustedOnlyByRealDomain() {
        assertThat(AlertEmailParser.platformOfDomain(AlertEmailParser.domainOf("LinkedIn <jobalerts-noreply@linkedin.com>"))).isEqualTo("linkedin");
        assertThat(AlertEmailParser.platformOfDomain(AlertEmailParser.domainOf("Naukri Alerts <info@naukri.com>"))).isEqualTo("naukri");
        // A fake "Naukri" display name or a look-alike domain is not trusted
        assertThat(AlertEmailParser.platformOfDomain(AlertEmailParser.domainOf("Naukri Alerts <x@evil.example>"))).isNull();
        assertThat(AlertEmailParser.platformOfDomain(AlertEmailParser.domainOf("x@naukri.com.evil.net"))).isNull();
    }

    @Test
    void alertEmailBecomesJobs() {
        String html = "<table><tr><td>"
                + "<a href='https://www.linkedin.com/comm/jobs/view/111/?trk=a'>Java Developer</a>"
                + "<p>Acme Technologies · Bengaluru, Karnataka, India</p>"
                + "<a href='https://www.linkedin.com/comm/jobs/view/111/?trk=b'>View job</a>"
                + "</td></tr><tr><td>"
                + "<a href='https://www.linkedin.com/comm/jobs/view/222/'>Salesforce Developer</a>"
                + "<p>Initech · Pune, Maharashtra, India</p>"
                + "</td></tr></table>";
        List<RawJob> jobs = AlertEmailParser.parse("linkedin", html, Instant.now());
        assertThat(jobs).hasSize(2);
        assertThat(jobs.get(0).title()).isEqualTo("Java Developer");
        assertThat(jobs.get(0).company()).isEqualTo("Acme Technologies");
        assertThat(jobs.get(0).location()).contains("Bengaluru");
        assertThat(jobs.get(0).url()).isEqualTo("https://www.linkedin.com/jobs/view/111/");
    }

    @Test
    void applicationConfirmation() {
        StatusClassifier.Result r = StatusClassifier.classify("LinkedIn <jobs-noreply@linkedin.com>",
                "Your application was sent to Acme Corp", "Your application was sent to Acme Corp for Java Developer");
        assertThat(r).isNotNull();
        assertThat(r.kind()).isEqualTo(Kind.APPLIED);
        assertThat(r.company()).isEqualTo("Acme Corp");
    }

    @Test
    void rejectionFromAnApplicantSystem() {
        StatusClassifier.Result r = StatusClassifier.classify("Acme Recruiting <no-reply@greenhouse.io>",
                "Update on your application", "Thank you for applying. Unfortunately, we have decided to move forward with other candidates.");
        assertThat(r).isNotNull();
        assertThat(r.kind()).isEqualTo(Kind.REJECTED);
        assertThat(r.company()).isEqualTo("Acme");
    }

    @Test
    void interviewInvitation() {
        StatusClassifier.Result r = StatusClassifier.classify("Initech HR <hr@initech.com>",
                "Interview invitation - Java Developer at Initech", "We would like to schedule an interview with you.");
        assertThat(r).isNotNull();
        assertThat(r.kind()).isEqualTo(Kind.INTERVIEW);
        assertThat(r.company()).isEqualTo("Initech");
    }

    @Test
    void newslettersAreIgnored() {
        assertThat(StatusClassifier.classify("Brand News <news@somebrand.com>", "Unfortunately the webinar is cancelled",
                "We will share a new date soon.")).isNull();
    }
}
