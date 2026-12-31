package com.jobhunter.research;

import java.util.List;

/**
 * Where the rows of a company list come from. Before the lists were managed in the app there were exactly two lists,
 * the two list sheets of the admin's research workbook (data/research/company-lists.xlsx): SALESFORCE and SDE.
 * They are still the sheets the workbook import fills (CompanyList.workbookSheet). The lists the admin makes himself
 * on Admin → Company lists are OTHER. Each ResearchRow keeps the value of its list in the old list_type column, which
 * the job cards' pay estimates read (ResearchService.forJob); which list a row belongs to is its listId.
 */
public enum ResearchList {
    SALESFORCE("Salesforce"), SDE("SDE"), OTHER("Other");

    /** The two list sheets of the research workbook, in the order of the tabs before lists were managed in the app. */
    public static final List<ResearchList> WORKBOOK_SHEETS = List.of(SALESFORCE, SDE);

    private final String label;

    ResearchList(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** The words that told a Salesforce job before lists had keywords; they become the first keywords of each list. */
    public String defaultKeywords() {
        return switch (this) {
            case SALESFORCE -> "salesforce, sfdc, apex, lwc, lightning";
            case SDE -> "software engineer, software developer, sde, backend, full stack, java";
            case OTHER -> "";
        };
    }

    /** The short description a default list starts with (the admin can change it). */
    public String defaultDescription() {
        return switch (this) {
            case SALESFORCE -> "Companies with Salesforce teams in India: pay estimates, the skills they ask for and their open jobs.";
            case SDE -> "Software companies hiring software engineers in India: pay at 2–3 years, tech stack, Java fit and their open jobs.";
            case OTHER -> "";
        };
    }

    /** "salesforce", "SDE", null (= SALESFORCE): one of the two workbook sheets. */
    public static ResearchList parse(String s) {
        if (s == null || s.isBlank()) return SALESFORCE;
        for (ResearchList l : WORKBOOK_SHEETS) {
            if (l.name().equalsIgnoreCase(s.trim())) return l;
        }
        throw new IllegalArgumentException("Unknown list \"" + s + "\" (use the list's number, SALESFORCE or SDE)");
    }

    /** True for "SALESFORCE" / "sde" (a workbook sheet's name), false for anything else (e.g. a list's number). */
    public static boolean isSheetName(String s) {
        if (s == null) return false;
        for (ResearchList l : WORKBOOK_SHEETS) {
            if (l.name().equalsIgnoreCase(s.trim())) return true;
        }
        return false;
    }
}
