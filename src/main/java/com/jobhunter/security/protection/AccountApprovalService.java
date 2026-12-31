package com.jobhunter.security.protection;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.security.AccountStatus;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.AppUserService;

/**
 * The admin's decisions about accounts (Admin → Users): approve or turn down sign-up requests, lock an account
 * (disable it) and unlock it again (enable it and end a sign-in pause).
 * Locking goes through AppUserService.updateUser, so its rules hold here too: an admin cannot lock himself, and
 * one enabled admin always remains. A locked or turned-down account is signed out at once (AccountCheckFilter).
 */
@Service
public class AccountApprovalService {

    static final String NOT_PENDING = "This account is not waiting for approval";
    static final String APPROVE_INSTEAD = "This account waits for approval: approve it instead";

    private final AppUserRepository repo;
    private final AppUserService users;
    private final LoginThrottle throttle;

    public AccountApprovalService(AppUserRepository repo, AppUserService users, LoginThrottle throttle) {
        this.repo = repo;
        this.users = users;
        this.throttle = throttle;
    }

    /** The sign-up requests, the oldest first: the person who waits longest comes first. */
    public List<AppUser> pending() {
        return repo.findAllByStatusOrderByIdAsc(AccountStatus.PENDING);
    }

    /** Accounts paused right now after too many wrong passwords. */
    public List<AppUser> paused(Instant now) {
        List<AppUser> paused = new ArrayList<>();
        for (AppUser user : users.listUsers()) {
            if (throttle.pausedUntil(user.getId(), now).isPresent()) paused.add(user);
        }
        return paused;
    }

    @Transactional
    public AppUser approve(Long userId) {
        AppUser user = pendingAccount(userId);
        user.setStatus(AccountStatus.ACTIVE);
        return user;
    }

    /** Turned down: the account stays (accounts are never deleted) as DISABLED, so it cannot sign in. */
    @Transactional
    public AppUser reject(Long userId) {
        AppUser user = pendingAccount(userId);
        user.setStatus(AccountStatus.DISABLED);
        return user;
    }

    @Transactional
    public AppUser lock(Long actingAdminId, Long userId) {
        return users.updateUser(actingAdminId, userId, null, false);
    }

    /** Enables a locked account and ends its sign-in pause; a sign-up request is approved instead. */
    @Transactional
    public AppUser unlock(Long actingAdminId, Long userId) {
        AppUser user = existing(userId);
        if (user.getStatus() == AccountStatus.PENDING) throw new IllegalStateException(APPROVE_INSTEAD);
        throttle.unpause(userId);
        return users.updateUser(actingAdminId, userId, null, true);
    }

    private AppUser pendingAccount(Long userId) {
        AppUser user = existing(userId);
        if (user.getStatus() != AccountStatus.PENDING) throw new IllegalStateException(NOT_PENDING);
        return user;
    }

    private AppUser existing(Long userId) {
        return repo.findById(userId).orElseThrow(() -> new NoSuchElementException("No user with id " + userId));
    }
}
