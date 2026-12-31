package com.jobhunter.source.api;

import com.jobhunter.util.Http;

import tools.jackson.databind.JsonNode;

/**
 * How the job board readers of this package fetch one JSON answer: in the app Http.getJson (public addresses only,
 * timeouts, a size cap); in the tests a fake that hands out saved answers and notes every address asked, so no test
 * ever calls a job site and the tests can check how many requests a reader sends.
 */
@FunctionalInterface
public interface BoardHttp {

    /** The real internet, through util.Http. */
    BoardHttp INTERNET = Http::getJson;

    JsonNode getJson(String url) throws Exception;
}
