package com.jobhunter.source.email;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.Test;

import com.jobhunter.model.ApplicationEvent.Kind;

/**
 * Adversarial review of {@link StatusClassifier}: realistic Indian-market mails that look like status mails but are not
 * (portal alerts, consumer "offers", bank and loan "applications", contests, coaching, scams, interviewer invitations),
 * the genuine mails that must still work, and very long inputs. A wrong rejection or offer, or any status made from such
 * a mail, corrupts the application tracker; a missed status is much less bad, so look-alikes must give no status.
 * Every sample is checked and all problems are reported together.
 */
class StatusPrecisionReviewTest {

    private final List<String> problems = new ArrayList<>();

    private void check(boolean ok, String what) {
        if (!ok) problems.add(what);
    }

    private void assertAll() {
        assertThat(problems).as("classification problems").isEmpty();
    }

    /** The mail must give exactly this status (company and title checked when not null). */
    private void is(Kind kind, String company, String title, String from, String subject, String body) {
        StatusClassifier.Result r = StatusClassifier.classify(from, subject, body);
        if (r == null) {
            check(false, "no status for: " + subject);
            return;
        }
        check(r.kind() == kind, "kind of '" + subject + "' was " + r.kind() + ", expected " + kind);
        if (company != null) check(Objects.equals(r.company(), company), "company of '" + subject + "' was '" + r.company() + "'");
        if (title != null) check(Objects.equals(r.title(), title), "title of '" + subject + "' was '" + r.title() + "'");
    }

    /** The mail must give no status at all. */
    private void none(String from, String subject, String body) {
        StatusClassifier.Result r = StatusClassifier.classify(from, subject, body);
        check(r == null, "must not be a status: '" + subject + "' -> " + r);
    }

    /** The mail may give no status, but never this one. */
    private void never(Kind kind, String from, String subject, String body) {
        StatusClassifier.Result r = StatusClassifier.classify(from, subject, body);
        check(r == null || r.kind() != kind, "must not be " + kind + ": '" + subject + "' -> " + r);
    }

    /** The mail may be missed, but if a status comes out it must be this one. */
    private void missOr(Kind kind, String from, String subject, String body) {
        StatusClassifier.Result r = StatusClassifier.classify(from, subject, body);
        check(r == null || r.kind() == kind, "'" + subject + "' should be " + kind + " or nothing, was " + r);
    }

    // ------------------------------------------------------------------ portals: alerts, profile views, promotions

    @Test
    void portalAlertsAndPromotionsWithStatusWordsAreNotStatuses() {
        none("LinkedIn <jobs-noreply@linkedin.com>", "Java Developer at Infosys and 9 more jobs in Bengaluru",
                "Java Developer\nInfosys\nBengaluru\nInterview process: 2 technical rounds\nSalesforce Developer\nTCS\nOffer: 18 LPA");
        none("Naukri <info@naukri.com>", "Shortlisted jobs: Salesforce Developer roles hiring now",
                "Your profile has been shortlisted for 5 jobs. Interview scheduled within 48 hours for early applicants. Apply now.");
        none("foundit <alerts@foundit.in>", "Interview call this week? 12 jobs match your profile", "Offer letter in 7 days. Apply now.");
        none("Instahyre <notifications@instahyre.com>", "Congratulations! You have a new interview request",
                "Razorpay wants to interview you for Backend Engineer. Accept the interview request to share your contact details.");
        none("Indeed <noreply@indeed.com>", "Interview invitation: Java Developer at Acme",
                "Acme invited you to interview. Respond on Indeed. Unfortunately you missed the last interview.");
        none("Naukri <info@naukri.com>", "Walk-in Interview Drive on Saturday - Infosys Pune", "Interview scheduled for 27 Dec. Walk in with resume.");
        none("Naukri <info@naukri.com>", "Recruiter viewed your profile",
                "A recruiter from Acme viewed your profile and may contact you for an interview.");
        none("LinkedIn <notifications-noreply@linkedin.com>", "You appeared in 12 searches this week", "Recruiters from Infosys found you.");
        none("LinkedIn <jobs-noreply@linkedin.com>", "Priya from Infosys sent you a message",
                "Hi, we have an opening for a Salesforce Developer. Are you interested? We would like to schedule an interview.");
        none("Naukri <info@naukri.com>", "Naukri pe 50 nayi jobs aapke liye", "Interview ke liye taiyaar? Apply now.");
        // a portal selling its paid service is no rejection (was REJECTED)
        none("Naukri <info@naukri.com>", "Why your application is not shortlisted",
                "Your application is not shortlisted because your profile lacks keywords. Upgrade to Naukri FastForward.");
        // portals that were not on the list behaved like employers (was INTERVIEW for "Hirect")
        none("Hirect <noreply@hirect.in>", "Recruiters want to interview you!",
                "3 recruiters want to schedule an interview with you this week. Swiggy: Backend Engineer. Zomato: SDE-2.");
        none("Acme <acme@myworkday.com>", "We found jobs that match your profile",
                "Java Developer - Bengaluru. Apply now. Interview process: 3 rounds.");
        // the LinkedIn "similar jobs" part never decides the status of this application
        is(Kind.APPLIED, "Acme", "Java Developer", "LinkedIn <jobs-noreply@linkedin.com>", "Your application to Java Developer at Acme",
                "Your application was sent to Acme on 20 Dec.\nSimilar jobs\nGlobex - Unfortunately, Globex has decided to move forward "
                        + "with other candidates.");
        assertAll();
    }

    @Test
    void recruiterOutreachIsNotAStatus() {
        none("Rahul (TalentCorp) <rahul@talentcorp.in>", "Opening for Salesforce Developer - Immediate joiner",
                "Hi, We have an opening for Salesforce Developer with our client in Hyderabad. Are you interested? Please share your "
                        + "updated resume.");
        none("HR <hr@abcconsultants.co.in>", "Walk-in Interview Drive on Saturday for Java Developers",
                "Interview scheduled on Saturday 10 AM at our office. Walk in with your resume.");
        assertAll();
    }

    // ------------------------------------------------------------------ consumer mail from brands that are also employers

    @Test
    void consumerOffersAndCancellationsAreNeverOffersOrRejections() {
        // all of these were OFFER or REJECTED for Flipkart, Swiggy, Airtel, Zomato, ICICI Bank, Amazon: big employers
        none("Flipkart <noreply@flipkart.com>", "Your offer is expiring today",
                "Hi Asha, your Flipkart Plus offer expires tonight. Accept the offer now and save Rs 500 on your next order.\n"
                        + "About | Careers | Help Centre");
        none("Swiggy <noreply@swiggy.in>", "Your offer has been cancelled",
                "Hi Asha, the 60% OFF offer on your order #12345 has been cancelled as the order was not delivered.\nCareers | Terms");
        none("Airtel <noreply@airtel.in>", "A special gift for you",
                "We are happy to extend this offer to you: 2GB extra data every day for 28 days. Careers at Airtel");
        none("Zomato <noreply@zomato.com>", "You've unlocked something",
                "Congratulations on your offer! Use code ZOMATO50 on your next order. Join our team: careers at zomato");
        none("ICICI Bank <noreply@icicibank.com>", "Your pre-approved offer is waiting",
                "Your pre-approved personal loan of Rs 5,00,000 is ready. Accept this offer to get money in 10 minutes. Careers | Investors");
        none("Amazon Prime <prime@amazon.in>", "We are excited to share this offer with you",
                "We are excited to share this offer with you: 3 months of Prime at Rs 99. Accept the offer before 31 Dec. Amazon Jobs | Careers");
        none("Swiggy <noreply@swiggy.in>", "Your offer is waiting", "Accept the offer before midnight and save Rs 100.\n"
                + "We're hiring for the Delivery Partner role. Earn a salary of up to Rs 30,000.");
        none("ICICI Bank <offers@icicibank.com>", "Congratulations on your new job offer!",
                "Congratulations on your job offer! Open an ICICI salary account and get exclusive benefits.");
        none("Flipkart <noreply@flipkart.com>", "Update on your order",
                "We regret to inform you that your order #123 could not be delivered. We're hiring for the Delivery Partner role, "
                        + "apply in the app.");
        none("IndiGo <noreply@goindigo.in>", "Important: flight update",
                "We regret to inform you that your flight 6E-123 has been cancelled. Careers at IndiGo: join our team.");
        none("Amazon <no-reply@amazon.in>", "About your refund request",
                "After review, we have decided not to proceed with your refund request. Amazon Jobs | Careers");
        none("Zomato <noreply@zomato.com>", "Your order update",
                "Unfortunately your order did not qualify for the offer. You have not cleared the minimum order value.");
        none("Acme <beta@acme.com>", "You're in!",
                "We are excited to offer you a role in our Beta Testers program. Your position on the waitlist is confirmed.");
        assertAll();
    }

    @Test
    void cardsLoansInsuranceMembershipsAndAccountsAreNotJobApplications() {
        // were APPLIED / REJECTED for American Express, Bajaj Finserv, HDFC Life: each created a bogus application
        none("American Express <americanexpress@welcome.americanexpress.com>", "Your Card application",
                "Thank you for applying for the American Express Platinum Travel Card. We have received your application and will "
                        + "update you within 7 days.");
        none("Bajaj Finance <noreply@bajajfinserv.in>", "Update on your application",
                "We regret to inform you that your application for a Personal Loan could not be approved at this time.");
        none("HDFC Life <service@hdfclife.com>", "Your application status",
                "Your application for HDFC Life Click 2 Protect term plan has been received. Our team will review your application.");
        none("HDFC Bank <creditcards@hdfcbank.com>", "Update on your credit card application",
                "We regret to inform you that your credit card application has been rejected as per our policy.");
        never(Kind.REJECTED, "Paytm <noreply@paytm.com>", "Update on your application",
                "Unfortunately, your application for Paytm Postpaid has been declined as per our credit policy.");
        none("Swiggy <noreply@swiggy.in>", "Thank you for applying for Swiggy One",
                "Thank you for applying for Swiggy One membership. Your application has been received.");
        none("Zerodha <noreply@zerodha.com>", "Your application",
                "Thank you for applying for a Zerodha account. We have received your application and will verify your documents.");
        none("Jio <care@jio.com>", "Thank you for applying for JioFiber",
                "Thank you for applying for JioFiber connection. Your application has been received.");
        assertAll();
    }

    // ------------------------------------------------------------------ admissions, exams, visas, contests

    @Test
    void admissionsExamsVisasAndContestsAreNotHiring() {
        // were INTERVIEW / ASSESSMENT
        none("TCS CodeVita <codevita@tcs.com>", "Congratulations! You are selected for Round 2 of CodeVita Season 12",
                "Dear Candidate, Congratulations! You have been selected for Round 2 of CodeVita Season 12. Round 2 will be held on "
                        + "5 Jan 2027 on TCS iON.");
        none("Flipkart GRiD <grid@flipkart.com>", "You are shortlisted for Round 2",
                "Dear Candidate, You have been shortlisted for Round 2 of Flipkart GRiD 6.0 Software Development Track. Round 2 is "
                        + "a coding round on 5 Jan.");
        none("IIIT Hyderabad <pgadmissions@iiit.ac.in>", "Your application to M.Tech programme",
                "Dear Candidate, We are pleased to inform you that you have been shortlisted for the written test and interview for "
                        + "the M.Tech programme.");
        none("GOAPS <gate@iitr.ac.in>", "Your application for GATE 2027",
                "Your application for GATE 2027 has been received successfully. Enrolment ID: G123.");
        none("US Visa Info <noreply@usvisascheduling.com>", "Your appointment is confirmed",
                "Dear Applicant, The interview has been scheduled at the US Consulate Mumbai on 5 Jan 2027. Please bring your passport.");
        none("Smart India Hackathon <sih@aicte-india.org>", "Congratulations! Your team is selected for the Grand Finale",
                "Your team has been shortlisted for the Smart India Hackathon 2026 Grand Finale.");
        none("Coding Ninjas <hello@codingninjas.com>", "Congratulations! You are selected",
                "Dear Candidate, You have been selected for the Data Science course with 50% scholarship. Enroll today.");
        assertAll();
    }

    // ------------------------------------------------------------------ test platforms, coaching, calendars

    @Test
    void practiceCoachingAndCalendarMailsAreNotStatuses() {
        none("HackerRank <no-reply@hackerrank.com>", "You earned a new badge",
                "Congratulations! You earned the Java (Basic) certificate. Share it with recruiters.");
        // was INTERVIEW ("interview with 20 new problems")
        none("HackerRank <no-reply@hackerrank.com>", "20 new problems added this week",
                "Sharpen your skills before your next interview with 20 new problems in Java and SQL. Solve now.");
        none("HackerEarth <noreply@hackerearth.com>", "Practice makes perfect", "Take the test and improve your rank. Invite your friends.");
        // was INTERVIEW ("Your interview is the most important step", an "interview masterclass" with a Meet link)
        none("Interview Kickstart <hello@interviewkickstart.com>", "Your seat is confirmed",
                "Your interview is the most important step. Your technical interview masterclass is scheduled for Saturday. "
                        + "Join with Google Meet: meet.google.com/abc");
        // was OFFER ("our hiring partners released offer letters")
        none("Masai School <hello@masaischool.com>", "350+ offer letters this month!",
                "Our hiring partners have released offer letters to 350+ learners this month. Get your offer letter from top "
                        + "product companies. Enroll now.");
        // was OFFER ("Got the job offer?")
        none("Scaler <hello@scaler.com>", "Got an offer? Read this before you accept",
                "Got the job offer? Here is how to negotiate your salary like a pro. Read our new blog.");
        none("Unacademy <hello@unacademy.com>", "Got the job offer? Do this next",
                "Got the job offer? Here is how to negotiate your salary and joining date.");
        // was OFFER ("we would like to offer you a place")
        none("Coursera <no-reply@coursera.org>", "We'd like to offer you a place in our next cohort",
                "We would like to offer you a place in the Data Science cohort for the role you want next. Enroll today.");
        none("Apollo Hospitals <noreply@apollohospitals.com>", "Appointment confirmation",
                "We are happy to offer you an appointment with Dr. Mehta on Monday at 10 AM for your health check-up.");
        none("Calendly <notifications@calendly.com>", "New Event: Podcast interview with Asha",
                "Your event is scheduled. Podcast interview recording for Tech Talks India.");
        // were INTERVIEW: user research, exit interviews, news interviews, live sessions
        none("Calendly <notifications@calendly.com>", "Confirmed: User interview with Acme product team",
                "A 30 minute user research interview. You will receive a gift card.");
        none("Google Calendar <calendar-notification@google.com>", "Invitation: Exit Interview - Asha @ Fri Dec 26, 2026 3pm - 3:30pm (IST)",
                "HR exit interview before your last working day. Join with Google Meet meet.google.com/xyz");
        none("Keka <noreply@keka.com>", "Exit interview scheduled", "Your exit interview is scheduled with HR on your last working day.");
        none("Google Calendar <calendar-notification@google.com>", "Invitation: Daily standup @ Mon Dec 29, 2026 10am",
                "Join with Google Meet meet.google.com/abc");
        none("Google Calendar <calendar-notification@google.com>", "Invitation: Dentist appointment @ Sat Dec 27, 2026 11am",
                "Apollo Dental, Indiranagar. Reminder 30 minutes before.");
        none("Calendly <notifications@calendly.com>", "Confirmed: HubSpot demo with Raj",
                "Your event is scheduled. Product demo of HubSpot CRM for the sales team.");
        none("Unstop <noreply@unstop.com>", "Application submitted: Flipkart GRiD 6.0",
                "You have successfully applied for Flipkart GRiD 6.0 - Software Development Track. Round 1: Online Coding Quiz on 5 Jan.");
        none("LinkedIn Premium <premium-noreply@linkedin.com>", "Special offer: 50% off Premium Career",
                "Get 50% off. Accept the offer and see who viewed your profile. Interview prep included.");
        none("YourStory <noreply@yourstory.com>", "Exclusive: Zepto CEO's first interview after the IPO",
                "In his first video interview since the IPO, Zepto's CEO talks about quick commerce.");
        none("Acme <hello@acme.com>", "Live: an interview with our CTO",
                "Join our live session: an interview with our CTO. Meeting link: zoom.us/j/123");
        assertAll();
    }

    @Test
    void mailsToTheReaderAsAnInterviewerAreNotStatuses() {
        // were INTERVIEW (and the company became "Priya", a recruiter's first name)
        none("Priya (Recruiting) <priya@mycompany.com>",
                "Invitation: Technical Interview - Rahul Kumar (Candidate) for SDE-2 @ Tue Dec 30, 2026 11am",
                "You have been added as an interviewer. Please review the candidate's resume and submit your scorecard after the "
                        + "interview. Join with Google Meet meet.google.com/abc");
        none("Greenhouse <no-reply@greenhouse.io>", "Reminder: You are interviewing Rahul Kumar today",
                "You're scheduled to interview Rahul Kumar for Java Developer today at 3 PM. Please submit your scorecard in "
                        + "Greenhouse after the interview.");
        none("Lever <no-reply@hire.lever.co>", "You've been added to the interview panel for Rahul Kumar",
                "You've been added to the interview panel for Rahul Kumar - Java Developer on Tuesday.");
        none("Workday <acme@myworkday.com>", "Interview Feedback Requested: Rahul Kumar",
                "Please submit your interview feedback for candidate Rahul Kumar.");
        assertAll();
    }

    // ------------------------------------------------------------------ scams

    @Test
    void scamOffersAndInterviewsAreDropped() {
        // the fee hid in a sentence that reads like a fraud warning ("no interview is required ... deposit"): was OFFER
        none("Amazon HR <hr@amazon-careers-india.in>", "Offer Letter - Data Entry Executive",
                "Congratulations! You have been selected for the role of Data Entry Executive at Amazon. Your offer letter is "
                        + "attached. There is no interview required, only a refundable security deposit of Rs 2,500 for the laptop "
                        + "is to be paid.");
        none("TCS <tcs.hr@tcs-careers.in>", "Joining formalities",
                "We are pleased to offer you the position of System Engineer. We do not require any money from you; only the "
                        + "refundable caution deposit of Rs 4,500 is to be paid before joining.");
        none("Amazon <amazon-jobs@amazon.jobs.biz>", "Offer for Work from Home role",
                "We are pleased to offer you the position of Data Entry Operator. A refundable laptop deposit of Rs 3,000 will be "
                        + "deducted. No interview is required.");
        // "documentation charges ... via UPI" was not seen as a fee: was OFFER for Infosys
        none("Infosys Recruitment <hr@infosys-jobs.co.in>", "Appointment Letter - Software Engineer",
                "We are pleased to offer you the position of Software Engineer at Infosys. Kindly pay the documentation charges of "
                        + "Rs 2999 via UPI to receive your appointment letter.");
        // a free-mail "offer" fell through to INTERVIEW ("You have been selected")
        none("Amazon HR <amazon.hr.india@gmail.com>", "Selected for Amazon Work From Home Job",
                "Congratulations! You have been selected for the Data Entry job at Amazon. Your offer letter is attached. Reply with "
                        + "your Aadhaar to confirm joining.");
        none("TCS HR <tcs.careers.hr@gmail.com>", "Interview Call Letter",
                "Your interview is scheduled for Monday at TCS Chennai. Kindly transfer Rs. 1500 towards interview kit before the interview.");
        // free-mail interview invitations that name no application of the reader's: were INTERVIEW
        none("TCS HR <tcs.careers.hr@gmail.com>", "Interview Call Letter - TCS",
                "Dear Candidate, your interview is scheduled for Monday 10 AM at TCS Chennai. Please bring your documents.");
        none("Infosys Recruitment <infosys.recruitment.desk@gmail.com>", "Interview for Java Developer",
                "With reference to your application on Naukri, your technical interview is scheduled on Monday.");
        none("Infosys HR <infosys.hr.recruit@gmail.com>", "Interview scheduled for Java Developer",
                "Your interview is scheduled on Monday. Kindly pay Rs 500 for the interview kit.");
        none("LinkedIn Job Alerts <jobalerts-noreply@linkedin.com.evil.in>", "Your application was sent to Acme",
                "Congratulations! We are pleased to offer you the position. Pay Rs 999 registration fee.");
        // a genuine offer with a fraud warning in it stays an offer
        is(Kind.OFFER, null, null, "TCS Talent <talent@tcs.com>", "Offer letter - System Engineer",
                "We are pleased to offer you the position of System Engineer. TCS never asks candidates for money or any fee at any stage.");
        assertAll();
    }

    // ------------------------------------------------------------------ offer words inside other statuses

    @Test
    void interviewsAndRejectionsThatSayOfferAreNeverOffers() {
        // were OFFER: an interview offered is an interview
        never(Kind.OFFER, "Acme Talent <talent@acme.com>", "Next steps",
                "Following your application, we would like to offer you an interview for the Java Developer position.");
        never(Kind.OFFER, "Acme Talent <talent@acme.com>", "Next steps", "We'd like to offer you the opportunity to interview with us for the Java role.");
        never(Kind.OFFER, "Acme Talent <talent@acme.com>", "Next steps",
                "We are pleased to offer you a place in the final round of interviews for the Java Developer role.");
        never(Kind.OFFER, "Acme Talent <talent@acme.com>", "Next steps",
                "We are pleased to offer you a place on our assessment day for the Java Developer role.");
        never(Kind.OFFER, "Acme Recruiting <recruiting@acme.com>", "Next steps",
                "Please accept our offer to interview with the team on Monday for the Java Developer role.");
        never(Kind.OFFER, "Acme Talent <talent@acme.com>", "Interview feedback", "We would like to offer you feedback on your interview for the Java role.");
        never(Kind.OFFER, "Acme Talent <talent@acme.com>", "Update on your application",
                "We would like to offer you a position in our talent pool and will reach out when a suitable role opens.");
        // a rejection for one role with an interview for another: no status (or interview), never a rejection or an offer
        missOr(Kind.INTERVIEW, "Acme Talent <talent@acme.com>", "Your application",
                "We regret to inform you that we will not be moving forward for the SDE-2 role; however, we would like to offer you an "
                        + "interview for the SDE-1 role.");
        never(Kind.OFFER, "Acme Talent <talent@acme.com>", "Update on your application",
                "Unfortunately, we have decided to extend the offer to another candidate.");
        missOr(Kind.REJECTED, "Acme Talent <talent@acme.com>", "Update on your application",
                "Thank you for your time. We have decided to offer the position to another candidate.");
        // rejections that mention future openings or other offers stay rejections
        is(Kind.REJECTED, null, null, "Acme Talent <talent@acme.com>", "Update on your application",
                "Hi Asha, Unfortunately, we will not be moving forward with your application at this time. We will keep your profile "
                        + "for future openings that match your skills.");
        is(Kind.REJECTED, null, null, "Acme Careers <careers@acme.com>", "Your application",
                "Thank you for applying. Unfortunately, we have decided to move forward with other candidates. We encourage you to "
                        + "apply for other openings and offers on our careers page.");
        is(Kind.REJECTED, null, null, "Acme Talent <talent@acme.com>", "Your application",
                "We appreciate your interest. However, we will not be moving forward with your candidacy. We encourage you to apply "
                        + "for other offers that match your profile.");
        is(Kind.REJECTED, null, null, "Acme Talent <talent@acme.com>", "Update",
                "We are unable to offer you a position at this time, but we were impressed and would like to keep your resume on file.");
        is(Kind.REJECTED, null, null, "Acme Talent <talent@acme.com>", "Update on your application",
                "Congratulations on reaching the final round. Unfortunately, we have decided to move forward with other candidates.");
        assertAll();
    }

    @Test
    void conditionsAndCancellationsAreNotRejections() {
        // "failing which" / "otherwise" make the rejection conditional: were REJECTED
        never(Kind.REJECTED, "Acme HR <hr@acme.in>", "Interview confirmation needed",
                "Kindly confirm your availability for the technical interview by EOD, failing which we will not be able to consider "
                        + "your candidature.");
        never(Kind.REJECTED, "Acme Talent <talent@acme.com>", "Coding test reminder",
                "Please complete the coding test by Friday, otherwise we will not be able to move forward with your application.");
        // an interview moved or cancelled "with a new time to follow" is no rejection (was REJECTED via "regret ... cancelled")
        missOr(Kind.INTERVIEW, "Acme Recruiting <recruiting@acme.com>", "Interview cancelled",
                "We regret to inform you that your interview scheduled for Monday has been cancelled. We will contact you with a new time.");
        missOr(Kind.INTERVIEW, "Acme Recruiting <recruiting@acme.com>", "Interview rescheduled",
                "We regret to inform you that your interview has been rescheduled to Tuesday at 11 AM. Join with Google Meet "
                        + "meet.google.com/abc");
        assertAll();
    }

    // ------------------------------------------------------------------ genuine mails that must keep working

    @Test
    void genuineStatusMailsStillWork() {
        is(Kind.APPLIED, "Swiggy", "SDE-2", "Swiggy Recruiting <no-reply@us.greenhouse-mail.io>", "Thank you for applying to Swiggy",
                "Hi Asha, Thanks for applying to Swiggy. We have received your application for the SDE-2 position and our team "
                        + "will review it.");
        is(Kind.APPLIED, "Acme", "Senior Software Engineer", "acme@myworkday.com", "We have received your application",
                "We have received your application for Senior Software Engineer. We will review it and contact you if your profile matches.");
        is(Kind.REJECTED, null, null, "Acme Talent <talent@acme.com>", "Update on your application",
                "Hi Asha, Unfortunately, we will not be moving forward with your application at this time.");
        is(Kind.ASSESSMENT, "Infosys", null, "HackerRank <no-reply@hackerrank.com>", "Invitation to take Infosys's coding test",
                "Infosys has invited you to take the Java coding test. Test duration: 90 minutes. Start the test: "
                        + "https://www.hackerrank.com/tests/x");
        is(Kind.INTERVIEW, null, null, "Calendly <notifications@calendly.com>", "Invitation: Technical Interview with Acme",
                "Your event is scheduled. Event: Technical Interview with Acme. A calendar invitation has been sent.");
        is(Kind.INTERVIEW, null, null, "Zoom <no-reply@zoom.us>", "Zoom meeting invitation - Technical Interview - Acme",
                "You are invited to a scheduled Zoom meeting. Topic: Technical Interview - Acme. Join: zoom.us/j/123");
        // a genuine offer that mentions money paid to the candidate (relocation amount) stays an offer
        is(Kind.OFFER, "Acme", "Salesforce Developer", "Neha Sharma (HR) <neha.sharma@acme.com>", "Offer Letter - Salesforce Developer",
                "Dear Asha, We are pleased to offer you the position of Salesforce Developer at Acme. Please find attached your offer "
                        + "letter. Your relocation amount of Rs 50,000 will be paid with your first salary.");
        is(Kind.OFFER, null, null, "Acme Darwinbox <noreply@darwinbox.in>", "Offer Letter for Associate Software Engineer",
                "Please find your offer letter attached. Kindly accept the offer on the portal by 30 Dec.");
        is(Kind.OFFER, "Swiggy", null, "Swiggy Talent <talent@swiggy.in>", "Your offer from Swiggy",
                "Congratulations! We are delighted to offer you the role of SDE-1 at Swiggy with a CTC of 24 LPA. Please accept the "
                        + "offer by 5 Jan.");
        is(Kind.OFFER, "", null, "HR via Docusign <dse@docusign.net>", "Please DocuSign: Employment Agreement - Asha",
                "Acme HR sent you a document to review and sign.");
        none("Landlord via Docusign <dse@docusign.net>", "Please DocuSign: Rental Agreement - Flat 302", "Ravi sent you a document to review and sign.");
        is(Kind.INTERVIEW, null, null, "Acme Recruiting <recruiting@acme.com>", "Interview reschedule",
                "Unfortunately, the interviewer is unavailable on Monday. We would like to reschedule your interview to Tuesday 11 AM.");
        is(Kind.REJECTED, "Zeta", null, "Rahul <rahul.hr@gmail.com>", "Your application for Java Developer at Zeta",
                "Unfortunately, the client has decided to move forward with other candidates.");
        // a recruiter's own name is not the company: was "Neha"
        is(Kind.INTERVIEW, "Acme", null, "Neha HR <neha.sharma@acme.com>", "Interview scheduled - Java Developer",
                "Dear Asha, your interview for the Java Developer role is scheduled on 27 Dec at 11 AM.");
        // Hindi mixed in: may be missed, never misread
        missOr(Kind.APPLIED, "Acme HR <hr@acme.in>", "Aapka application mil gaya",
                "Namaste Asha, Thank you for applying. Aapka application humein mil gaya hai. Hum jald hi contact karenge.");
        missOr(Kind.OFFER, "Acme HR <hr@acme.in>", "Selection update", "Badhai ho! Aapka selection ho gaya hai. Offer letter jald bheja jayega.");
        missOr(Kind.INTERVIEW, "Acme HR <hr@acme.in>", "Interview update", "Namaste Asha, aapka interview kal 11 baje hai.");
        missOr(Kind.REJECTED, "Acme HR <hr@acme.in>", "Application update", "Humein khed hai ki aapka selection nahi hua hai.");
        missOr(Kind.ASSESSMENT, "Acme Talent <talent@acme.com>", "Online assessment for Java Developer",
                "Please complete the online assessment within 3 days using the link below. Candidates who do not complete it will "
                        + "not be considered.");
        missOr(Kind.APPLIED, "Wipro <donotreply@wipro.com>", "Application received", "Thank you for applying to Wipro. Your application ID is 12345.");
        assertAll();
    }

    @Test
    void moreGenuineMailsFromIndianEmployers() {
        is(Kind.APPLIED, null, null, "Infosys Careers <careers@infosys.com>", "Thank you for applying",
                "Dear Candidate, Thank you for your interest in Infosys. We have received your application for the role of Senior "
                        + "Systems Engineer.");
        is(Kind.APPLIED, null, null, "TCS <noreply@tcs.com>", "TCS NQT Application Received", "Dear Candidate, your application has been received.");
        is(Kind.REJECTED, null, null, "Accenture <noreply@accenture.com>", "Your application for Associate Software Engineer",
                "Thank you for applying for the Associate Software Engineer position. Unfortunately, we will not be moving forward "
                        + "with your application.");
        is(Kind.INTERVIEW, null, null, "Startup HR <hr@startup.in>", "Interview Invitation - SDE 1",
                "Hi Asha, We would like to invite you for a technical interview on 27 Dec at 3 PM via Google Meet.");
        is(Kind.OFFER, null, null, "Startup HR <hr@startup.in>", "Offer Letter",
                "Dear Asha, Congratulations! Please find attached your offer letter for the role of SDE 1. Your date of joining is 5 Jan 2027.");
        is(Kind.APPLIED, "Amazon", null, "Amazon <no-reply@amazon.jobs>", "Thank you for applying to Amazon",
                "We have received your application for SDE II (Job ID: 123).");
        is(Kind.REJECTED, "Amazon", null, "Amazon <no-reply@amazon.jobs>", "Your application to Amazon",
                "Thank you for your interest in Amazon. After careful review, we have decided not to move forward with your application "
                        + "for SDE II.");
        // a recruiter forwarding the employer's offer: the forwarded mail is the news
        is(Kind.OFFER, "Acme", null, "Rahul (TalentCorp) <rahul@talentcorp.in>", "Fwd: Offer Letter - Java Developer",
                "Hi Asha, please see the offer below.\n---------- Forwarded message ---------\nFrom: Acme HR <hr@acme.com>\n"
                        + "Date: Mon, 1 Dec 2026\nSubject: Offer Letter\nWe are pleased to offer you the position of Java Developer at "
                        + "Acme. Your offer letter is attached.");
        is(Kind.INTERVIEW, null, null, "Acme Recruiting <no-reply@greenhouse.io>", "Interview confirmation: Java Developer",
                "Your interview with Acme is confirmed for Tuesday, 30 Dec at 11 AM IST. Join with Google Meet meet.google.com/abc");
        is(Kind.ASSESSMENT, null, null, "Acme Talent <no-reply@hire.lever.co>", "Next step: coding assessment",
                "Thank you for applying to Acme. As the next step, please complete the HackerRank coding test within 3 days.");
        is(Kind.REJECTED, null, null, "Acme <no-reply@ashbyhq.com>", "Your application to Acme",
                "Thanks for your interest in the Backend Engineer role. We have decided to proceed with other candidates whose "
                        + "experience more closely matches our needs.");
        // hiring words that the look-alike guards must not swallow
        is(Kind.INTERVIEW, null, null, "Acme Talent <talent@acme.com>", "Next round",
                "Congratulations! You have been shortlisted for Round 2 of the interview process. Our team will share the schedule.");
        is(Kind.INTERVIEW, null, null, "Acme Talent <no-reply@hire.lever.co>", "Interview invitation",
                "You are invited to interview with Acme for the Java Developer role on Monday at 11 AM.");
        is(Kind.REJECTED, null, null, "Acme Talent <talent@acme.com>", "Update on your application",
                "We have been interviewing candidates for several weeks. Unfortunately, we will not be moving forward with your application.");
        is(Kind.OFFER, null, null, "Acme Talent <talent@acme.com>", "Offer - Graduate Engineer Trainee",
                "We are pleased to offer you the position of Graduate Engineer Trainee in our 2027 cohort. You will attend a two-week "
                        + "onboarding bootcamp.");
        is(Kind.REJECTED, null, null, "Acme Talent <talent@acme.com>", "Update on your application",
                "Unfortunately, we will not be moving forward with your application. We encourage you to upskill and apply again in six months.");
        is(Kind.REJECTED, null, null, "Acme Talent <talent@acme.com>", "Interview result",
                "Thank you for attending the interview. Unfortunately, you were not successful in the interview.");
        is(Kind.REJECTED, null, null, "Acme HR <hr@acme.co.in>", "Interview result",
                "We regret to inform you that you have not cleared the technical round.");
        is(Kind.REJECTED, null, null, "Acme Talent <talent@acme.com>", "Update on your application",
                "Unfortunately, we are unable to offer you an interview for the Java Developer role at this time.");
        is(Kind.REJECTED, null, null, "Acme Talent <talent@acme.com>", "Assessment result",
                "Your assessment for the Java Developer role has been evaluated. Unfortunately, you did not clear the cut-off.");
        // a revised offer replaces the earlier one: was REJECTED ("the earlier offer was withdrawn")
        is(Kind.OFFER, null, null, "Acme Talent <talent@acme.com>", "Revised offer - Java Developer",
                "We have revised your offer for the Java Developer position. The earlier offer was withdrawn and replaced by the "
                        + "attached revised offer letter with a CTC of 18 LPA.");
        assertAll();
    }

    @Test
    void interviewLogisticsAreNotRejectionsOrOffers() {
        // were REJECTED: a postponed interview is not the end of the application
        never(Kind.REJECTED, "Acme Recruiting <no-reply@greenhouse.io>", "Interview update",
                "We are unable to proceed with the interview tomorrow due to a scheduling conflict. Please share alternate slots.");
        never(Kind.REJECTED, "Acme HR <hr@acme.in>", "Interview postponed",
                "We regret to inform you that we are unable to conduct the interview today. A new slot will be shared.");
        // was REJECTED: closed for new applications while the received ones are reviewed
        never(Kind.REJECTED, "Acme Careers <careers@acme.com>", "Application update",
                "Thank you for applying. The position is now closed for new applications; we are reviewing the applications received "
                        + "and will get back to you.");
        never(Kind.OFFER, "Acme Recruiting <no-reply@greenhouse.io>", "Interview details",
                "After the final round, the offer letter will be released to selected candidates.");
        // a free-mail "the offer has been withdrawn" names no application of the reader's
        never(Kind.REJECTED, "Rahul <rahul.hr@gmail.com>", "Offer update", "The offer has been withdrawn by the client.");
        assertAll();
    }

    @Test
    void currentEmployerHrMailsAndProfileAnalyticsAreNotStatuses() {
        // the reader's own employer runs Workday, SuccessFactors, Keka or Darwinbox too
        none("SAP SuccessFactors <noreply@successfactors.com>", "Congratulations on your promotion",
                "Congratulations! Your promotion has been approved. Please find your revised appointment letter attached.");
        none("Workday <acme@myworkday.com>", "Your expense report was rejected", "Expense report ER-123 was rejected. Reason: missing receipt.");
        none("Darwinbox <noreply@darwinbox.in>", "Your leave request has been rejected",
                "Your leave request for 24 Dec has been rejected by your manager.");
        none("Keka <noreply@keka.com>", "Your appraisal letter is ready",
                "Your appraisal letter with the revised CTC is ready. Login to Keka to view it.");
        none("Keka <noreply@keka.com>", "Your payslip for November 2026 is ready", "Your payslip is now available.");
        // was VIEWED
        none("Resume.io <hello@resume.io>", "Your resume was viewed 5 times this week",
                "Your resume was viewed 5 times this week by recruiters. Upgrade to see who.");
        assertAll();
    }

    @Test
    void quotedEarlierMailsAndPortalRoundUpsDoNotDecide() {
        // the quoted old rejection under a new interview invitation was REJECTED
        is(Kind.INTERVIEW, null, null, "Acme Talent <talent@acme.com>", "Re: Update on your application",
                "Good news! The Java Developer position has reopened and we would like to schedule an interview with you next week.\n\n"
                        + "On Mon, 1 Dec 2026 at 10:00, Acme Talent <talent@acme.com> wrote:\n"
                        + "> Unfortunately, we have decided to move forward with other candidates.");
        is(Kind.INTERVIEW, null, null, "Acme Talent <talent@acme.com>", "RE: Update on your application",
                "Good news! We would like to schedule an interview with you next week for the Java Developer role.\n\n"
                        + "-----Original Message-----\nFrom: Acme Talent\nSent: 1 Dec 2026\nSubject: Update on your application\n"
                        + "Unfortunately, we have decided to move forward with other candidates.");
        // only the quoted part of a reply is dropped: the thread's subject still tells what it is about
        is(Kind.INTERVIEW, null, null, "Acme HR <hr@acme.com>", "Re: Interview Invitation - Java Developer",
                "Noted, thanks.\n\nOn Mon, 1 Dec 2026, Asha wrote:\n> I confirm my availability for the interview.");
        none("Acme HR <hr@acme.com>", "Re: Offer Letter - Java Developer", "Received, thanks.\n\nOn Mon, 1 Dec 2026, Asha wrote:\n> I accept the offer.");
        assertThat(StatusClassifier.withoutQuote("New text.\nFrom: Acme\nSent: Monday\nOld text.", false)).isEqualTo("New text.");
        assertThat(StatusClassifier.withoutQuote("New text.\nFrom: Acme\nDate: Monday\nOld text.", true))
                .isEqualTo("New text.\nFrom: Acme\nDate: Monday\nOld text.");
        // several applications in one portal mail: was REJECTED with no company (the tracker could pick the wrong one)
        none("Naukri <info@naukri.com>", "Application status updates",
                "Java Developer - Acme: Not selected by employer\nBackend Developer - Globex: Application viewed by recruiter\n"
                        + "SDE - Initech: Application sent");
        assertAll();
    }

    // ------------------------------------------------------------------ headers and formats

    @Test
    void displayNamesCaseEncodingsHtmlAndEmptyInput() {
        // the display name never makes a mail a portal template: "LinkedIn <hr@random-mailer.com>" is an ordinary sender
        StatusClassifier.Result spoof = StatusClassifier.classify("LinkedIn <hr@random-mailer.com>", "Your application was sent to Acme",
                "Your application was sent to Acme.");
        check(spoof == null || !spoof.templated(), "a display name must not make a portal template: " + spoof);
        check(!StatusClassifier.jobBoard("random-mailer.com"), "random-mailer.com is no job board");
        none("LinkedIn <jobs-noreply@linkedin.com>", "=?UTF-8?B?WW91ciBhcHBsaWNhdGlvbiB3YXMgc2VudCB0byBBY21l?=", "x");
        is(Kind.APPLIED, null, null, "LinkedIn <jobs-noreply@linkedin.com>", "YOUR APPLICATION WAS SENT TO ACME", "Your application was sent to Acme");
        is(Kind.REJECTED, "Acme", null, "Acme Careers <careers@acme.com>", "YOUR APPLICATION STATUS",
                "UNFORTUNATELY, WE HAVE DECIDED TO MOVE FORWARD WITH OTHER CANDIDATES.");
        is(Kind.REJECTED, "Acme", null, "Acme Careers <careers@acme.com>", "Your application",
                "<html><body><div>Unfortunately, we have decided to move forward with other candidates.</div></body></html>");
        none("", "", "");
        none(null, null, null);
        check(StatusClassifier.classify("Acme <careers@acme.com>", "acme.com", null, null) == null, "null subject and body");
        check(!StatusClassifier.maybeStatus("jobalert.indeed.com", "Your application was viewed"), "alert domain triage");
        assertAll();
    }

    // ------------------------------------------------------------------ performance

    private static String repeat(String s, int length) {
        StringBuilder b = new StringBuilder(length + s.length());
        while (b.length() < length) b.append(s);
        return b.toString();
    }

    /**
     * Best of three runs, after one warm-up: catches quadratic patterns (they took 5-15 s), not machine noise.
     * The limit is generous (1 s) so the test stays reliable while the PC is busy (parallel builds measured ~450 ms).
     */
    private static final long LIMIT_MS = 1000;

    private static long millis(String from, String subject, String body) {
        StatusClassifier.classify(from, subject, body);
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long t = System.nanoTime();
            StatusClassifier.classify(from, subject, body);
            best = Math.min(best, (System.nanoTime() - t) / 1_000_000);
        }
        return best;
    }

    @Test
    void hugeAndPathologicalInputsStayFast() {
        int mb = 1 << 20;
        String co = "Acme Careers <careers@acme.com>";
        String[][] cases = {
                {co, "Your application", repeat("We have received your application for the Java Developer position. Thank you. ", mb)},
                {co, "Your application", repeat("your application for the role at Acme has been received and we ", mb)},
                {co, "Interview invitation", repeat("Aaaa Bbbb Of Cccc And Dddd For ", mb)},
                {co, "Interview invitation", repeat("Of ", mb)},
                {co, "Offer", repeat("pleased to offer you ", mb)},
                {co, "Update", repeat("we regret to inform you that ", mb)},
                {co, "Interview", "if " + repeat("technical interview ", mb)},
                {"Acme <no-reply@greenhouse.io>", "Hello", repeat("thank you for your interest in ", mb)},
                // subjects and sender headers of a megabyte took seconds to minutes (quadratic company and title patterns)
                {co, repeat("application to x ", 100_000), "We have received your application."},
                {co, repeat("Thank you for your application to Acme ", mb), "We have received your application."},
                {co, repeat("Application Interview Offer Update Invitation Acme Corp ", mb), "We have received your application."},
                {co, repeat("application | ", mb), "We have received your application."},
                {"LinkedIn <jobs-noreply@linkedin.com>", "Your application was sent to " + repeat("Acme ", mb), "y"},
                {repeat("Acme Careers ", mb) + "<careers@acme.com>", "Your application",
                        "Unfortunately, we have decided to move forward with other candidates."},
        };
        for (String[] c : cases) {
            long ms = millis(c[0], c[1], c[2]);
            check(ms < LIMIT_MS, "classify took " + ms + " ms for subject '" + c[1].substring(0, Math.min(40, c[1].length())) + "...'");
        }
        long t = System.nanoTime();
        StatusClassifier.maybeStatus("acme.com", repeat("application to x ", mb));
        long ms = (System.nanoTime() - t) / 1_000_000;
        check(ms < LIMIT_MS, "maybeStatus took " + ms + " ms on a 1 MB subject");
        assertAll();
    }
}
