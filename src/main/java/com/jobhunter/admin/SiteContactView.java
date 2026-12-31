package com.jobhunter.admin;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * The site's contact details as every visitor sees them: in the footer of every page (templates/layout.html), on the
 * Contact page (/contact) and from GET /api/site/contact (the sign-in pages, which are plain files). Only the filled
 * fields: an empty name or about line is left out of the JSON, and links holds only the filled ways to get in touch,
 * each with its address ready to use.
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record SiteContactView(String name, String about, List<Link> links) {

    /** Nothing filled in: the footer has no contact part and /contact says so. */
    public static final SiteContactView NONE = new SiteContactView(null, null, List.of());

    /**
     * One way to get in touch.
     * @param kind     the field's key ("email", "linkedin", ...): also the name of its icon in /img/contact-icons.svg
     * @param label    "E-mail", "LinkedIn", ...
     * @param text     what the page shows, e.g. "priya@example.com" or "linkedin.com/in/priya"
     * @param href     mailto:, tel: or an https:// address (WhatsApp: https://wa.me/...), checked by SiteContactService
     * @param iconOnly true for a link to a profile or site: the footer shows only its round icon
     */
    public record Link(String kind, String label, String text, String href, boolean iconOnly) {

        /** Web addresses open in a new tab; mailto: and tel: open the visitor's e-mail or phone app instead. */
        public boolean opensNewTab() {
            return href.startsWith("https://");
        }
    }

    /** True when the admin filled in at least one field (not named isEmpty, so the JSON gets no extra "empty"). */
    public boolean hasDetails() {
        return name != null || about != null || !links.isEmpty();
    }
}
