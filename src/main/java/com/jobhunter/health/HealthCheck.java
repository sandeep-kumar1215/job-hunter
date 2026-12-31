package com.jobhunter.health;

import java.util.Map;

/**
 * One line of the self-test, as the admin's Health card shows it: what was checked, the verdict, a sentence in plain
 * words and the numbers behind it (e.g. "java" = 120 open jobs).
 *
 * @param key     a short fixed name, e.g. "searches" (for the tests and the log)
 * @param title   what was checked, e.g. "Sample searches find open jobs"
 * @param status  PASS, WARN or FAIL
 * @param message what was found and, when it is not PASS, what to look at
 * @param numbers the numbers behind the verdict, in the order they are shown
 */
public record HealthCheck(String key, String title, HealthStatus status, String message, Map<String, Long> numbers) {}
