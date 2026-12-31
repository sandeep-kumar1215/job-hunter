package com.jobhunter.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.admin.SiteContactService;
import com.jobhunter.admin.SiteContactView;

/**
 * The site's contact details for everybody, signed in or not (GET /api/site/contact; public in SecurityConfig).
 * The sign-in pages are plain files, so their scripts (auth.js, two-step.js) ask here; every other page gets the
 * same details from the server already (web/pages/PageModel). Only the filled fields, and nothing else: no account,
 * no setting, no secret.
 */
@RestController
public class SiteContactController {

    private final SiteContactService contacts;

    public SiteContactController(SiteContactService contacts) {
        this.contacts = contacts;
    }

    @GetMapping("/api/site/contact")
    public SiteContactView contact() {
        return contacts.publicView();
    }
}
