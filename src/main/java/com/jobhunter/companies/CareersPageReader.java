package com.jobhunter.companies;

import java.io.IOException;

import com.jobhunter.util.Http;

/**
 * Reads one careers page for the company discovery. The app reads it through util/Http (LiveCareersPageReader: public
 * addresses only, every redirect checked, size and time limits); tests hand in their own pages, so no test ever goes
 * online.
 */
@FunctionalInterface
public interface CareersPageReader {

    /** The page and the address it finally landed on; HTTP 4xx / 5xx come as Http.HttpStatusException. */
    Http.Page read(String url) throws IOException, InterruptedException;
}
