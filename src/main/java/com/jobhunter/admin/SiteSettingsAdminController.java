package com.jobhunter.admin;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin → Settings → Site texts, Suggestions for job seekers and Cities (SiteSettingsService). Under /api/admin/**,
 * so SecurityConfig lets only ADMIN users in, and a save needs the CSRF token like every change. Each card has its
 * own PUT; every answer is the whole form again. A refused value gives 400 {"error": "..."} (AdminErrorHandler),
 * naming the box and the line.
 */
@RestController
@RequestMapping("/api/admin/site-settings")
public class SiteSettingsAdminController {

    /** The two boxes of "Suggestions for job seekers", one item per line; an empty box = the default list. */
    public record SuggestionsChange(String skills, String roles) {}

    /** The box of "Cities", one city per line: "Bengaluru = Bangalore, Bengalooru"; empty = the default list. */
    public record CitiesChange(String cities) {}

    private final SiteSettingsService siteSettings;

    public SiteSettingsAdminController(SiteSettingsService siteSettings) {
        this.siteSettings = siteSettings;
    }

    @GetMapping
    public SiteSettingsService.AdminView get() {
        return siteSettings.adminView();
    }

    /** The app name, tagline, headline and sub-line; every page shows them at once. */
    @PutMapping("/texts")
    public SiteSettingsService.AdminView texts(@RequestBody SiteTexts typed) {
        return siteSettings.changeTexts(typed);
    }

    /** The "Pick your skills" chips of the Jobs page and the target role ideas of the Profile page. */
    @PutMapping("/suggestions")
    public SiteSettingsService.AdminView suggestions(@RequestBody SuggestionsChange typed) {
        return siteSettings.changeSuggestions(typed.skills(), typed.roles());
    }

    /** The cities of the Jobs page's Location filter; the filter uses them at once. */
    @PutMapping("/cities")
    public SiteSettingsService.AdminView cities(@RequestBody CitiesChange typed) {
        return siteSettings.changeCities(typed.cities());
    }
}
