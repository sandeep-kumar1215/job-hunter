package com.jobhunter.contacts;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ContactFormatTest {

    @Test
    void indianAndInternationalPhones() {
        assertThat(ContactFormat.normalizePhone("+91 98765 43210")).isEqualTo("+919876543210");
        assertThat(ContactFormat.normalizePhone("098765-43210")).isEqualTo("+919876543210");
        assertThat(ContactFormat.normalizePhone("9876543210")).isEqualTo("+919876543210");
        assertThat(ContactFormat.normalizePhone("0091 98765 43210")).isEqualTo("+919876543210");
        assertThat(ContactFormat.normalizePhone("+91-80-4123-4567")).isEqualTo("+918041234567");
        assertThat(ContactFormat.normalizePhone("+1 (415) 555-0100")).isEqualTo("+14155550100");
        assertThat(ContactFormat.normalizePhone("tel:+44 (0)20 7946 0958")).isEqualTo("+442079460958");
    }

    @Test
    void rejectsYearsSalariesAndShortNumbers() {
        for (String s : new String[] {"2026", "2025-2026", "22.12.2026", "12,00,000", "₹ 1200000", "1200000", "12 LPA",
                "12345", "+91 98765 4321", "98765+43210", "", null, "call me", "0000000000"}) {
            assertThat(ContactFormat.normalizePhone(s)).as(String.valueOf(s)).isNull();
        }
    }

    @Test
    void linksForPhones() {
        assertThat(ContactFormat.whatsappUrl("98765 43210")).isEqualTo("https://wa.me/919876543210");
        assertThat(ContactFormat.telUrl("98765 43210")).isEqualTo("tel:+919876543210");
        assertThat(ContactFormat.whatsappUrl("nope")).isNull();
        assertThat(ContactFormat.telUrl(null)).isNull();
    }

    @Test
    void linkedinProfilesOnly() {
        String c = "https://www.linkedin.com/in/rahul-sharma-12ab/";
        assertThat(ContactFormat.canonicalLinkedin("https://www.linkedin.com/in/rahul-sharma-12ab")).isEqualTo(c);
        assertThat(ContactFormat.canonicalLinkedin("linkedin.com/in/Rahul-Sharma-12ab/")).isEqualTo(c);
        assertThat(ContactFormat.canonicalLinkedin("http://in.linkedin.com/in/rahul-sharma-12ab?trk=abc")).isEqualTo(c);
        assertThat(ContactFormat.canonicalLinkedin("https://mobile.linkedin.com/in/rahul-sharma-12ab/details/experience/")).isEqualTo(c);
        assertThat(ContactFormat.canonicalLinkedin("www.linkedin.com/in/rahul-sharma-12ab#x")).isEqualTo(c);
        for (String s : new String[] {"https://www.linkedin.com/company/acme/", "https://www.linkedin.com/jobs/view/123",
                "https://www.linkedin.com/posts/abc_123", "https://evil.com/linkedin.com/in/x", "linkedin.com/in/john doe",
                "javascript:alert(1)//linkedin.com/in/x", "https://lnkd.in/abc", "", null}) {
            assertThat(ContactFormat.canonicalLinkedin(s)).as(String.valueOf(s)).isNull();
        }
    }

    @Test
    void emails() {
        assertThat(ContactFormat.normalizeEmail(" Priya.S@Example.COM ")).isEqualTo("priya.s@example.com");
        assertThat(ContactFormat.normalizeEmail("mailto:hr@acme.co.in")).isEqualTo("hr@acme.co.in");
        assertThat(ContactFormat.normalizeEmail("<hr+jobs@acme.io>")).isEqualTo("hr+jobs@acme.io");
        for (String s : new String[] {"not an email", "a@b", "a@@b.com", "a b@c.com", "logo@2x.png", ".a@b.com", "", null}) {
            assertThat(ContactFormat.normalizeEmail(s)).as(String.valueOf(s)).isNull();
        }
    }
}
