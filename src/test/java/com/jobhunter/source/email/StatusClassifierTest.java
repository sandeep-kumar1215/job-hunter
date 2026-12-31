package com.jobhunter.source.email;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.Test;

import com.jobhunter.model.ApplicationEvent.Kind;

/**
 * Application-status e-mails: realistic samples per status and per sender family (status.json research), and
 * look-alikes that must never become a status (the research's falsePositives notes).
 * Every sample is checked and all problems are reported together.
 */
class StatusClassifierTest {

    private final Soft soft = new Soft();

    /** Collects every failed check of a test, then fails once with the full list. */
    private static final class Soft {
        private final List<String> problems = new ArrayList<>();

        void check(boolean ok, String what) {
            if (!ok) problems.add(what);
        }

        void assertAll() {
            assertThat(problems).as("classification problems").isEmpty();
        }
    }

    private StatusClassifier.Result is(Kind kind, String company, String title, String from, String subject, String body) {
        StatusClassifier.Result r = StatusClassifier.classify(from, subject, body);
        if (r == null) {
            soft.check(false, "no status for: " + subject);
            return null;
        }
        soft.check(r.kind() == kind, "kind of '" + subject + "' was " + r.kind() + ", expected " + kind);
        if (company != null) soft.check(Objects.equals(r.company(), company), "company of '" + subject + "' was '" + r.company() + "'");
        if (title != null) soft.check(Objects.equals(r.title(), title), "title of '" + subject + "' was '" + r.title() + "'");
        return r;
    }

    private void none(String from, String subject, String body) {
        StatusClassifier.Result r = StatusClassifier.classify(from, subject, body);
        soft.check(r == null, "must not be a status: '" + subject + "' -> " + r);
    }

    private void templated(StatusClassifier.Result r) {
        if (r != null) soft.check(r.templated(), "should be a job-board template: " + r);
    }

    // ------------------------------------------------------------------ applied

    @Test
    void applicationConfirmationsFromJobBoards() {
        StatusClassifier.Result li = is(Kind.APPLIED, "Doctario GmbH", "", "LinkedIn <jobs-noreply@linkedin.com>",
                "Your application was sent to Doctario GmbH",
                "Your application was sent to Doctario GmbH\nSenior Java Developer\nDoctario GmbH\nBerlin, Germany\n"
                        + "View job: https://www.linkedin.com/comm/jobs/view/4012345678/\nApplied on 20 Dec 2026\n"
                        + "Similar jobs\nBackend Engineer\nGlobex Corporation\nUnfortunately this job is no longer accepting applications");
        templated(li);
        is(Kind.APPLIED, "Südvolt GmbH", null, "LinkedIn <jobs-noreply@linkedin.com>", "Your application was sent to Südvolt GmbH!", "");
        StatusClassifier.Result naukri = is(Kind.APPLIED, "", null, "Naukri <info@naukri.com>", "You applied for 1 job on 16 Dec",
                "Hi Asha, here are the jobs you applied for on 16 Dec.\nJava Developer\nAcme Technologies\n3-5 Yrs\nBengaluru\n"
                        + "Similar jobs\nSpring Boot Developer\nInitech\n12 new jobs for you");
        templated(naukri);
        is(Kind.APPLIED, "Initech Solutions", "IT Support Specialist", "Indeed Apply <indeedapply@indeed.com>",
                "Indeed Application: IT Support Specialist",
                "\u200c\u200c\u200c\u200c\u200c Your application has been submitted. Good luck!\n"
                        + "The following items were sent to Initech Solutions. Resume\nApplication questions");
        is(Kind.APPLIED, "Razorpay", null, "Instahyre <notifications@instahyre.com>", "You have successfully applied to Razorpay",
                "Your application for Backend Engineer at Razorpay has been sent to the hiring team.");
        is(Kind.APPLIED, "FlexAbility", "Flutter Developer", "Cutshort <noreply@cutshort.io>",
                "Application sent: Flutter Developer at FlexAbility", "Your application was shared with the recruiter.");
        is(Kind.APPLIED, "Acme AI", null, "Wellfound <team@wellfound.com>", "Thanks for applying to Acme AI",
                "Acme AI will review your application. Status updates offsite.");
        soft.assertAll();
    }

    @Test
    void applicationConfirmationsFromApplicantSystems() {
        is(Kind.APPLIED, "Acme", "Backend Engineer", "Acme Recruiting <no-reply@us.greenhouse-mail.io>", "Thank you for applying to Acme",
                "Hi Asha,\nThanks for applying to Acme. We have received your application for the Backend Engineer position "
                        + "and our team will review it. If your qualifications match, we will contact you. Should we decide to move "
                        + "forward with other candidates, we will let you know.");
        is(Kind.APPLIED, "Warner Music Group", "Data Engineer", "Warner Music Group <no-reply@hire.lever.co>",
                "Thank you for your application to Warner Music Group",
                "Thank you for your interest in the Data Engineer role at Warner Music Group. Unfortunately we cannot give "
                        + "feedback to every applicant, but we will review your application carefully.");
        is(Kind.APPLIED, "Acme Corporation", "Software Engineer II", "acme@myworkday.com",
                "Important information about your application",
                "Thank you for applying to the position of Software Engineer II at Acme Corporation. We have received your "
                        + "application and will contact you if your profile matches our requirements.");
        is(Kind.APPLIED, "Weekday AI", "Senior Backend Developer", "Weekday AI <noreply@candidates.workablemail.com>",
                "Thanks for applying to Weekday AI",
                "Your application for the Senior Backend Developer job was submitted successfully. Here's a copy of your "
                        + "application data. Candidates can withdraw their application using the link at the bottom of this email.");
        is(Kind.APPLIED, "Ramp", null, "Ramp <no-reply@ashbyhq.com>", "Thanks for applying to Ramp",
                "We've received your application and will be in touch. https://jobs.ashbyhq.com/ramp/1b2c3d4e-0000-0000-0000-000000000000");
        is(Kind.APPLIED, "Bosch Global Software Technologies", "AWS DevOps Support", "Bosch Group <notification@smartrecruiters.com>",
                "Thank you for your application",
                "Dear Asha, thank you for your interest in the AWS DevOps Support position at Bosch Global Software Technologies. "
                        + "We will review your profile.");
        is(Kind.APPLIED, "Microsoft", "Software Engineer", "microsoft+email+vii-7a0bc72244@talent.icims.com", "Thank you for applying!",
                "Thank you for applying for the Software Engineer role. We have received your application.");
        is(Kind.APPLIED, "Siemens", "Java Developer", "Siemens <system@successfactors.com>", "Application Received - Java Developer",
                "Thank you for your interest in Siemens. We will review your application.");
        is(Kind.APPLIED, "Signzy", "Backend Engineer", "Signzy Careers <noreply@keka.com>",
                "Thank you for applying for Backend Engineer at Signzy", "Our hiring team will review your application shortly.");
        is(Kind.APPLIED, "Nykaa", null, "Nykaa Talent Acquisition <noreply@darwinbox.in>", "Application received",
                "Dear Candidate, we have received your application. Our team will get back to you.");
        is(Kind.APPLIED, "Zoho", null, "Zoho Careers <careers@zohorecruit.in>", "Your application has been received",
                "Thank you for your interest in a career at Zoho.");
        is(Kind.APPLIED, "Initech", "Java Developer", "careers@initech.com", "Application Received",
                "Dear Candidate, We have received your application for the Java Developer position.");
        is(Kind.APPLIED, "Oracle", null, "Oracle Recruiting <no-reply@oracle.com>", "Job Application Confirmation",
                "Thank you for applying. Your job application has been received.");
        soft.assertAll();
    }

    // ------------------------------------------------------------------ viewed

    @Test
    void applicationViewed() {
        StatusClassifier.Result r = is(Kind.VIEWED, "Acme", "", "LinkedIn <jobs-noreply@linkedin.com>",
                "Your application was viewed by Acme", "Acme viewed your application for Java Developer. Similar jobs ...");
        templated(r);
        is(Kind.VIEWED, null, null, "Naukri <info@naukri.com>", "Recruiter viewed your application for Java Developer",
                "A recruiter from Acme viewed your application.");
        is(Kind.VIEWED, "Initech", null, "Initech Careers <careers@initech.com>", "Your application status",
                "Hi Asha, the hiring team at Initech has reviewed your application for Data Analyst. We will update you soon.");
        soft.assertAll();
    }

    // ------------------------------------------------------------------ assessments

    @Test
    void assessmentInvitations() {
        is(Kind.ASSESSMENT, "Acme", null, "Acme Hiring Team <support@hackerrankforwork.com>", "Acme | Java Developer Online Test",
                "Hi Asha, Acme has invited you to take the Java Developer Online Test. Test duration: 90 minutes. "
                        + "We recommend that you practice on a sample test before you start. Start the test: https://www.hackerrank.com/tests/abc");
        is(Kind.ASSESSMENT, "Initech", null, "HackerEarth <support@hackerearth.com>", "Invitation: Backend Developer Assessment",
                "You have been invited by Initech to take the Backend Developer Assessment.\nTest link: https://assessment.hackerearth.com/x\n"
                        + "Start time: 22 Dec 2026 10:00 IST\nEnd time: 24 Dec 2026 10:00 IST\nTest duration: 60 minutes");
        is(Kind.ASSESSMENT, "Globex", null, "Codility <no-reply@codility.com>", "Globex invites you to a coding test",
                "Globex invites you to take a coding test. The test link expires in 7 days.");
        is(Kind.ASSESSMENT, "Wipro", null, "Mercer | Mettl <admin.mettl@mercer.com>", "Invitation for Online Assessment - Wipro",
                "Dear Candidate, you have been invited to take the assessment. Click on Start Test. Invitation key: 8H2K. "
                        + "Check system compatibility before the test.");
        is(Kind.ASSESSMENT, "Initech", null, "iMocha <noreply@imocha.io>", "Welcome to Initech| Java Assessment",
                "The test is already set up for you. Click the assessment link below to begin.");
        is(Kind.ASSESSMENT, "Acme", null, "CodeSignal <noreply@codesignal.com>", "Acme - General Coding Assessment",
                "Acme has invited you to complete the General Coding Assessment. Assessment link: https://app.codesignal.com/x");
        is(Kind.ASSESSMENT, "Acme", null, "Acme Talent <talent@acme.io>", "Next step: online assessment for Backend Engineer",
                "Thank you for applying to Acme. As the next step of our hiring process, please complete the online assessment "
                        + "within 3 days using this link.");
        is(Kind.ASSESSMENT, null, "Data Analyst", "acme@myworkday.com", "Assessment Confirmation - Data Analyst",
                "Thank you for scheduling your assessment for the Data Analyst position.");
        is(Kind.ASSESSMENT, null, null, "Pied Piper Hiring <jobs@piedpiper.io>", "Take-home assignment for the Frontend Engineer role",
                "Hi Asha, as discussed, here is the take-home assignment. Please submit it within 5 days.");
        soft.assertAll();
    }

    // ------------------------------------------------------------------ interviews

    @Test
    void interviewInvitationsAndScheduling() {
        is(Kind.INTERVIEW, "Acme", "Software Engineer", "acme@myworkday.com", "Invitation to Interview - Software Engineer",
                "We would like to invite you to an interview for the Software Engineer position. To schedule your interview, "
                        + "please log into your candidate home account.");
        is(Kind.INTERVIEW, "Initech", "Backend Engineer", "Initech Recruiting <no-reply@greenhouse.io>",
                "Interview Availability - Backend Engineer at Initech",
                "Hi Asha, we'd like to move forward with your application and schedule an interview. Please share your "
                        + "availability for next week using the link below.");
        is(Kind.INTERVIEW, null, null, "Calendly <notifications@calendly.com>",
                "Confirmed: Technical Interview with Priya (Acme) on Monday, December 29, 2026",
                "Your event is scheduled.\nEvent: Technical Interview\nInvitee: Asha\nA calendar invitation has been sent.");
        is(Kind.INTERVIEW, "Acme", null, "Acme Recruiting via GoodTime <scheduling@goodtime.io>",
                "Please select a time for your interview with Acme",
                "Hi Asha, please choose a time slot for your onsite interview using the link below.");
        is(Kind.INTERVIEW, "Initech", null, "Priya Sharma <priya.sharma@initech.com>",
                "Invitation: Technical Interview - Asha / Initech @ Tue Dec 30, 2026 11am - 12pm (IST)",
                "Join with Google Meet\nmeet.google.com/abc-defg-hij\nInvitation from Google Calendar");
        is(Kind.INTERVIEW, "Globex", "Java Developer", "HR Team <hr@globex.in>", "Interview Scheduled for Java Developer",
                "Dear Candidate,\nThis is regarding your application for Java Developer at Globex. Your interview has been "
                        + "scheduled on 24 Dec 2026 at 11:00 AM. Mode: Virtual. Please share your current CTC, expected CTC and notice period.");
        is(Kind.INTERVIEW, "Zeta", "Data Engineer", "Rahul Verma <rahul.talent@gmail.com>", "Re: Your application for Data Engineer at Zeta",
                "Hi, thanks for applying. We would like to schedule a phone screen this week. Please share your availability.");
        is(Kind.INTERVIEW, "Initech", "Java Developer", "Initech HR <hr@initech.com>",
                "Interview invitation - Java Developer at Initech", "We would like to schedule an interview with you.");
        // "Unfortunately ... pick another time" is scheduling, not a rejection (jobo#50)
        is(Kind.INTERVIEW, null, null, "Acme Recruiting <recruiting@acme.com>", "Re: Interview availability",
                "Unfortunately we cannot offer Friday morning; please pick another time for your interview.");
        is(Kind.INTERVIEW, "Acme", null, "Acme <no-reply@hire.lever.co>", "Next steps with Acme",
                "Congratulations, you have been shortlisted for the next round. Our recruiter will call you this week.");
        soft.assertAll();
    }

    // ------------------------------------------------------------------ rejections

    @Test
    void rejections() {
        is(Kind.REJECTED, "University of Wisconsin-Madison", "Research Associate", "wisconsin@myworkday.com",
                "Job Application Update - Research Associate",
                "Thank you for your interest in the position of Research Associate at University of Wisconsin-Madison. After careful "
                        + "consideration, we have decided to move forward with other candidates whose qualifications more closely match our needs.");
        is(Kind.REJECTED, "Globex", "Senior SRE", "Globex <no-reply@hire.lever.co>", "Thank you for your interest in Globex",
                "Hi Asha, Thank you for taking the time to apply for the Senior SRE role. Unfortunately, we will not be moving "
                        + "forward with your application at this time. We wish you the best in your search.");
        StatusClassifier.Result li = is(Kind.REJECTED, "Acme Corp", "Java Developer", "LinkedIn <jobs-noreply@linkedin.com>",
                "Your application to Java Developer at Acme Corp",
                "Thank you for your interest in the Java Developer position at Acme Corp. Unfortunately, Acme Corp has decided "
                        + "not to move forward with your application.\nSimilar jobs\nJava Engineer\nGlobex");
        templated(li);
        is(Kind.REJECTED, "Initech", "Data Analyst", "careers@initech.com", "Update on your application",
                "Dear Asha, Thank you for applying for the Data Analyst position. We regret to inform you that you have not been "
                        + "selected for the next round.");
        is(Kind.REJECTED, "Weekday AI", null, "Weekday AI <noreply@candidates.workablemail.com>", "Your application to Weekday AI",
                "Thank you for your time. After reviewing your profile we have decided to proceed with other applicants.");
        is(Kind.REJECTED, "Acme", null, "Acme Talent <talent@acme.com>", "Regarding your application",
                "Thank you for applying. The position you applied for has been filled.");
        is(Kind.REJECTED, "Acme", null, "Naukri <info@naukri.com>", "Application status update: Java Developer at Acme",
                "Your application for Java Developer at Acme was not shortlisted by the recruiter.");
        is(Kind.REJECTED, "Acme", "Data Analyst", "acme@myworkday.com", "Job Application Update - Data Analyst",
                "Thank you for your interest in the position of Data Analyst at Acme. The job requisition has been cancelled. "
                        + "We appreciate the time you spent during the application process.");
        is(Kind.REJECTED, "Acme", null, "Acme Recruiting <no-reply@greenhouse.io>", "Update on your application",
                "Thank you for applying. Unfortunately, we have decided to move forward with other candidates.");
        soft.assertAll();
    }

    // ------------------------------------------------------------------ offers

    @Test
    void offers() {
        is(Kind.OFFER, "Acme Technologies", "Senior Java Developer", "Priya (Talent Acquisition) <priya@acme.com>",
                "Offer Letter - Senior Java Developer",
                "Dear Asha, We are pleased to offer you the position of Senior Java Developer at Acme Technologies. Please find "
                        + "attached your offer letter. Kindly confirm your acceptance by 5 Jan 2027.");
        is(Kind.OFFER, "Initech", null, "Initech Recruiting <no-reply@greenhouse.io>", "Your offer from Initech",
                "Hi Asha, Congratulations! We are delighted to extend you an offer for the Backend Engineer role at Initech. "
                        + "Your offer letter is attached.");
        is(Kind.OFFER, "", null, "Neha Gupta via Docusign <dse@docusign.net>",
                "Complete with Docusign: Offer Letter - Asha - Globex.pdf",
                "Neha Gupta sent you a document to review and sign. Please review the offer letter.");
        is(Kind.OFFER, "Zeta", "Java Developer", "Zeta HR <hr@zeta.tech>", "Selection for the role of Java Developer",
                "Dear Asha, We are happy to inform you that you have been selected for the position of Java Developer at Zeta. "
                        + "Your appointment letter will follow.");
        soft.assertAll();
    }

    @Test
    void offerWordsThatAreNotOffers() {
        is(Kind.REJECTED, "Acme", null, "Acme Careers <careers@acme.com>", "Your application",
                "Thank you for interviewing with us. We are unable to offer you the position at this time.");
        is(Kind.REJECTED, null, null, "Acme Talent <talent@acme.com>", "Update regarding your offer",
                "We regret to inform you that the offer extended to you for the Data Analyst role has been rescinded due to a hiring freeze.");
        is(Kind.REJECTED, null, null, "Acme Talent <talent@acme.com>", "Update on your application",
                "Thank you for your time. We have extended an offer to another candidate for the Data Analyst position.");
        // validity clauses are part of a real offer
        is(Kind.OFFER, "Acme Technologies", null, "Acme Talent <talent@acme.com>", "Offer of employment",
                "We are pleased to offer you the position of QA Engineer at Acme Technologies. This offer is withdrawn if not accepted "
                        + "by 5 Jan 2027, and we will rescind the offer if the background check fails.");
        // an offer and a rejection in one mail is unclear: no status
        none("Acme Talent <talent@acme.com>", "Your application",
                "We are pleased to offer you the Junior role. Unfortunately, we have decided to move forward with other candidates "
                        + "for the senior position.");
        StatusClassifier.Result r = StatusClassifier.classify("Acme Talent <talent@acme.com>", "Next steps",
                "Congratulations on your selection for the next round of interviews. Our team will share the schedule soon.");
        soft.check(r == null || r.kind() != Kind.OFFER, "selection for the next round is not an offer: " + r);
        // a free-mail "offer" is never trusted
        r = StatusClassifier.classify("HR <acme.hr.team@gmail.com>", "Offer letter", "We are pleased to offer you the position of Analyst.");
        soft.check(r == null || r.kind() != Kind.OFFER, "free-mail offer: " + r);
        soft.assertAll();
    }

    // ------------------------------------------------------------------ never a status

    @Test
    void jobAlertsAndPortalMailAreNotStatuses() {
        none("LinkedIn Job Alerts <jobalerts-noreply@linkedin.com>", "Java Developer at Acme",
                "Java Developer\nAcme\nBengaluru\nApply now. Your application will be sent to Acme.");
        none("LinkedIn <jobs-noreply@linkedin.com>", "Jobs you may be interested in", "Backend Engineer at Globex. Easy Apply.");
        none("LinkedIn <jobs-noreply@linkedin.com>", "Take a skill assessment to stand out",
                "Complete the Java assessment to show recruiters your skills.");
        none("LinkedIn <jobs-noreply@linkedin.com>", "You applied to 3 jobs this week", "Here is how your applications are doing.");
        none("LinkedIn <messaging-digest-noreply@linkedin.com>", "You have 2 new messages",
                "Ravi: we would like to schedule an interview for the role.");
        none("Ravi Kumar via LinkedIn <inmail-hit-reply@linkedin.com>", "Interview opportunity for Java Developer role",
                "Hi, I came across your profile and would like to schedule a call to discuss an interview.");
        none("LinkedIn <notifications-noreply@linkedin.com>", "Congratulate Priya on the new job",
                "Priya started a new position. Say congratulations on the offer!");
        none("Naukri Alerts <naukrialerts@naukri.com>", "Top Openings for Java Developer, Backend Developer",
                "Thank you for applying. Jobs matching your profile.");
        none("Naukri <info@naukri.com>", "Job | Java Developer in Acme - Bengaluru",
                "Recruiter from Acme has invited you to apply. Interview: virtual, 2 technical rounds. Immediate joiners preferred.");
        none("Naukri <info@naukri.com>", "3 recruiters viewed your profile", "Recruiters from Acme and Globex viewed your profile.");
        none("Naukri <info@naukri.com>", "Get 3x more interview calls with Naukri FastForward",
                "Your interview is scheduled? Get ahead with premium. Offer ends soon.");
        none("Indeed <donotreply@jobalert.indeed.com>", "Java Developer at Acme in Pune and 20 more new jobs",
                "Your application could be the next one.");
        none("Indeed <donotreply@match.indeed.com>", "Java Developer @ Initech", "Initech is hiring. Apply now.");
        none("Job Alerts from Google <notify-noreply@google.com>", "Software engineer jobs near you",
                "Thank you for your interest in these jobs.");
        none("Instahyre <notifications@instahyre.com>", "Razorpay is hiring for Backend Engineer",
                "Razorpay would like to schedule an interview with candidates like you.");
        none("Wellfound <team@wellfound.com>", "5 new startup jobs matching your profile",
                "Thanks for applying last week. Here are new roles.");
        none("acme@myworkday.com", "Job Alert: 5 new jobs match your search", "Thank you for your interest in Acme careers.");
        soft.assertAll();
    }

    @Test
    void newslettersPromotionsAndSurveysAreNotStatuses() {
        none("Brand News <news@somebrand.com>", "Unfortunately the webinar is cancelled", "We will share a new date soon.");
        none("Glassdoor <noreply@glassdoor.com>", "10 interview tips to land your next job",
                "Your interview is the most important step. Prepare for your interview with these questions.");
        none("Interview Kickstart <hello@interviewkickstart.com>", "Ace your next FAANG interview: free masterclass",
                "Join our free masterclass and schedule your interview prep session.");
        none("Swiggy <noreply@swiggy.in>", "Exclusive offer: 50% off on your next order",
                "Congratulations! You have unlocked a special offer. Accept the offer before midnight.");
        none("Acme Careers <careers@acme.com>", "Life at Acme: December highlights",
                "Read about our engineering culture. Beware of fake job offers: Acme never asks for money in exchange for an offer letter.");
        none("Acme Recruiting <no-reply@greenhouse.io>", "We'd love your feedback",
                "Thank you for applying to Acme. Please take a 2-minute candidate experience survey.");
        none("Acme Recruiting <no-reply@greenhouse.io>", "Thank you and Survey Request",
                "Thank you for applying to Acme. Please rate your experience.");
        none("Acme Careers <careers@acme.com>", "Welcome to the Acme Talent Community",
                "Thank you for joining our talent community. We will send you jobs that match your interests.");
        none("HackerEarth <noreply@hackerearth.com>", "Registrations open: Global AI Hackathon 2027",
                "Participate in the hackathon, take the online test and win prizes.");
        none("HackerRank <no-reply@hackerrank.com>", "Your weekly coding challenge is live",
                "Take the test and climb the leaderboard.");
        none("Mercer | Mettl <admin.mettl@mercer.com>", "Semester exam: Data Structures",
                "Your test link for the university exam. Start test at 10:00.");
        none("Calendly <notifications@calendly.com>", "Confirmed: Product demo with Raj on Tuesday",
                "Your event is scheduled. Product demo for the sales team.");
        none("Calendly <notifications@calendly.com>", "Confirmed: 30 Minute Meeting with Dr. Mehta",
                "Your event is scheduled. A calendar invitation has been sent.");
        none("Acme Recruiting <no-reply@greenhouse.io>", "Finish your application to Acme",
                "You started an application for Backend Engineer. Complete your application before the role closes.");
        none("Keka <noreply@keka.com>", "Your payslip for November 2026 is ready",
                "Hi Asha, your payslip for November is now available. Login to Keka HR to view it.");
        none("Keka <noreply@keka.com>", "Your leave request has been approved", "Your leave from 24 Dec to 26 Dec has been approved.");
        soft.assertAll();
    }

    @Test
    void accountMailsColdOutreachAndNonJobApplicationsAreNotStatuses() {
        none("acme@myworkday.com", "Your verification code", "Your verification code is 482913. It expires in 10 minutes.");
        none("Oracle <no-reply@oracle.com>", "Candidate Verification",
                "Use the following code to verify your identity for your job application: 123456");
        none("Acme <no-reply@greenhouse.io>", "Your candidate account has been created", "Thank you for applying to Acme.");
        none("Priya <priya.hr.consult@gmail.com>", "Urgent requirement: Java Developer - Bangalore",
                "Hi, We have an urgent requirement for Java Developer with our client, a leading MNC. Interview mode: virtual, "
                        + "2 technical rounds. Please share your updated CV, current CTC, expected CTC and notice period.");
        none("Talent Partner <talent@staffingco.com>", "Your profile has been shortlisted for Java Developer role",
                "Your profile has been shortlisted for the Java Developer role with our client, a Fortune 500 company. "
                        + "Please share your current CTC, expected CTC and notice period.");
        none("Jane at Acme <jane@hire.lever.co>", "Exciting opportunity at Acme",
                "Hi Asha, I came across your profile and think you'd be a great fit for our Staff Engineer role. "
                        + "Would you be open to a quick call?");
        none("HDFC Bank <creditcards@hdfcbank.com>", "Thank you for applying for HDFC Bank Credit Card",
                "Your application has been received. Application reference number: CC12345.");
        none("Bajaj Finserv <loans@bajajfinserv.in>", "Your loan application has been approved",
                "Congratulations! Your personal loan offer is ready. Accept the offer to get the money.");
        none("State University <admissions@stateuniversity.edu>", "Your application to State University",
                "We regret to inform you that you have not been selected for admission to the MBA program.");
        none("VFS Global <info@vfsglobal.com>", "Your visa application status",
                "Your visa application has been received and is under process.");
        none("HR Department <hr.recruitment.tcs@gmail.com>", "Offer Letter for Java Developer at TCS",
                "Congratulations! You have been selected. Please pay the refundable security deposit of Rs 5000 to receive your offer letter.");
        none("Acme Careers <hr@acme-careers.xyz>", "Interview Call Letter",
                "Your interview is scheduled for Monday. Please pay the interview fee of Rs 1500 before the interview.");
        none("Weekday AI <noreply@candidates.workablemail.com>", "Your application has been withdrawn",
                "You have withdrawn your application for Backend Developer at Weekday AI. Thank you for your interest.");
        none("Acme Recruiting <recruiting@acme.com>", "Interview cancelled: Backend Engineer",
                "Your interview scheduled for Monday has been cancelled. We will contact you with next steps.");
        none("Acme Recruiting <recruiting@acme.com>", "Accepted: Interview with Asha", "Priya has accepted this invitation.");
        soft.assertAll();
    }

    @Test
    void conditionsAndCommonIndianPhrasings() {
        is(Kind.APPLIED, "Acme", null, "Acme Careers <careers@acme.com>", "Application received",
                "Thank you for applying to Acme. The role will remain open until it is filled. We will proceed with other "
                        + "candidates if your profile does not match the requirements.");
        is(Kind.ASSESSMENT, "Acme", null, "Acme HR <hr@acme.co.in>", "Update on your application",
                "Congratulations! You have been shortlisted for the online assessment. Details will follow.");
        is(Kind.REJECTED, "Acme", null, "Acme HR <hr@acme.co.in>", "Interview result",
                "Thank you for attending the interview. We regret to inform you that you have not cleared the technical round.");
        is(Kind.REJECTED, "Globex", null, "Globex Talent <talent@globex.com>", "Your candidature",
                "Thank you for your interest in Globex. Your candidature has not been taken forward for this role.");
        is(Kind.INTERVIEW, "Initech", null, "Initech HR <hr@initech.com>", "Application update",
                "Thank you for applying. Your interview will be scheduled shortly by our recruitment team.");
        // "fraud" in a job title is not a fraud warning
        is(Kind.REJECTED, "Acme Bank", "Fraud Analyst", "Acme Bank Careers <careers@acmebank.com>",
                "Your application for Fraud Analyst at Acme Bank",
                "Thank you for applying for the Fraud Analyst role. Unfortunately, we have decided to move forward with other candidates.");
        // an offer after interviews may call itself an exciting opportunity; outreach that "offers an opportunity" is no offer
        is(Kind.OFFER, "Acme", null, "Acme Talent <talent@acme.com>", "Your offer",
                "Following your interview, we are pleased to offer you the role of Product Analyst. This is an exciting opportunity.");
        none("Rita <rita@talentbridge.io>", "Opportunity",
                "We are pleased to offer you an exciting opportunity to interview with our client for the role of Java Lead.");
        is(Kind.OFFER, "Acme", "Data Engineer", "Acme HR <offers@acme.com>", "Your offer letter from Acme",
                "Please find attached your offer letter for the position of Data Engineer.");
        none("Acme <events@acme.com>", "You're registered!",
                "Thank you for your interest in joining our live session on cloud costs.\nCareers | Blog | Contact us");
        none("HackerRank <no-reply@hackerrank.com>", "Developer Skills Report 2027",
                "Companies now use coding tests more than ever. Read the full report.");
        // LinkedIn: the "similar jobs" part of the mail never decides the status of this application
        is(Kind.VIEWED, "Acme", "Java Developer", "LinkedIn <jobs-noreply@linkedin.com>", "Your application to Java Developer at Acme",
                "Acme viewed your application.\nSimilar jobs\nBackend Developer at Globex\nThis job is no longer accepting applications.");
        soft.assertAll();
    }

    @Test
    void mailTextHelpers() {
        String html = "<html><head><title>x</title><style>p{}</style></head><body><p>Role: Java Developer</p>"
                + "<div>Unfortunately, we have decided to move forward with other candidates.</div>"
                + "<a href='https://job-boards.greenhouse.io/acmecorp/jobs/123'>View the role</a>"
                + "<a href='https://www.linkedin.com/jobs/view/42/'>Another role</a></body></html>";
        String text = EmailAlertSource.textOf(html);
        assertThat(text).startsWith("Role: Java Developer\nUnfortunately").doesNotContain("p{}");
        assertThat(EmailAlertSource.atsLinks(html)).isEqualTo("https://job-boards.greenhouse.io/acmecorp/jobs/123\n");
        // two job links: the mail is not about one posting, so no link is trusted
        assertThat(EmailAlertSource.singleJobLink(html)).isNull();
        assertThat(EmailAlertSource.singleJobLink("<a href='https://jobs.lever.co/acme/0f2b7c1e-1111-2222-3333-444455556666'>x</a>"))
                .contains("jobs.lever.co/acme/0f2b7c1e-1111-2222-3333-444455556666");
        assertThat(EmailAlertSource.beforeMoreJobs("<p>Applied: Java Developer</p><h3>Similar jobs</h3><p>Other</p>"))
                .isEqualTo("<p>Applied: Java Developer</p><h3>");
        // the classifier reads the company from an applicant-system link when the sender's name is generic
        StatusClassifier.Result r = StatusClassifier.classify("Careers <no-reply@greenhouse.io>", "greenhouse.io",
                "Thank you for applying", EmailAlertSource.atsLinks(html) + "We have received your application.");
        assertThat(r).isNotNull();
        assertThat(r.company()).isEqualTo("Acmecorp");
    }

    @Test
    void headerTriage() {
        assertThat(StatusClassifier.maybeStatus("greenhouse.io", "Hello")).isTrue();
        assertThat(StatusClassifier.maybeStatus("acme.com", "Interview invitation")).isTrue();
        assertThat(StatusClassifier.maybeStatus("acme.com", "Your order has shipped")).isFalse();
        assertThat(StatusClassifier.maybeStatus("zeta.tech", "Selection for the role of Java Developer")).isTrue();
        assertThat(StatusClassifier.maybeStatus("globex.com", "Your candidature")).isTrue();
        assertThat(StatusClassifier.maybeStatus("piedpiper.io", "Take-home assignment")).isTrue();
        assertThat(StatusClassifier.maybeStatus("gmail.com", "Re: Your application for Data Engineer at Zeta")).isTrue();
        assertThat(StatusClassifier.maybeStatus("acme.com", "Weekly product update")).isFalse();
        assertThat(StatusClassifier.maybeStatus("acme.com", "Life at Acme: December highlights")).isFalse();
        assertThat(StatusClassifier.maybeStatus("jobalert.indeed.com", "Your application")).isFalse();
        assertThat(StatusClassifier.jobBoard("mail.linkedin.com")).isTrue();
        assertThat(StatusClassifier.jobBoard("greenhouse.io")).isFalse();
    }
}
