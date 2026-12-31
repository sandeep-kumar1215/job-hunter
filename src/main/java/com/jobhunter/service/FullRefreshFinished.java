package com.jobhunter.service;

import java.time.Instant;

/**
 * Sent by RefreshService when a refresh of every source has ended (the schedule's or "Refresh all"). Other parts of
 * the app react to it without RefreshService knowing them: the self-test (health.SelfTestService) checks right away
 * that the new data still gives job seekers jobs.
 *
 * @param finishedAt when the refresh ended
 */
public record FullRefreshFinished(Instant finishedAt) {}
