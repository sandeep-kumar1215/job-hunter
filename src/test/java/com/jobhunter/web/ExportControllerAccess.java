package com.jobhunter.web;

/** Lets tests in other packages reach the package-private CSV escaping. */
public final class ExportControllerAccess {

    private ExportControllerAccess() {}

    public static String cell(String v) {
        return ExportController.cell(v);
    }
}
