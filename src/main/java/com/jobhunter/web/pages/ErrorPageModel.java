package com.jobhunter.web.pages;

import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import com.jobhunter.admin.SiteContactService;
import com.jobhunter.admin.SiteContactView;
import com.jobhunter.admin.SiteSettingsService;
import com.jobhunter.admin.SiteTexts;

/**
 * The admin's contact details for the footer of the error pages too (templates/error/...), and the site's name for
 * their header and tab title. Spring Boot's own error controller renders them, outside this package, so PageModel
 * does not reach it; and the error pages show nothing about the user, so only these two are added here.
 * publicViewOrNone and textsOrDefaults never fail: an error page must show even when the database is down (maybe the
 * reason for the error), then simply without contact details and with the default name.
 */
@ControllerAdvice(assignableTypes = ErrorController.class)
public class ErrorPageModel {

    private final SiteContactService contacts;
    private final SiteSettingsService siteSettings;

    public ErrorPageModel(SiteContactService contacts, SiteSettingsService siteSettings) {
        this.contacts = contacts;
        this.siteSettings = siteSettings;
    }

    @ModelAttribute("siteContact")
    public SiteContactView siteContact() {
        return contacts.publicViewOrNone();
    }

    @ModelAttribute("site")
    public SiteTexts site() {
        return siteSettings.textsOrDefaults();
    }
}
