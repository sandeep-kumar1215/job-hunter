package com.jobhunter.security;

/**
 * Where an account is in its life.
 * PENDING: somebody asked for an account (sign-up in approval mode); it cannot sign in until the admin approves it.
 * ACTIVE: can sign in.
 * DISABLED: the admin locked it, or turned the request down. Accounts are never deleted (see AppUser).
 */
public enum AccountStatus {
    PENDING, ACTIVE, DISABLED
}
