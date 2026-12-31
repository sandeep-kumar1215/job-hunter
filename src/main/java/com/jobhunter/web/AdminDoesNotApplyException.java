package com.jobhunter.web;

/** The admin asked to change a personal job pipeline (see ApplicantOnly). The answer is HTTP 403 with MESSAGE. */
public class AdminDoesNotApplyException extends RuntimeException {

    public static final String MESSAGE =
            "The admin runs the platform and does not apply for jobs. To apply, use a visitor account.";

    public AdminDoesNotApplyException() {
        super(MESSAGE);
    }
}
