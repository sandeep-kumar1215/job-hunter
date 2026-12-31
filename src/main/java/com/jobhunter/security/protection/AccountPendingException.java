package com.jobhunter.security.protection;

import org.springframework.security.authentication.AccountStatusException;

/**
 * The right password, but the account still waits for the admin's approval (AccountStatus.PENDING).
 * Thrown by the password login's checks after the password (SecurityConfig.passwordLogins); LoginFailureHandler
 * then opens the "waiting for approval" page instead of the login page.
 */
public class AccountPendingException extends AccountStatusException {

    public AccountPendingException() {
        super("This account waits for the admin's approval");
    }
}
