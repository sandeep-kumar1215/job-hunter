package com.jobhunter.source.email;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.Test;

/** Job links from alert e-mails: canonical form per platform, wrapper decoding, non-job links and look-alike hosts. */
class AlertLinksCanonicalTest {

    private static String c(String href) {
        return AlertEmailParser.canonical(href);
    }

    /** An Indeed cts.indeed.com/v3 link: base64url(gzip(JSON)) + "/" + signature, as in real Indeed match mails. */
    static String cts(String json) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bo)) {
            gz.write(json.getBytes(StandardCharsets.UTF_8));
        }
        return "https://cts.indeed.com/v3/" + Base64.getUrlEncoder().withoutPadding().encodeToString(bo.toByteArray()) + "/Sig4x9QpZ";
    }

    // ---------------------------------------------------------------------------------------------- job boards

    @Test
    void linkedin() {
        String a = c("https://www.linkedin.com/comm/jobs/view/4472850165/?trackingId=t%3D%3D&refId=r1&lipi=urn%3Ali%3Apage%3A"
                + "email_email_job_alert_digest_01&midToken=AQx&midSig=0y&trk=eml-email_job_alert_digest_01-job_card-0-jobcard_body"
                + "&trkEmail=eml-x&eid=e1&otpToken=OTP1");
        String b = c("https://www.linkedin.com/comm/jobs/view/4472850165/?trackingId=other&trk=eml-email_job_alert_digest_01-job_card-0-company_logo");
        assertThat(a).isEqualTo("https://www.linkedin.com/jobs/view/4472850165/").isEqualTo(b);
        assertThat(c("https://in.linkedin.com/jobs/view/senior-java-developer-at-acme-4012345678/?refId=x"))
                .isEqualTo("https://www.linkedin.com/jobs/view/4012345678/");
        assertThat(c("https://www.linkedin.com/jobs/view/4475508686")).isNotEqualTo(a);
        // header / footer links of the same mail
        assertThat(c("https://www.linkedin.com/comm/jobs/search-results/?keywords=designer&savedSearchId=99&refId=r")).isNull();
        assertThat(c("https://www.linkedin.com/comm/jobs/alerts?lipi=x&midToken=y")).isNull();
        assertThat(c("https://www.linkedin.com/comm/mypreferences/u/emailunsub?action=unsub&lipi=x")).isNull();
        assertThat(c("https://www.linkedin.com/help/linkedin/answer/67?lang=en")).isNull();
        assertThat(c("https://www.linkedin.com/comm/in/me/edit/topcard/?lipi=x")).isNull();
    }

    @Test
    void indeedDirectAndWrapped() throws Exception {
        String want = "https://in.indeed.com/viewjob?jk=dea9352ce2da06e9";
        assertThat(c("https://in.indeed.com/rc/clk/dl?jk=dea9352ce2da06e9&from=ja&qd=q1&rd=r1&tk=1h2&alid=55&bb=b1&tmtk=t1"))
                .isEqualTo(want);
        assertThat(c("https://www.indeed.com/viewjob?jk=dea9352ce2da06e9&from=ja")).isEqualTo(want);
        assertThat(c("https://in.indeed.com/m/viewjob?jk=dea9352ce2da06e9")).isEqualTo(want);
        // Match mails wrap every link in cts.indeed.com/v3/{base64url gzip JSON}; "u" is the target
        assertThat(c(cts("{\"u\":\"https://www.indeed.com/rc/clk?jk=dea9352ce2da06e9&from=em&tk=T1&bb=B&xkcb=X&rjptk=R\","
                + "\"m\":{\"accountId\":\"A\",\"aggJobId\":\"G\",\"clickThrough\":\"true\",\"clickType\":\"viewjob\",\"tk\":\"T1\"}}")))
                .isEqualTo(want);
        // ... and also their profile / "bad match" / pause links, which are not jobs
        assertThat(c(cts("{\"u\":\"https://profile.indeed.com/preferences?from=x&open=pay\",\"m\":{}}"))).isNull();
        assertThat(c(cts("{\"u\":\"https://match.indeed.com/invitations/not-interested?tk=T1\",\"m\":{}}"))).isNull();
        assertThat(c(cts("{\"u\":\"javascript:alert(1)\"}"))).isNull();
        assertThat(c("https://cts.indeed.com/v3/!!!!notbase64!!!!/sig")).isNull();
        assertThat(c("https://cts.indeed.com/v3/" + Base64.getUrlEncoder().encodeToString("not gzip or json at all".getBytes()) + "/s"))
                .isNull();
        assertThat(c("https://in.indeed.com/rc/clk?jk=1111222233334444")).isNotEqualTo(want);
        assertThat(c("https://in.indeed.com/pagead/clk?ad=-6NYlbfkN0Abc&from=ja")).isNull();     // sponsored, no job key
        assertThat(c("https://in.indeed.com/jobs?q=java&l=Pune")).isNull();
        assertThat(c("https://in.indeed.com/rc/clk?vjk=dea9352ce2da06e9")).isNull();
    }

    @Test
    void naukriDirectAndWrapped() {
        String want = "https://www.naukri.com/job-listings-data-analyst-dhl-mumbai-0-to-4-years-211126500196";
        assertThat(c("https://www.naukri.com/job-listings-data-analyst-dhl-mumbai-0-to-4-years-211126500196?src=jobsearchDesk"
                + "&sid=17345&xp=1&px=1&nignbevent_src=jobsearchDeskGNB&utm_source=mail")).isEqualTo(want);
        assertThat(c("https://www.naukri.com/jd/job-listings-data-analyst-dhl-mumbai-0-to-4-years-211126500196?src=applyConfirmation"))
                .isEqualTo(want);
        // dl.naukri.com/?data={user ids}&redirect={target}: only the target is used
        assertThat(c("https://dl.naukri.com/?data=%7B%22userId%22%3A%22123%22%2C%22encEmail%22%3A%22x%22%7D&redirect="
                + "https%3A%2F%2Fwww.naukri.com%2Fjd%2Fjob-listings-data-analyst-dhl-mumbai-0-to-4-years-211126500196%3Fsrc%3Dmail"))
                .isEqualTo(want);
        assertThat(c("https://www.naukri.com/nlogin/login?URL=https%3A%2F%2Fwww.naukri.com%2Fjob-listings-data-analyst-dhl-mumbai"
                + "-0-to-4-years-211126500196%3Fsrc%3Drmj&uId=U123&showLB=1&utm_campaign=broadcast_rmj")).isEqualTo(want);
        assertThat(c("https://www.naukri.com/job-listings-data-analyst-dhl-mumbai-0-to-4-years-211126500197")).isNotEqualTo(want);
        assertThat(c("https://www.naukri.com/mnjuser/recommendedjobs")).isNull();
        assertThat(c("https://www.naukri.com/mnjuser/unsubscribe")).isNull();
        assertThat(c("https://my.naukri.com/AL/ResdexRMJMail/abc?utm_campaign=broadcast_rmj")).isNull();
        assertThat(c("https://www.naukri.com/durl/Ab12Cd")).isNull();
        assertThat(c("https://www.naukri.com/job-listings-java-developer")).isNull();
        assertThat(c("https://dl.naukri.com/?data=x&redirect=https%3A%2F%2Fwww.naukri.com%2Fmnjuser%2Fprofile")).isNull();
    }

    @Test
    void indianBoards() {
        assertThat(c("https://www.instahyre.com/job-435224-java-backend-engineer-at-walmart-global-tech-india-bangalore/"
                + "?utm_source=direct&utm_medium=email&utm_campaign=candidate_signup"))
                .isEqualTo("https://www.instahyre.com/job-435224-java-backend-engineer-at-walmart-global-tech-india-bangalore/")
                .isEqualTo(c("https://instahyre.com/job-435224-java-backend-engineer-at-walmart-global-tech-india-bangalore"));
        assertThat(c("https://www.foundit.in/job/equity-research-analyst-pinegap-ai-bengaluru-bangalore-51220215?searchId=s1"))
                .isEqualTo("https://www.foundit.in/job/equity-research-analyst-pinegap-ai-bengaluru-bangalore-51220215");
        assertThat(c("https://www.foundit.in/seeker-profile/single-page-registration?utm_source=scout&jobid=157144223"
                + "&spl=IN_paid_display_direct_acq_affiliate_scout")).isNull();
        assertThat(c("https://www.shine.com/jobs/azure-cloud-devops/innominds-software/20086310?utm_medium=email&from_autologin=True"))
                .isEqualTo("https://www.shine.com/jobs/azure-cloud-devops/innominds-software/20086310");
        assertThat(c("https://www.shine.com/jobs/java-developer-jobs")).isNull();
        assertThat(c("https://apna.co/job/pune/sales-manager-112943921?utm_source=mail"))
                .isEqualTo("https://apna.co/job/pune/sales-manager-112943921");
        assertThat(c("https://internshala.com/job/detail/remote-backend-engineer-nodejs-job-at-habyt1782174614?utm_source=student_digest"))
                .isEqualTo("https://internshala.com/job/detail/remote-backend-engineer-nodejs-job-at-habyt1782174614");
        assertThat(c("https://internshala.com/internship/detail/digital-marketing-internship-in-hyderabad-at-joon-specialty-coffee1793470223"))
                .isEqualTo("https://internshala.com/internship/detail/digital-marketing-internship-in-hyderabad-at-joon-specialty-coffee1793470223");
        assertThat(c("https://unstop.com/jobs/business-development-manager-google-1834880?utm_source=Jobs&utm_medium=D2C-Newsletters"
                + "&utm_campaign=Exclusive&ref=nldexlin")).isEqualTo("https://unstop.com/jobs/business-development-manager-google-1834880");
        assertThat(c("https://unstop.com/competitions/case-quest-e-summit-27-iit-roorkee-1832277")).isNull();
        assertThat(c("https://unstop.com/o/AbC123x")).isNull();
        assertThat(c("https://www.freshersworld.com/jobs/software-engineer-jobs-opening-in-acme-at-bangalore-1234567?src=alert"))
                .isEqualTo("https://www.freshersworld.com/jobs/software-engineer-jobs-opening-in-acme-at-bangalore-1234567");
        assertThat(c("https://www.hirist.tech/j/ai-engineer-1643614?jobPos=4"))
                .isEqualTo("https://www.hirist.tech/j/ai-engineer-1643614")
                .isEqualTo(c("https://hirist.com/j/ai-engineer-1643614"));
        assertThat(c("https://www.iimjobs.com/j/iiit-manager-placements-1648777?ref=mail"))
                .isEqualTo("https://www.iimjobs.com/j/iiit-manager-placements-1648777");
        assertThat(c("https://cutshort.io/job/Inside-Sales-Executive-fresher-Indore-Instamedz-X9GJp44u?utm_source=email"))
                .isEqualTo("https://cutshort.io/job/Inside-Sales-Executive-fresher-Indore-Instamedz-X9GJp44u");
    }

    @Test
    void timesJobsAlertLinksLoseTheSignInToken() {
        String link = c("http://www.timesjobs.com/candidate/AutoLogin.html?target=JobAlertJobDetails&adId=49863640"
                + "&alt=zGOyRdfOco99%2BxD%2FRo2BA&fromTJ=alert&trackingId=794051337&featureId=7");
        assertThat(link).isEqualTo("https://www.timesjobs.com/candidate/AutoLogin.html?target=JobAlertJobDetails&adId=49863640");
        assertThat(link).doesNotContain("alt=");
        assertThat(c("https://www.timesjobs.com/candidate/AutoLogin.html?target=JobAlertJobDetails&alt=x")).isNull();
        // "&source=srp" is tracking written into the path: dropped, so the same job from two places is one job
        assertThat(c("https://www.timesjobs.com/job-detail/cloud-ai-engineer-google-hyderabadsecunderabad-pune-1-5-years-jobid-"
                + "fS8SMMR6YutzpSvf+uAgZw==&source=srp"))
                .isEqualTo("https://www.timesjobs.com/job-detail/cloud-ai-engineer-google-hyderabadsecunderabad-pune-1-5-years-jobid-"
                        + "fS8SMMR6YutzpSvf+uAgZw==");
    }

    @Test
    void globalBoards() {
        assertThat(c("https://wellfound.com/jobs/1870311-backend-engineer-python-django?utm_campaign=x"))
                .isEqualTo("https://wellfound.com/jobs/1870311-backend-engineer-python-django");
        assertThat(c("https://wellfound.com/u/someone")).isNull();
        String gd = "https://www.glassdoor.co.in/job-listing?jobListingId=1010329400921";
        assertThat(c("https://glassdoor.co.in/job-listing?jobListingId=1010329400921&utm_source=x")).isEqualTo(gd);
        assertThat(c("https://www.glassdoor.co.in/job-listing/senior-java-developer-acme-JV_IC2940587_KO0,21_KE22,26.htm"
                + "?jl=1010329400921&src=GD_JOB_AD")).isEqualTo(gd);
        assertThat(c("https://www.glassdoor.co.in/Reviews/Glencore-Reviews-E12231.htm")).isNull();
        assertThat(c("https://www.turing.com/remote-developer-jobs/j/senior-backend-engineer-31698?utm_source=x"))
                .isEqualTo("https://www.turing.com/remote-developer-jobs/j/senior-backend-engineer-31698")
                .isEqualTo(c("https://www.turing.com/es/remote-developer-jobs/j/senior-backend-engineer-31698"));
        assertThat(c("https://www.turing.com/jobs/remote-python-jobs")).isNull();
        assertThat(c("https://hasjob.co/insiders.agency/l0kwb")).isEqualTo("https://hasjob.co/insiders.agency/l0kwb");
        assertThat(c("https://hasjob.co/")).isNull();
        assertThat(c("https://www.google.com/about/careers/applications/jobs/results/85753183405515462-senior-software-engineer?hl=en"))
                .isEqualTo("https://www.google.com/about/careers/applications/jobs/results/85753183405515462");
        assertThat(c("https://careers.google.com/jobs/results/85753183405515462/"))
                .isEqualTo("https://www.google.com/about/careers/applications/jobs/results/85753183405515462");
        assertThat(c("https://c.gle/AbCdEf12")).isNull();
        assertThat(c("https://job-boards.greenhouse.io/acme/jobs/4567890?gh_src=mail"))
                .isEqualTo("https://job-boards.greenhouse.io/acme/jobs/4567890");
        assertThat(c("https://jobs.lever.co/acme/0f1e2d3c-4b5a-6978-8a9b-0c1d2e3f4a5b/apply?lever-source=mail"))
                .isEqualTo("https://jobs.lever.co/acme/0f1e2d3c-4b5a-6978-8a9b-0c1d2e3f4a5b");
        assertThat(c("https://www.amazon.jobs/en/jobs/2871234/software-development-engineer?cmpid=mail"))
                .isEqualTo("https://www.amazon.jobs/en/jobs/2871234/software-development-engineer");
    }

    @Test
    void workday() {
        String want = "https://salesforce.wd12.myworkdayjobs.com/External_Career_Site/job/California---San-Francisco/"
                + "Principal-Member-of-Technical-Staff---Core-Migration_JR371615";
        assertThat(c(want + "?source=jobalert")).isEqualTo(want);
        assertThat(c("https://salesforce.wd12.myworkdayjobs.com/en-US/External_Career_Site/job/California---San-Francisco/"
                + "Principal-Member-of-Technical-Staff---Core-Migration_JR371615/")).isEqualTo(want);
        assertThat(c("https://salesforce.wd12.myworkdayjobs.com/External_Career_Site/job/California---San-Francisco/"
                + "Principal-Member-of-Technical-Staff---Core-Migration_JR371616")).isNotEqualTo(want);
        assertThat(c("https://salesforce.wd12.myworkdayjobs.com/External_Career_Site")).isNull();
    }

    @Test
    void careerSitePagesOnlyFromThatSystemOrThatCompany() {
        String sf = "https://jobs.fraunhofer.de/job/Chemnitz-Initiativbewerbung-administrative-Fachkr%C3%A4fte-09126/765197101/";
        assertThat(c(sf)).isNull();                                                             // generic shape: not on its own
        assertThat(AlertEmailParser.canonical(sf + "?feedId=1", "successfactors", "mail.jobs.hr.cloud.sap.com")).isEqualTo(sf);
        assertThat(AlertEmailParser.canonical(sf, "alert", "fraunhofer.de")).isEqualTo(sf);    // the company's own mail
        assertThat(AlertEmailParser.canonical(sf, "alert", "evil.example")).isNull();
        String phenom = "https://careers.adobe.com/us/en/job/R174156/Senior-Partner-Sales-Manager";
        assertThat(AlertEmailParser.canonical(phenom + "?utm_source=alert", "alert", "adobe.com")).isEqualTo(phenom);
        assertThat(AlertEmailParser.canonical(phenom, "phenom", "phenompeople.com")).isEqualTo(phenom);
        assertThat(AlertEmailParser.canonical(phenom, "linkedin", "linkedin.com")).isNull();
        String ef = "https://careers.qualcomm.com/careers/job/446721549250-embedded-ml-staff-engineer";
        assertThat(AlertEmailParser.canonical(ef + "?domain=qualcomm.com&utm_source=x", "alert", "qualcomm.com"))
                .isEqualTo(ef + "?domain=qualcomm.com");
        assertThat(c("https://autodesk.eightfold.ai/careers/job/446721549250?domain=autodesk.com&hl=en"))
                .isEqualTo("https://autodesk.eightfold.ai/careers/job/446721549250?domain=autodesk.com");
        assertThat(c("https://autodesk.eightfold.ai/vsimp?d=.eJwVjDEOgCAMAP_SWU2pFAyTPzEEiTSCDhgX49_F8e6Se6DUbZEVnNJaI1u2RjF1EIuXDA5KlFUiIeK8")).isNull();
    }

    // ---------------------------------------------------------------------------------------------- wrappers

    @Test
    void decodableClickWrappers() {
        // Amazon SES custom click domain (seen on et.internshala.com): /CL0/{url-encoded target}/1/{message}/{signature}
        assertThat(c("https://et.internshala.com/CL0/https:%2F%2Finternshala.com%2Fjob%2Fdetail%2Fremote-backend-engineer-nodejs"
                + "-job-at-habyt1782174614%3Futm_source=student_digest%26utm_medium=email/1/010901a28eab9559-91ffefff-431d-45d5"
                + "-80fa-eda0e0dde058-000000/tsa7Y8T7c6"))
                .isEqualTo("https://internshala.com/job/detail/remote-backend-engineer-nodejs-job-at-habyt1782174614");
        // the real digest link points at the job list, which is not one job
        assertThat(c("https://et.internshala.com/CL0/https:%2F%2Finternshala.com%2Fjobs%3Futm_source=student_digest/1/010901a28eab9559"
                + "-91ffefff-431d-45d5-80fa-eda0e0dde058-000000/tsa7Y8T7c6")).isNull();
        assertThat(c("https://et.example.com/CL0/javascript:alert(1)/1/abc/def")).isNull();
        assertThat(c("https://abcd.r.us-east-1.awstrack.me/L0/https:%2F%2Fwww.hirist.tech%2Fj%2Fai-engineer-1643614/1/0100/sig="))
                .isEqualTo("https://www.hirist.tech/j/ai-engineer-1643614");
        // Gmail / Google redirect, Outlook Safe Links, and a double-encoded target
        assertThat(c("https://www.google.com/url?q=https://www.linkedin.com/comm/jobs/view/4012345678/?trk%3Dx&sa=D&source=editors&usg=AOv"))
                .isEqualTo("https://www.linkedin.com/jobs/view/4012345678/");
        assertThat(c("https://apc01.safelinks.protection.outlook.com/?url=https%3A%2F%2Fwww.naukri.com%2Fjob-listings-data-analyst-dhl"
                + "-mumbai-0-to-4-years-211126500196%3Fsrc%3Dmail&data=05%7C02%7C&sdata=abc&reserved=0"))
                .isEqualTo("https://www.naukri.com/job-listings-data-analyst-dhl-mumbai-0-to-4-years-211126500196");
        assertThat(c("https://www.google.com/url?q=https%253A%252F%252Fwww.linkedin.com%252Fjobs%252Fview%252F4012345678%252F"))
                .isEqualTo("https://www.linkedin.com/jobs/view/4012345678/");
        assertThat(c("https://www.google.com/url?q=javascript%3Aalert(1)")).isNull();
        assertThat(c("https://www.google.com/search?q=java+jobs+in+pune")).isNull();
    }

    @Test
    void opaqueWrappersAndNonJobLinksAreSkipped() {
        assertThat(c("https://link.internshala.com/v1/emailclick?q=eyJhIjoxfQ")).isNull();                    // MoEngage
        assertThat(c("https://link.internshala.com/v1/emailopen?q=eyJhIjoxfQ")).isNull();                     // open pixel
        assertThat(c("https://unstop_x.api-03.moengage.com/v1/emailclick?q=abc")).isNull();
        assertThat(c("http://delivery.jobsalert.shine.com/TPSJKYVXQ?id=abc123")).isNull();                   // Netcore
        assertThat(c("https://delivery.iimjobs.com/FDTJAOP?id=xyz")).isNull();
        assertThat(c("https://instahyremarketing.com/Sendy//l/1EZdq0wrz7TbGcdH892i8mbQ/zKDsVVAw5AVnwW0qpvU7Rg/SDZ50wJc4oeP7CFsrFu763vg"))
                .isNull();
        assertThat(c("https://u123.ct.sendgrid.net/ls/click?upn=u001.abc-2Bdef")).isNull();                  // SendGrid
        assertThat(c("https://acme.us1.list-manage.com/track/click?u=4e5f6a&id=7b8c&e=9d0e")).isNull();      // Mailchimp
        assertThat(c("https://www.facebook.com/sharer/sharer.php?u=https%3A%2F%2Fwww.linkedin.com%2Fjobs%2Fview%2F4012345678%2F"))
                .isNull();
        assertThat(c("https://twitter.com/intent/tweet?url=https%3A%2F%2Fwww.foundit.in%2Fjob%2Fx-51220215")).isNull();
        assertThat(c("https://play.google.com/store/apps/details?id=naukriApp.appModules.login")).isNull();
        assertThat(c("https://apps.apple.com/in/app/naukri-com/id482877505")).isNull();
        assertThat(c("https://go.onelink.me/3430878774?af_xp=x&pid=email&c=i2a")).isNull();
        assertThat(c("mailto:jobs-noreply@linkedin.com")).isNull();
        assertThat(c("javascript:void(0)")).isNull();
        assertThat(c("#top")).isNull();
        assertThat(c("")).isNull();
    }

    @Test
    void lookAlikeHostsAndUrlTricksGetNothing() {
        assertThat(c("https://www.linkedin.com.evil.example/jobs/view/4012345678/")).isNull();
        assertThat(c("https://www.naukri.com.evil.example/job-listings-data-analyst-dhl-mumbai-0-to-4-years-211126500196")).isNull();
        assertThat(c("https://evil.example/www.naukri.com/job-listings-data-analyst-dhl-mumbai-0-to-4-years-211126500196")).isNull();
        assertThat(c("https://evil.example/redirect/linkedin.com/jobs/view/4012345678/")).isNull();
        assertThat(c("https://www.linkedin.com@evil.example/jobs/view/4012345678/")).isNull();
        assertThat(c("https://evil.example\\@www.linkedin.com/jobs/view/4012345678/")).isNull();
        assertThat(c("https://myworkdayjobs.com.evil.example/Site/job/Pune/Dev_R1")).isNull();
        assertThat(c("https://indeed.evil.example/viewjob?jk=dea9352ce2da06e9")).isNull();
        assertThat(c("https://glassdoor.evil.example/job-listing?jobListingId=1010329400921")).isNull();
    }

    // ---------------------------------------------------------------------------------------------- senders

    @Test
    void verifiedSendersMapToTheirPlatform() {
        assertThat(platform("LinkedIn Job Alerts <jobalerts-noreply@linkedin.com>")).isEqualTo("linkedin");
        assertThat(platform("LinkedIn <jobs-noreply@linkedin.com>")).isEqualTo("linkedin");
        assertThat(platform("Indeed <donotreply@jobalert.indeed.com>")).isEqualTo("indeed");
        assertThat(platform("Indeed <donotreply@match.indeed.com>")).isEqualTo("indeed");
        assertThat(platform("Indeed <no-reply@indeedemail.com>")).isEqualTo("indeed");
        assertThat(platform("Naukri Alerts <naukrialerts@naukri.com>")).isEqualTo("naukri");
        assertThat(platform("Job Alerts from Google <notify-noreply@google.com>")).isEqualTo("google");
        assertThat(platform("UT Austin <utaustin@myworkday.com>")).isEqualTo("workday");
        assertThat(platform("Careers <jobalerts@mail.jobs.hr.cloud.sap.com>")).isEqualTo("successfactors");
        assertThat(platform("x@mail.jobs.hr.sapcloud.cn")).isEqualTo("successfactors");
        assertThat(platform("alerts@remotive.com")).isEqualTo("remotive");
        assertThat(platform("hello@remoteok.io")).isEqualTo("remoteok");
        assertThat(platform("news@trailhead.salesforce.com")).isEqualTo("trailhead");
        assertThat(AlertEmailParser.isKnownAlertAddress("LinkedIn Job Alerts <jobalerts-noreply@linkedin.com>")).isTrue();
        assertThat(AlertEmailParser.isKnownAlertAddress("donotreply@jobalert.indeed.com")).isTrue();
        assertThat(AlertEmailParser.isKnownAlertAddress("Naukri <info@naukri.com>")).isFalse();
    }

    @Test
    void lookAlikeSendersGetNoPlatform() {
        assertThat(platform("LinkedIn <jobalerts-noreply@linkedin.com.evil.example>")).isNull();
        assertThat(platform("x@mail.jobs.hr.cloud.sap.com.evil.example")).isNull();
        assertThat(platform("x@myworkday.com.evil.example")).isNull();
        assertThat(platform("x@evilmyworkday.com")).isNull();
        assertThat(platform("x@remotive.evil.example")).isNull();
        assertThat(platform("x@remoteok-alerts.example")).isNull();
        assertThat(platform("x@phenompeople.evil.example")).isNull();
        assertThat(platform("x@successfactors-jobs.example")).isNull();
        assertThat(platform("jobalerts-noreply@linkedin.com@evil.example")).isNull();
        // a display name copying a real address does not count
        assertThat(platform("\"<jobalerts-noreply@linkedin.com>\" <me@attacker.test>")).isNull();
        assertThat(AlertEmailParser.isKnownAlertAddress("\"<jobalerts-noreply@linkedin.com>\" <me@attacker.test>")).isFalse();
    }

    private static String platform(String from) {
        return AlertEmailParser.platformOfDomain(AlertEmailParser.domainOf(from));
    }
}
