package com.jobhunter.db;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.jobhunter.model.Job;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserRepository;
import com.jobhunter.security.UserRole;

/** Accounts and jobs for the database tests. Every name is new, so tests that share one database never collide. */
final class DbTestData {

    private static final AtomicInteger NEXT = new AtomicInteger();

    private DbTestData() {}

    /** A word no other test uses: put it in titles, then a search for it finds only this test's jobs. */
    static String uniqueWord(String prefix) {
        return prefix + NEXT.incrementAndGet() + "q" + System.nanoTime() % 1_000_000;
    }

    /** A new enabled account saved straight in the database (no setup page, no login). */
    static AppUser account(AppUserRepository users, UserRole role, String name) {
        AppUser u = new AppUser();
        u.setUsername(uniqueWord(name));
        u.setDisplayName(name);
        u.setRole(role);
        u.setCreatedAt(Instant.now());
        return users.save(u);
    }

    /** A job of the shared catalogue (not saved yet), first seen the given number of days ago. */
    static Job job(String title, String company, String source, int daysAgo) {
        Job j = new Job();
        String key = uniqueWord("job");
        j.setDedupeKey("db-test|" + key);
        j.setSource(source);
        j.setTitle(title);
        j.setCompany(company);
        j.setLocation("Pune, India");
        j.setDescription("Java, Spring Boot and SQL.");
        j.setUrl("https://boards.example.com/jobs/" + key);
        j.setFirstSeen(Instant.now().minus(daysAgo, ChronoUnit.DAYS));
        j.setLastSeen(Instant.now());
        return j;
    }
}
