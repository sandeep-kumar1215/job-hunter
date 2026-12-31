package com.jobhunter.contacts;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.jobhunter.contacts.ContactExtractor.Found;

/** Contacts in Indian job posts (WhatsApp / Telegram): what is taken, and the numbers that are never phones. */
class ContactExtractorPostTest {

    private static List<Found> of(String post) {
        return ContactExtractor.fromPost(post);
    }

    // ------------------------------------------------------------------ positives

    @Test
    void mailPhoneAndLabelledNameOnOneLineAreOnePerson() {
        List<Found> f = of("Hiring: Java Developer (2-5 yrs) | Acme Technologies | Bengaluru\nCTC: 12-18 LPA\n"
                + "Interested candidates share CV at hr@acme.in / WhatsApp 98765 43210 (Priya, Talent Acquisition)");
        assertThat(f).containsExactly(new Found("Priya", "Talent Acquisition", "hr@acme.in", "+919876543210", null));
    }

    @Test
    void contactLabelWithRoleInBrackets() {
        List<Found> f = of("Urgent opening: Salesforce Developer\nExp: 3+ yrs\nContact: Rahul Verma (HR) - 91234 56789");
        assertThat(f).containsExactly(new Found("Rahul Verma", "HR", null, "+919123456789", null));
    }

    @Test
    void hrDashName() {
        List<Found> f = of("Java backend role, Pune\nHR - Rahul: +91-99887-76655");
        assertThat(f).containsExactly(new Found("Rahul", "HR", null, "+919988776655", null));
    }

    @Test
    void talentAcquisitionLabel() {
        List<Found> f = of("SDE-1 at Zeta\nTalent Acquisition: Neha Gupta, neha.gupta@zeta.tech");
        assertThat(f).containsExactly(new Found("Neha Gupta", "Talent Acquisition", "neha.gupta@zeta.tech", null, null));
    }

    @Test
    void recruiterName() {
        List<Found> f = of("Spring Boot developer, Chennai\nRecruiter Name: Amit Kumar\nPh: 080-4123 4567");
        assertThat(f).containsExactly(new Found("Amit Kumar", "Recruiter", null, "+918041234567", null));
    }

    @Test
    void signOffWithNameAndRoleOnOneLine() {
        List<Found> f = of("We are hiring LWC developers.\nMail your CV to neha@technova.co.in\nRegards, Neha | HR Manager");
        assertThat(f).hasSize(1);
        assertThat(f.get(0).email()).isEqualTo("neha@technova.co.in");
    }

    @Test
    void signatureBlockAfterThanksAndRegards() {
        List<Found> f = of("Apex developer, 3-6 yrs, Hyderabad\nApply: https://forms.gle/abc123\n\nThanks & Regards,\nNeha Singh\n"
                + "Sr. HR Executive | TechNova Solutions\nMob: +91 99887 76655\nEmail: neha.singh@technova.co.in");
        assertThat(f).containsExactly(new Found("Neha Singh", "Sr. HR Executive", "neha.singh@technova.co.in", "+919988776655", null));
    }

    @Test
    void twoPeopleInAContactList() {
        List<Found> f = of("For queries contact:\nHR - Priya 98765 43210\nHR - Rahul 91234 56789");
        assertThat(f).containsExactly(new Found("Priya", "HR", null, "+919876543210", null),
                new Found("Rahul", "HR", null, "+919123456789", null));
    }

    @Test
    void honorific() {
        List<Found> f = of("Walk-in for Java developers. Call Ms. Kavya Rao on 7012345678");
        assertThat(f).containsExactly(new Found("Kavya Rao", null, null, "+917012345678", null));
    }

    @Test
    void whatsappLink() {
        List<Found> f = of("Apply on WhatsApp: https://wa.me/919876501234?text=Hi");
        assertThat(f).containsExactly(new Found(null, null, null, "+919876501234", null));
    }

    @Test
    void linkedinProfileOnly() {
        List<Found> f = of("Connect with the hiring manager: https://www.linkedin.com/in/Priya-Sharma-HR/\n"
                + "Company page: https://www.linkedin.com/company/acme/ and job https://www.linkedin.com/jobs/view/123456789/");
        assertThat(f).containsExactly(new Found(null, null, null, null, "https://www.linkedin.com/in/priya-sharma-hr/"));
    }

    @Test
    void bareLinkedinProfileWithoutScheme() {
        assertThat(of("DM me: linkedin.com/in/rahul-ta-123")).extracting(Found::linkedinUrl)
                .containsExactly("https://www.linkedin.com/in/rahul-ta-123/");
    }

    @Test
    void phoneFormats() {
        assertThat(of("Call 09876543210").get(0).phone()).isEqualTo("+919876543210");
        assertThat(of("Call (+91) 98765-43210").get(0).phone()).isEqualTo("+919876543210");
        assertThat(of("Mob.98765.43210").get(0).phone()).isEqualTo("+919876543210");
        assertThat(of("Call 0091 98765 43210").get(0).phone()).isEqualTo("+919876543210");
        assertThat(of("Office: 011-23456789").get(0).phone()).isEqualTo("+911123456789");
        assertThat(of("Phone: +91 80 4123 4567").get(0).phone()).isEqualTo("+918041234567");
    }

    @Test
    void twoNumbersSeparatedBySpaceAreTwoContacts() {
        assertThat(of("Call 9876543210 9123456789")).extracting(Found::phone).containsExactly("+919876543210", "+919123456789");
    }

    @Test
    void companyMailboxesAreKept() {
        assertThat(of("Send your resume to careers@infosys.com or recruitment@wipro.co.in")).extracting(Found::email)
                .containsExactly("careers@infosys.com", "recruitment@wipro.co.in");
    }

    @Test
    void sameNumberTwiceIsOnePerson() {
        List<Found> f = of("📞 98765 43210\n\nContact: Priya (HR) 98765 43210");
        assertThat(f).containsExactly(new Found("Priya", "HR", null, "+919876543210", null));
    }

    @Test
    void atMostFiveContacts() {
        assertThat(of("a1@acme.in\na2@acme.in\na3@acme.in\na4@acme.in\na5@acme.in\na6@acme.in\na7@acme.in")).hasSize(5);
    }

    // ------------------------------------------------------------------ negatives

    @Test
    void salariesAndCtcAreNotPhones() {
        assertThat(of("CTC: ₹ 9,00,000 - 12,00,000 PA\nSalary: 600000 - 900000 per annum\nPackage: 12-18 LPA")).isEmpty();
        assertThat(of("CTC 7500000000")).isEmpty();
        assertThat(of("Budget Rs 6000000000")).isEmpty();
        assertThat(of("Offer 9000000000 LPA")).isEmpty();
    }

    @Test
    void jobIdsAreNotPhones() {
        assertThat(of("Req ID 1234567890 - Java Developer")).isEmpty();
        assertThat(of("Job ID: 7012345678")).isEmpty();
        assertThat(of("Ref No. 9876543210")).isEmpty();
        assertThat(of("Requisition 8123456789")).isEmpty();
    }

    @Test
    void experienceDatesPinCodesAndYearsAreNotPhones() {
        assertThat(of("Experience: 3-6 years\nWalk-in: 22.12.2026 to 24.12.2026, 10 AM - 4 PM\n"
                + "Venue: Prestige Tech Park, Bengaluru - 560103\nBatch: 2023/2024/2025\nNotice: 0-30 days")).isEmpty();
    }

    @Test
    void numbersInsideLinksAreNotPhones() {
        assertThat(of("Apply: https://www.naukri.com/job-listings-java-developer-acme-3-to-5-years-221225001234\n"
                + "More: https://careers.acme.com/jobs/9876543210 and acme.com/careers/9123456789")).isEmpty();
    }

    @Test
    void noReplyPortalAndPlaceholderAddressesAreRefused() {
        assertThat(of("Queries: noreply@acme.com, do-not-reply@acme.in, alerts@acme.in, mailer-daemon@acme.in")).isEmpty();
        assertThat(of("Write to jobs@naukri.com or recruiter@linkedin.com or acme@myworkday.com")).isEmpty();
        assertThat(of("Send CV to hr@example.com, logo@2x.png")).isEmpty();
    }

    @Test
    void channelPromotionIsNotAContact() {
        assertThat(of("Follow our channel for daily updates: linkedin.com/in/jobs-guru\nJoin our WhatsApp group, admin 98765 43210"))
                .isEmpty();
        assertThat(of("Registration fee Rs 500, pay on GPay 98765 43210")).isEmpty();
    }

    @Test
    void whatsappExportAuthorIsNotAContact() {
        assertThat(of("[21/12/26, 10:15 am] +91 98765 43210: Hiring Java devs, apply https://acme.com/jobs/1")).isEmpty();
    }

    @Test
    void namesAreNeverInvented() {
        List<Found> f = of("Contact HR at hr@acme.in");
        assertThat(f).containsExactly(new Found(null, null, "hr@acme.in", null, null));
        // A label that names a company or a city is not a person
        assertThat(of("Contact: Acme Technologies - 98765 43210").get(0).name()).isNull();
        assertThat(of("Contact: Bengaluru Office - 98765 43210").get(0).name()).isNull();
    }

    @Test
    void aNameWithoutAnyContactDetailIsDropped() {
        assertThat(of("Contact: Priya Sharma (HR)\nApply on the careers page")).isEmpty();
    }

    @Test
    void repeatedDigitsAreNotAPhone() {
        assertThat(of("Call 99999 99999")).isEmpty();
    }

    @Test
    void emptyAndNull() {
        assertThat(of(null)).isEmpty();
        assertThat(of("  ")).isEmpty();
    }
}
