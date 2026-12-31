package com.jobhunter.security;

/**
 * Published once, right after the first start's setup saved the admin account (inside the same transaction).
 * Listeners in other packages move the old single-user data (job statuses, skills, contacts, ...) to this admin.
 */
public record FirstAdminCreatedEvent(Long adminId) {}
