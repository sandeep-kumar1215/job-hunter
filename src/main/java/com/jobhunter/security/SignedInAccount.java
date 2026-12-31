package com.jobhunter.security;

import java.util.Optional;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The signed-in user's account, read from the database at most once per request. AccountCheckFilter and
 * PasswordChangeFilter both need it on every API call; sharing one lookup keeps a call at a single
 * "select ... from app_user" (userdata/JobsPageQueryTest counts the statements). The copy lives in a request
 * attribute, so it ends with the request: the next request reads the account fresh again.
 */
final class SignedInAccount {

    private static final String ATTRIBUTE = SignedInAccount.class.getName();

    private SignedInAccount() {}

    static Optional<AppUser> of(HttpServletRequest request, AppUserService users, Long userId) {
        if (request.getAttribute(ATTRIBUTE) instanceof AppUser cached && cached.getId().equals(userId)) {
            return Optional.of(cached);
        }
        Optional<AppUser> found = users.findById(userId);
        found.ifPresent(user -> request.setAttribute(ATTRIBUTE, user));
        return found;
    }
}
