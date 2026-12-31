package com.jobhunter.admin;

import java.util.Map;

/**
 * The site's contact details as the admin types them in Admin → Settings → Contact details (the body of PUT and the
 * answer of GET /api/admin/site-contact): one text per field, null or empty = not shown anywhere.
 * SiteContactService checks and saves them; visitors see SiteContactView (the filled fields only).
 */
public record SiteContact(String name, String about, String email, String phone, String whatsapp, String linkedin,
                          String instagram, String x, String github, String youtube, String website) {

    /** No details at all: the footer has no contact part. */
    public static final SiteContact NONE = new SiteContact(null, null, null, null, null, null, null, null, null, null, null);

    /** The value of one field (null when it is empty). */
    public String valueOf(SiteContactField field) {
        return switch (field) {
            case NAME -> name;
            case ABOUT -> about;
            case EMAIL -> email;
            case PHONE -> phone;
            case WHATSAPP -> whatsapp;
            case LINKEDIN -> linkedin;
            case INSTAGRAM -> instagram;
            case X -> x;
            case GITHUB -> github;
            case YOUTUBE -> youtube;
            case WEBSITE -> website;
        };
    }

    /** The details from one value per field; a field missing from the map stays empty. */
    static SiteContact of(Map<SiteContactField, String> values) {
        return new SiteContact(values.get(SiteContactField.NAME), values.get(SiteContactField.ABOUT),
                values.get(SiteContactField.EMAIL), values.get(SiteContactField.PHONE),
                values.get(SiteContactField.WHATSAPP), values.get(SiteContactField.LINKEDIN),
                values.get(SiteContactField.INSTAGRAM), values.get(SiteContactField.X),
                values.get(SiteContactField.GITHUB), values.get(SiteContactField.YOUTUBE),
                values.get(SiteContactField.WEBSITE));
    }
}
