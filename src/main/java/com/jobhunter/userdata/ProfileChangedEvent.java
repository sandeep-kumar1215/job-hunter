package com.jobhunter.userdata;

/**
 * Published when a user's skills or experience range changed (or the migration gave him the old ones).
 * After the change is committed, RescoreService builds his matcher rules again and re-scores his jobs in the background.
 */
public record ProfileChangedEvent(Long userId) {}
