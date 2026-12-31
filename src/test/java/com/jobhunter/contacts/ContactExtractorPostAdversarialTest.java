package com.jobhunter.contacts;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.jobhunter.contacts.ContactExtractor.Found;

/** 30 adversarial posts: numbers that are not an HR contact, and posts with two recruiters. */
class ContactExtractorPostAdversarialTest {

    private static List<Found> of(String post) {
        return ContactExtractor.fromPost(post);
    }

    @Test
    void bankLoanInsuranceAndRechargeNumbersAreNotContacts() {
        assertThat(of("HDFC Bank customer care: 1800-202-6161 / 1860 267 6161")).isEmpty();                 // 1
        assertThat(of("Get instant personal loan up to 5 lakh! Call 9876543210 now")).isEmpty();             // 2
        assertThat(of("Credit card offers - call 9123456789 for lifetime free card")).isEmpty();             // 3
        assertThat(of("Low EMI home loans, check your CIBIL: 9988776655")).isEmpty();                        // 4
        assertThat(of("Term insurance plan 1 crore cover, call 8877665544")).isEmpty();                     // 5
        assertThat(of("Mobile recharge of Rs 199 done on 9876543210")).isEmpty();                            // 6
        assertThat(of("Get 10% cashback, WhatsApp 9876543210")).isEmpty();                                   // 7
    }

    @Test
    void coursePromotionsAreNotContacts() {
        assertThat(of("Join our Salesforce course! Fees 15000. Call 9876543210")).isEmpty();                 // 8
        assertThat(of("Free demo class on Saturday - call 9876543210")).isEmpty();                           // 9
        assertThat(of("Admissions open for Java full stack batch, contact 9876543210")).isEmpty();           // 10
        assertThat(of("Enroll now: 9876543210 (placement assistance)")).isEmpty();                           // 11
    }

    @Test
    void tollFreeNumbersAreNotPhones() {
        assertThat(of("For queries call 1800-123-4567")).isEmpty();                                          // 12
        assertThat(of("Toll free: 1800 419 0000")).isEmpty();                                                // 13
        assertThat(of("Helpline 9876543210 (24x7)")).isEmpty();                                              // 14
    }

    @Test
    void codesIdsAndAccountNumbersAreNotPhones() {
        assertThat(of("IFSC: HDFC0001234, GSTIN: 29ABCDE1234F1Z5, PAN: ABCDE1234F")).isEmpty();             // 15
        assertThat(of("Aadhaar 1234 5678 9012")).isEmpty();                                                  // 16
        assertThat(of("Verify ID 9187 6543 2101 at the gate")).isEmpty();                                    // 17
        assertThat(of("Ref no 9187-6543-2101")).isEmpty();                                                   // 18
        assertThat(of("Invoice No: 9876543210 dated 21-12-2026")).isEmpty();                                 // 19
        assertThat(of("PNR 8765432109, Booking ref 7012345678")).isEmpty();                                  // 20
        assertThat(of("Policy No. 9876543210")).isEmpty();                                                   // 21
        assertThat(of("UPI: 9876543210@ybl")).isEmpty();                                                     // 22
        assertThat(of("Application No: 9876543210")).isEmpty();                                              // 23
    }

    @Test
    void numbersInsideLinksAreNotPhones() {
        assertThat(of("Details: https://acme.in/contact?phone=+919876543210")).isEmpty();                    // 24
        assertThat(of("See acme.in/call/+91-98765-43210 for more")).isEmpty();                               // 25
    }

    @Test
    void emojiSeparatedLines() {
        assertThat(of("🎯 Openings: 25 | 💼 Exp: 2-5 yrs | 💰 CTC: 6-9 LPA | 📅 22/12/2026 | 📍 560103 | 🆔 Req 7012345678"))
                .isEmpty();                                                                                  // 26
        assertThat(of("🔥 Java Developer 🔥\n📞 HR Priya: 98765 43210 📞")).extracting(Found::phone)
                .containsExactly("+919876543210");                                                           // 27
    }

    @Test
    void twoRecruitersInOnePost() {
        assertThat(of("Contact: Priya (HR) 98765 43210 / Rahul (TA) 91234 56789")).containsExactly(              // 28
                new Found("Priya", "HR", null, "+919876543210", null), new Found("Rahul", "TA", null, "+919123456789", null));
        assertThat(of("Priya Sharma (HR)\n98765 43210\n\nRahul Verma (Recruiter)\n91234 56789")).containsExactly( // 29
                new Found("Priya Sharma", "HR", null, "+919876543210", null),
                new Found("Rahul Verma", "Recruiter", null, "+919123456789", null));
    }

    @Test
    void aPastedCvIsNotAContact() {
        assertThat(of("RESUME\nSandeep Kumar\nSalesforce Developer\nEmail: sandeep.k@gmail.com | Phone: +91 98765 43210\n"
                + "LinkedIn: linkedin.com/in/sandeep-kumar-sf\nCareer Objective: to grow as a developer\n"
                + "Date of Birth: 01-01-1995\nLanguages Known: English, Hindi")).isEmpty();                    // 30
        // A real post that only lists skills and education keeps its contact
        assertThat(of("Hiring Java developer\nSkills: Spring Boot\nEducation: B.Tech\nShare CV: hr@zentrix-tech.in"))
                .extracting(Found::email).containsExactly("hr@zentrix-tech.in");
    }
}
