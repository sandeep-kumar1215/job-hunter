package com.jobhunter.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.admin.SiteSettingsService;

/**
 * The site's own words for everybody, signed in or not (GET /api/site/settings; public in SecurityConfig): the app
 * name, tagline, landing headline and sub-line, the skill chips and role ideas offered to job seekers, and the
 * cities of the Location filter, as the admin set them in Admin → Settings. The sign-in pages (plain files: auth.js,
 * two-step.js), the Jobs page's "Pick your skills" (js/pages/jobs.js) and the role ideas of the Profile page
 * (js/parts/preferences.js) read it. Nothing else: no account, no other setting, no secret.
 */
@RestController
public class SiteSettingsController {

    private final SiteSettingsService siteSettings;

    public SiteSettingsController(SiteSettingsService siteSettings) {
        this.siteSettings = siteSettings;
    }

    @GetMapping("/api/site/settings")
    public SiteSettingsService.PublicSettings settings() {
        return siteSettings.publicSettings();
    }
}
