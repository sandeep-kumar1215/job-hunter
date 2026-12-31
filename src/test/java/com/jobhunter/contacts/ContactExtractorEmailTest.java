package com.jobhunter.contacts;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.jobhunter.contacts.ContactExtractor.Found;

/** The sender of an application e-mail as a contact: who is kept, and where phone / LinkedIn / role may come from. */
class ContactExtractorEmailTest {

    private static final Set<String> OWN = Set.of("sandeep.kumar@gmail.com", "sandeepk");

    private static Optional<Found> of(String from, String body) {
        return ContactExtractor.fromEmail(from, body, OWN);
    }

    // ------------------------------------------------------------------ refused senders

    @Test
    void applicantSystemsAndNoReplyAreSkipped() {
        assertThat(of("Acme Recruiting <no-reply@greenhouse.io>", "Thank you for applying.\nRegards,\nPriya\n+91 98765 43210"))
                .isEmpty();
        assertThat(of("Priya Sharma <priya.sharma@hire.lever.co>", "Thanks,\nPriya Sharma\n+91 98765 43210")).isEmpty();
        assertThat(of("Workday <acme@myworkday.com>", "Your application was received.")).isEmpty();
        assertThat(of("Acme Careers <noreply@acme-corp.in>", "Regards, Acme")).isEmpty();
        assertThat(of("Acme Careers <do-not-reply@acme-corp.in>", "")).isEmpty();
    }

    @Test
    void portalsTestPlatformsSchedulersAndEsignAreSkipped() {
        assertThat(of("Naukri <info@naukri.com>", "")).isEmpty();
        assertThat(of("Priya via LinkedIn <jobs-noreply@linkedin.com>", "")).isEmpty();
        assertThat(of("HackerRank <support@hackerrankforwork.com>", "")).isEmpty();
        assertThat(of("Priya Sharma <priya@calendly.com>", "")).isEmpty();
        assertThat(of("Priya Sharma via DocuSign <dse@docusign.net>", "")).isEmpty();
        assertThat(of("Acme <jobalerts@acme-corp.in>", "")).isEmpty();
    }

    @Test
    void ownAddressesAreNeverCaptured() {
        assertThat(of("Sandeep Kumar <sandeep.kumar@gmail.com>", "Regards,\nSandeep\n+91 98765 43210")).isEmpty();
        assertThat(of("Sandeep <SandeepKumar+jobs@gmail.com>", "")).isEmpty();            // same Gmail mailbox
        assertThat(of("Sandeep <sandeepk@icloud.com>", "")).isEmpty();                     // iCloud user name
        assertThat(of("Sandeep <sandeepk@acme-corp.in>", "")).isPresent();                // a namesake elsewhere is not you
    }

    // ------------------------------------------------------------------ people

    @Test
    void recruiterAtCompanyWithSignaturePhoneAndLinkedin() {
        Found f = of("Priya Sharma <priya.sharma@acme-corp.in>", "Hi Sandeep,\nThank you for your time today. We would like to "
                + "invite you to the technical interview on 23 Dec at 11 AM.\nCall our helpline 1800 123 4567 for help.\n"
                + "Best regards,\nPriya Sharma\nTalent Acquisition Specialist | Acme Corp\nM: +91 98765 43210\n"
                + "www.linkedin.com/in/Priya-Sharma-TA").orElseThrow();
        assertThat(f).isEqualTo(new Found("Priya Sharma", "Talent Acquisition Specialist", "priya.sharma@acme-corp.in",
                "+919876543210", "https://www.linkedin.com/in/priya-sharma-ta/"));
    }

    @Test
    void gmailRecruiter() {
        Found f = of("Rahul Verma <rahul.verma.hr@gmail.com>", "Hi Sandeep,\nYour interview for the Salesforce Developer role "
                + "is scheduled for Monday.\nThanks & Regards,\nRahul Verma\nSr. Recruiter, TechNova Consulting\n"
                + "Mob: 91234 56789").orElseThrow();
        assertThat(f).isEqualTo(new Found("Rahul Verma", "Sr. Recruiter", "rahul.verma.hr@gmail.com", "+919123456789", null));
    }

    @Test
    void quotedEarlierMailIsNotRead() {
        Found f = of("Priya Sharma <priya.sharma@acme-corp.in>", "Hi Sandeep,\nSee you on Monday.\nRegards,\nPriya\n"
                + "On Mon, 21 Dec 2026 at 10:00, Rahul Verma <rahul@acme-corp.in> wrote:\n> Please call me on 98765 43210\n"
                + "> Regards,\n> Rahul\n> +91 91234 56789\n> linkedin.com/in/rahul-verma").orElseThrow();
        assertThat(f).isEqualTo(new Found("Priya Sharma", null, "priya.sharma@acme-corp.in", null, null));
        // Outlook's "From: / Sent:" header starts the quoted mail too
        Found g = of("Priya Sharma <priya.sharma@acme-corp.in>", "Confirmed.\nThanks,\nPriya\nFrom: Rahul Verma <rahul@acme-corp.in>\n"
                + "Sent: Monday, 21 December 2026 10:00\nTo: Sandeep\nSubject: Interview\nMobile: +91 91234 56789").orElseThrow();
        assertThat(g.phone()).isNull();
    }

    @Test
    void forwardedBlockIsNotRead() {
        Found f = of("Neha Gupta <neha@talentbridge.co.in>", "Hi Sandeep, forwarding the interview invite from our client.\n"
                + "Regards,\nNeha Gupta\nRecruitment Consultant\n+91 99887 76655\n"
                + "---------- Forwarded message ---------\nFrom: Priya Sharma <priya.sharma@acme-corp.in>\n"
                + "Date: Mon, 21 Dec 2026\nSubject: Interview\nRegards,\nPriya Sharma\nM: +91 98765 43210").orElseThrow();
        assertThat(f).isEqualTo(new Found("Neha Gupta", "Recruitment Consultant", "neha@talentbridge.co.in", "+919988776655", null));
        // The details of a forwarded mail are never taken, even when the forwarder signs nothing
        Found g = of("Neha Gupta <neha@talentbridge.co.in>", "FYI\n---------- Forwarded message ---------\n"
                + "From: Priya <priya@acme-corp.in>\nDate: Mon\nRegards,\nNeha Gupta\n+91 98765 43210").orElseThrow();
        assertThat(g.phone()).isNull();
    }

    @Test
    void companySwitchboardOnlyInThePersonsSignature() {
        // In Priya's own signature, next to the company address: kept
        Found f = of("Priya Sharma <priya.sharma@acme-corp.in>", "Your interview is confirmed.\nRegards,\nPriya Sharma\n"
                + "HR Manager\nAcme Corp Pvt Ltd, 4th Floor, Prestige Tech Park, Bengaluru 560103\nTel: +91 80 4000 0000").orElseThrow();
        assertThat(f.phone()).isEqualTo("+918040000000");
        assertThat(f.role()).isEqualTo("HR Manager");
        // A team signature or a company footer: not hers
        Found g = of("Priya Sharma <priya.sharma@acme-corp.in>", "Your interview is confirmed.\nRegards,\nTalent Acquisition Team\n"
                + "Acme Corp Pvt Ltd | Tel: +91 80 4000 0000").orElseThrow();
        assertThat(g.phone()).isNull();
        Found h = of("Priya Sharma <priya.sharma@acme-corp.in>", "Your interview is confirmed for Monday.\n"
                + "Acme Corp Pvt Ltd, Bengaluru | Tel: +91 80 4000 0000\nThis email is confidential and intended for the "
                + "addressee only.").orElseThrow();
        assertThat(h.phone()).isNull();
    }

    @Test
    void unsubscribeFootersAndJobListingsAreNotRead() {
        Found f = of("Priya Sharma <priya.sharma@acme-corp.in>", "We regret to inform you...\nRegards,\nPriya Sharma\n"
                + "Other open roles: Java Developer - call 98765 43210\nUnsubscribe | Manage preferences | 080 4000 1111")
                .orElseThrow();
        assertThat(f.phone()).isNull();
    }

    @Test
    void hrTeamMailboxIsKeptWithTheTeamAsRole() {
        assertThat(of("HR Team <hr@acme-corp.in>", "Regards,\nHR Team\nTel: +91 80 4000 0000"))
                .contains(new Found(null, "HR Team", "hr@acme-corp.in", null, null));
        assertThat(of("Acme Careers <careers@acme-corp.in>", "")).contains(new Found(null, "Acme Careers", "careers@acme-corp.in",
                null, null));
        assertThat(of("Talent Acquisition Team <talent.acquisition@acme-corp.in>", "")).isPresent();
        assertThat(of("<recruitment@acme-corp.in>", "")).contains(new Found(null, null, "recruitment@acme-corp.in", null, null));
    }

    @Test
    void teamNameOnAPersonalOrGeneralAddressIsSkipped() {
        assertThat(of("Acme Careers <priya.sharma@acme-corp.in>", "Regards, Priya")).isEmpty();
        assertThat(of("Talent Acquisition Team <info@acme-corp.in>", "")).isEmpty();
        assertThat(of("Acme Corp <contact@acme-corp.in>", "")).isEmpty();
        assertThat(of("info@acme-corp.in", "")).isEmpty();
    }

    @Test
    void displayNameForms() {
        assertThat(of("\"Sharma, Priya\" <priya.sharma@acme-corp.in>", "").orElseThrow().name()).isEqualTo("Priya Sharma");
        assertThat(of("Priya Sharma | Talent Acquisition <priya@acme-corp.in>", "").orElseThrow())
                .isEqualTo(new Found("Priya Sharma", "Talent Acquisition", "priya@acme-corp.in", null, null));
        assertThat(of("PRIYA SHARMA <priya@acme-corp.in>", "").orElseThrow().name()).isEqualTo("Priya Sharma");
        assertThat(of("priya sharma <priya@acme-corp.in>", "").orElseThrow().name()).isEqualTo("Priya Sharma");
        assertThat(of("=?UTF-8?Q?Priya_Sh=C3=A1rma?= <priya@acme-corp.in>", "").orElseThrow().name()).isEqualTo("Priya Shárma");
        assertThat(of("'Priya' via Acme Careers <careers@acme-corp.in>", "").orElseThrow())
                .isEqualTo(new Found(null, "Acme Careers", "careers@acme-corp.in", null, null));
    }

    @Test
    void bareAddressTakesTheSignatureNameOnlyWhenTheAddressNamesIt() {
        assertThat(of("priya.sharma@acme-corp.in", "Thanks,\nPriya Sharma\nRecruiter\n+91 98765 43210"))
                .contains(new Found("Priya Sharma", "Recruiter", "priya.sharma@acme-corp.in", "+919876543210", null));
        assertThat(of("ps1987@acme-corp.in", "Thanks,\nPriya Sharma\n+91 98765 43210").orElseThrow().name()).isNull();
    }

    @Test
    void someoneElsesSignatureGivesNothing() {
        Found f = of("Anita Rao <anita.rao@acme-corp.in>", "Please find the interview details below.\nRegards,\nRahul Verma\n"
                + "Engineering Manager\n+91 98765 43210").orElseThrow();
        assertThat(f).isEqualTo(new Found("Anita Rao", null, "anita.rao@acme-corp.in", null, null));
    }

    @Test
    void signatureWithoutSignOffStartsAtTheSendersName() {
        Found f = of("Priya Sharma <priya@acme-corp.in>", "Your assessment link is below.\nPriya Sharma | HR Executive\n"
                + "+91 98765 43210").orElseThrow();
        assertThat(f).isEqualTo(new Found("Priya Sharma", "HR Executive", "priya@acme-corp.in", "+919876543210", null));
    }

    @Test
    void mobilePreferredOverOfficeAndFaxRefused() {
        Found f = of("Priya Sharma <priya@acme-corp.in>", "Regards,\nPriya Sharma\nO: +91 80 4000 0000 | M: +91 98765 43210\n"
                + "Fax: +91 80 4000 0001").orElseThrow();
        assertThat(f.phone()).isEqualTo("+919876543210");
        Found g = of("Priya Sharma <priya@acme-corp.in>", "Regards,\nPriya Sharma\nFax: +91 80 4000 0001").orElseThrow();
        assertThat(g.phone()).isNull();
    }

    @Test
    void placeholderAndBrokenSendersAreSkipped() {
        assertThat(of(null, "x")).isEmpty();
        assertThat(of("", "x")).isEmpty();
        assertThat(of("Priya <priya@example.com>", "")).isEmpty();
        assertThat(of("not an address", "")).isEmpty();
        assertThat(of("Mailer <mailer-daemon@acme-corp.in>", "")).isEmpty();
    }
}
