package com.jobhunter.security;

/**
 * What every signed-in principal offers, whichever way the user logged in (password or Google): our own user id.
 * CurrentUser reads it, so the rest of the app never cares how somebody signed in.
 */
public interface AppUserPrincipal {

    Long appUserId();

    /**
     * The account's password version when this login began (AppUser.passwordVersion). When the account's number is
     * higher, the password changed after this login, and AccountCheckFilter ends it.
     */
    int passwordVersion();
}
