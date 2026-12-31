package com.jobhunter.web;

import com.jobhunter.security.CurrentUser;

/**
 * The admin runs the platform and does not apply for jobs (the owner's decision): he collects, checks and maintains
 * the jobs, and to apply he uses a visitor account. So every request that changes a personal job pipeline (save,
 * hide, application stage, notes, application steps) asks applicantId() for the user's id: the rule lives in this
 * one place. Reading stays open, so the admin's read-only "View as" keeps working. ApplicantOnlyErrors turns the
 * refusal into HTTP 403 with AdminDoesNotApplyException.MESSAGE.
 */
public final class ApplicantOnly {

    private ApplicantOnly() {
        // only the static method below
    }

    /** The logged-in user's id, for a change to his own job pipeline; refused for the admin. */
    public static Long applicantId(CurrentUser currentUser) {
        if (currentUser.isAdmin()) throw new AdminDoesNotApplyException();
        return currentUser.id();
    }
}
