package com.jobhunter.security.protection;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Counts attempts per key (an account, a network address) within a sliding time window, for example "wrong
 * passwords in the last 15 minutes". Used by LoginThrottle and SignUpGuard.
 * Kept in memory and small on purpose: only the times inside the window are kept, at most MAX_TIMES_PER_KEY per
 * key and MAX_KEYS keys, so a flood of attempts cannot fill the memory. The methods are synchronized: requests
 * arrive on many threads at once.
 */
public class AttemptCounter {

    /** More than any limit needs: the counts are only compared with small numbers such as 5 or 20. */
    static final int MAX_TIMES_PER_KEY = 100;
    static final int MAX_KEYS = 10_000;

    private final Duration window;
    private final Map<String, Deque<Instant>> attempts = new HashMap<>();

    public AttemptCounter(Duration window) {
        this.window = window;
    }

    public synchronized void record(String key, Instant now) {
        if (!attempts.containsKey(key) && attempts.size() >= MAX_KEYS) makeRoom(now);
        Deque<Instant> times = attempts.computeIfAbsent(key, newKey -> new ArrayDeque<>());
        dropOldTimes(times, now);
        times.addLast(now);
        if (times.size() > MAX_TIMES_PER_KEY) times.removeFirst();
    }

    /** How many attempts this key made within the window before now. */
    public synchronized int count(String key, Instant now) {
        Deque<Instant> times = attempts.get(key);
        if (times == null) return 0;
        dropOldTimes(times, now);
        if (times.isEmpty()) attempts.remove(key);
        return times.size();
    }

    public synchronized void forget(String key) {
        attempts.remove(key);
    }

    public synchronized void forgetAll() {
        attempts.clear();
    }

    private void dropOldTimes(Deque<Instant> times, Instant now) {
        Instant windowStart = now.minus(window);
        while (!times.isEmpty() && !times.peekFirst().isAfter(windowStart)) {
            times.removeFirst();
        }
    }

    /** All keys are in use: first drop the keys without a recent attempt, else the one that was quiet longest. */
    private void makeRoom(Instant now) {
        Iterator<Deque<Instant>> keys = attempts.values().iterator();
        while (keys.hasNext()) {
            Deque<Instant> times = keys.next();
            dropOldTimes(times, now);
            if (times.isEmpty()) keys.remove();
        }
        if (attempts.size() >= MAX_KEYS) attempts.remove(quietestKey());
    }

    private String quietestKey() {
        String quietest = null;
        Instant quietestLast = null;
        for (Map.Entry<String, Deque<Instant>> entry : attempts.entrySet()) {
            Instant last = entry.getValue().peekLast();
            if (quietestLast == null || last.isBefore(quietestLast)) {
                quietest = entry.getKey();
                quietestLast = last;
            }
        }
        return quietest;
    }
}
