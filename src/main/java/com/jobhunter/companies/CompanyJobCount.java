package com.jobhunter.companies;

/** How many open jobs carry this company name: one line of OpenJobCountRepository's grouped count. */
public record CompanyJobCount(String company, Long jobs) {}
