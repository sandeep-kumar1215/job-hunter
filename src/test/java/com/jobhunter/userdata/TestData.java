package com.jobhunter.userdata;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.jobhunter.model.Job;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserDetails;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;

/** Accounts and jobs for the per-user data tests; every name is new, so tests sharing one database never collide. */
final class TestData {

    private static final AtomicInteger NEXT = new AtomicInteger();
    /** Hashed once (BCrypt is slow on purpose). A password login of an account without a password is refused. */
    private static final String PASSWORD_HASH = new BCryptPasswordEncoder().encode("correct-horse-7");

    private TestData() {}

    /** A new enabled account saved straight in the database (no setup page, no migration). */
    static AppUser account(AppUserRepository users, UserRole role, String name) {
        AppUser u = new AppUser();
        u.setUsername(name + "-" + NEXT.incrementAndGet() + "-" + System.nanoTime() % 100000);
        u.setDisplayName(name);
        u.setPasswordHash(PASSWORD_HASH);
        u.setRole(role);
        u.setCreatedAt(Instant.now());
        return users.save(u);
    }

    /** Sends a MockMvc request as this user, logged in. */
    static RequestPostProcessor as(AppUser u) {
        return user(new AppUserDetails(u));
    }

    /** A job of the shared catalogue (not saved). */
    static Job job(String company, String title, String location, String description) {
        Job j = new Job();
        int n = NEXT.incrementAndGet();
        j.setDedupeKey("test|" + company + "|" + title + "|" + n + "|" + System.nanoTime());
        j.setSource("greenhouse");
        j.setCompany(company);
        j.setTitle(title);
        j.setLocation(location);
        j.setDescription(description);
        j.setUrl("https://boards.example.com/" + company.toLowerCase().replace(' ', '-') + "/jobs/" + n);
        j.setFirstSeen(Instant.now());
        j.setLastSeen(Instant.now());
        return j;
    }
}
