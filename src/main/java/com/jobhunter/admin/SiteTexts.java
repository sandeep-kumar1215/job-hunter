package com.jobhunter.admin;

/**
 * The site's own words, as the admin types them in Admin → Settings → Site texts (SiteSettingsService):
 * @param appName  the name in the header of every page, the tab titles, the footer and the sign-in pages
 * @param tagline  the small line under the name
 * @param headline the big title of the landing page "/"
 * @param subline  the sentence under the headline
 * Every page gets them as "site" (web/pages/PageModel); the sign-in pages, plain files, from GET /api/site/settings.
 */
public record SiteTexts(String appName, String tagline, String headline, String subline) {

    public static final String DEFAULT_APP_NAME = "Job Hunter";
    public static final String DEFAULT_TAGLINE = "jobs from the source · no AI";
    public static final String DEFAULT_HEADLINE = "Find jobs straight from the source";
    /** What follows the app name in the default sub-line, so a new name shows there too. */
    private static final String DEFAULT_SUBLINE_REST = " collects openings from company careers pages, job boards and "
            + "job-alert e-mails, scores every job for your skills and keeps your applications, contacts and follow-ups "
            + "in one place.";

    public static final int MAX_APP_NAME = 40;
    public static final int MAX_TAGLINE = 80;
    public static final int MAX_HEADLINE = 100;
    public static final int MAX_SUBLINE = 300;

    /** The texts before the admin changes any. */
    public static final SiteTexts DEFAULTS = withDefaults(null, null, null, null);

    /** The default sub-line of the landing page for this app name: "Job Hunter collects openings from ...". */
    public static String defaultSubline(String appName) {
        return appName + DEFAULT_SUBLINE_REST;
    }

    /** The texts with every empty one (null) replaced by its default; the default sub-line uses the app name. */
    static SiteTexts withDefaults(String appName, String tagline, String headline, String subline) {
        String name = appName == null ? DEFAULT_APP_NAME : appName;
        return new SiteTexts(name, tagline == null ? DEFAULT_TAGLINE : tagline,
                headline == null ? DEFAULT_HEADLINE : headline, subline == null ? defaultSubline(name) : subline);
    }
}
