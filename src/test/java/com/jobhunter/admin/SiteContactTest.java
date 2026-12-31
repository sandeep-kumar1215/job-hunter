package com.jobhunter.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jobhunter.security.AppUser;
import com.jobhunter.service.SettingsStore;

import jakarta.servlet.RequestDispatcher;

/**
 * The site's contact details (Admin → Settings → Contact details): only the admin may change them, and only with
 * the CSRF token; every value is checked (links https only and on their own website, the shape of an e-mail address
 * and a phone number, the length); everybody sees only the filled fields; and the footer of every page shows them,
 * the error pages included. The details are emptied again after every test.
 */
class SiteContactTest extends AdminTestSupport {

    private static final String EMAIL = "priya@example.com";
    private static final String LINKEDIN = "https://www.linkedin.com/in/priya-sharma";
    private static final String CONTACT_API = "/api/admin/site-contact";

    @Autowired SiteContactService contacts;
    @Autowired SettingsStore store;

    @AfterEach
    void noContactDetailsAgain() {
        contacts.change(SiteContact.NONE);
    }

    private ResultActions save(String json) throws Exception {
        return mvc.perform(put(CONTACT_API).with(as(admin)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private static SiteContact detailsWith(String email, String phone, String whatsapp, String linkedin) {
        return new SiteContact("Priya Sharma", "Java developer in Bengaluru", email, phone, whatsapp, linkedin,
                null, null, null, null, null);
    }

    private String pageAsHtml(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    // ------------------------------------------------------------------ saving and what everybody sees

    @Test
    void theAdminSavesHisDetailsAndEverybodySeesOnlyTheFilledOnes() throws Exception {
        save("{\"name\":\"Priya Sharma\",\"email\":\"" + EMAIL + "\",\"linkedin\":\"" + LINKEDIN + "\",\"phone\":\"  \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contact.email").value(EMAIL))
                .andExpect(jsonPath("$.fields.length()").value(SiteContactField.values().length));

        mvc.perform(get("/api/site/contact"))                       // nobody signed in
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Priya Sharma"))
                .andExpect(jsonPath("$.about").doesNotExist())
                .andExpect(jsonPath("$.links.length()").value(2))
                .andExpect(jsonPath("$.links[0].kind").value("email"))
                .andExpect(jsonPath("$.links[0].href").value("mailto:" + EMAIL))
                .andExpect(jsonPath("$.links[1].kind").value("linkedin"))
                .andExpect(jsonPath("$.links[1].href").value(LINKEDIN))
                .andExpect(jsonPath("$.links[1].text").value("linkedin.com/in/priya-sharma"))
                .andExpect(jsonPath("$.links[1].iconOnly").value(true));
    }

    @Test
    void phoneNumbersBecomeTelAndWhatsAppLinksWithDigitsOnly() {
        contacts.change(detailsWith(null, "+91 98765-43210", "+91 98765 43210", null));

        SiteContactView view = contacts.publicView();

        assertThat(view.links()).extracting(SiteContactView.Link::href)
                .containsExactly("tel:+919876543210", "https://wa.me/919876543210");
        assertThat(view.links()).extracting(SiteContactView.Link::text).containsExactly("+91 98765-43210", "+91 98765 43210");
    }

    @Test
    void anEmptiedFieldIsRemovedAndNoLongerShown() throws Exception {
        contacts.change(detailsWith(EMAIL, null, null, LINKEDIN));

        save("{\"email\":\"" + EMAIL + "\",\"linkedin\":\"\"}").andExpect(status().isOk());

        assertThat(contacts.current().linkedin()).isNull();
        assertThat(contacts.publicView().links()).extracting(SiteContactView.Link::kind).containsExactly("email");
    }

    // ------------------------------------------------------------------ the checks

    @ParameterizedTest(name = "{0} = {1}")
    @CsvSource(delimiter = '|', value = {
            "linkedin  | https://evil.example.com/in/priya       | linkedin.com",
            "linkedin  | https://linkedin.com.evil.example/in/x  | linkedin.com",
            "linkedin  | https://www.linkedin.com@evil.example/  | https://",
            "instagram | https://www.linkedin.com/in/priya       | instagram.com",
            "x         | https://x.com.evil.example/priya        | x.com or twitter.com",
            "youtube   | https://youtube.evil.example/@priya     | youtube.com",
            "linkedin  | http://www.linkedin.com/in/priya        | https://",
            "website   | http://priya.example                    | https://",
            "website   | javascript:alert(1)                     | https://",
            "github    | github.com/priya                        | https://",
            "email     | priya-at-example.com                    | E-mail",
            "email     | priya@example.com?subject=hi            | E-mail",
            "phone     | call me maybe                           | Phone",
            "phone     | 12345                                   | Phone",
            "whatsapp  | 98765 43210                             | country code",
    })
    void aValueThatBreaksARuleIsRefusedWithAMessageThatSaysWhatToFix(String field, String value, String messagePart)
            throws Exception {
        save("{\"" + field + "\":\"" + value + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString(messagePart)));

        assertThat(contacts.current()).isEqualTo(SiteContact.NONE);      // nothing was saved
    }

    @Test
    void aTooLongValueIsRefused() throws Exception {
        String about = "a".repeat(SiteContactField.ABOUT.maxLength() + 1);

        save("{\"about\":\"" + about + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value(containsString("too long")));
    }

    @ParameterizedTest(name = "{0} = {1}")
    @CsvSource(delimiter = '|', value = {
            "LINKEDIN  | https://in.linkedin.com/in/priya",
            "X         | https://twitter.com/priya",
            "YOUTUBE   | https://youtu.be/abc123",
            "GITHUB    | https://github.com/priya",
            "WEBSITE   | https://priya.example/about?lang=en",
    })
    void aLinkOnTheRightWebsiteIsAcceptedAlsoOnASubdomain(SiteContactField field, String link) {
        assertThat(SiteContactService.checked(field, link)).isEqualTo(link);
    }

    @Test
    void aLinkTypedWithCapitalsIsSavedWithASmallHttps() {
        assertThat(SiteContactService.checked(SiteContactField.GITHUB, "HTTPS://github.com/priya"))
                .isEqualTo("https://github.com/priya");
    }

    @Test
    void aValueEditedByHandInTheDatabaseThatBreaksARuleIsNeverShown() {
        contacts.change(detailsWith(EMAIL, null, null, null));
        store.set("site.contact.website", "javascript:alert(1)");

        assertThat(contacts.current().website()).isNull();
        assertThat(contacts.current().email()).isEqualTo(EMAIL);
    }

    // ------------------------------------------------------------------ who may change them

    @Test
    void onlyTheAdminMayReadOrChangeTheDetailsAndOnlyWithTheCsrfToken() throws Exception {
        AppUser visitor = visitor("contact-visitor");
        String body = "{\"email\":\"" + EMAIL + "\"}";

        mvc.perform(get(CONTACT_API).with(as(visitor))).andExpect(status().isForbidden());
        mvc.perform(put(CONTACT_API).with(as(visitor)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(put(CONTACT_API).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))   // nobody signed in
                .andExpect(status().isUnauthorized());
        mvc.perform(put(CONTACT_API).with(as(admin)).contentType(MediaType.APPLICATION_JSON).content(body))  // no CSRF token
                .andExpect(status().isForbidden());

        assertThat(contacts.current().email()).isNull();
    }

    // ------------------------------------------------------------------ the footer of every page

    @Test
    void theFooterOfEveryPageShowsTheDetails() throws Exception {
        contacts.change(detailsWith(EMAIL, "+91 98765 43210", null, LINKEDIN));
        AppUser visitor = visitor("contact-footer-visitor");

        for (String html : new String[] {
                pageAsHtml(get("/privacy")),                                 // a public page, nobody signed in
                pageAsHtml(get("/contact")),                                 // the Contact page
                pageAsHtml(get("/home").with(as(visitor))),                  // a job seeker's page
                pageAsHtml(get("/admin/settings").with(as(admin))),          // an admin's page
        }) {
            assertThat(html).contains("href=\"mailto:" + EMAIL + "\"", "href=\"tel:+919876543210\"",
                    "href=\"" + LINKEDIN + "\"", "rel=\"noopener noreferrer\"", "/img/contact-icons.svg#linkedin",
                    "Priya Sharma");
        }
    }

    @Test
    void theErrorPagesShowTheDetailsToo() throws Exception {
        contacts.change(detailsWith(EMAIL, null, null, null));

        String html = mvc.perform(get("/error").requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404).accept(MediaType.TEXT_HTML))
                .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();

        assertThat(html).contains("This page does not exist", "href=\"mailto:" + EMAIL + "\"");
    }

    @Test
    void withoutDetailsTheFooterHasNoContactPartAndTheContactPageSaysSo() throws Exception {
        assertThat(pageAsHtml(get("/privacy"))).doesNotContain("site-contact-links", "href=\"/contact\"");
        assertThat(pageAsHtml(get("/contact"))).contains("No contact details yet");
    }
}
