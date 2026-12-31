package com.jobhunter.health;

import java.time.Instant;
import java.util.List;

/**
 * One whole run of the self-test: when it ran, why (after a refresh, the daily run, or the admin's button), the
 * overall verdict (the worst check) and every check. Stored as JSON in HealthRun; GET /api/admin/health sends it.
 *
 * @param tookMs how long all the checks took together
 */
public record HealthReport(Instant ranAt, String trigger, HealthStatus overall, long tookMs, List<HealthCheck> checks) {}
