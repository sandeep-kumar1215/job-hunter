package com.jobhunter.model;

/**
 * Where the search for a company's job system stands (companies/CompanyDiscovery). A company without a status has
 * not been checked yet.
 * <ul>
 * <li>WAITING: looked at, but nothing could be decided this time (its robots.txt could not be read, or the site asked
 * us to slow down): it is checked again at the next run, after the companies that were never checked.</li>
 * <li>DETECTED: a job system the app reads was found; the refresh reads the company's jobs from then on.</li>
 * <li>LINK_ONLY: no job system the app can read (none found, robots.txt disallows the page, a bot check, or a system
 * without a public feed): the careers page stays a link, and the company is checked again after 30 days.</li>
 * <li>FAILED: the careers page could not be read (an error, the page is gone): checked again after 30 days.</li>
 * </ul>
 */
public enum DiscoveryStatus {
    WAITING, DETECTED, LINK_ONLY, FAILED
}
