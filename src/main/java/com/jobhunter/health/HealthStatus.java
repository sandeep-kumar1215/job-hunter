package com.jobhunter.health;

/**
 * The verdict of one self-test check, and of the whole self-test (the worst of its checks): PASS (green), WARN
 * (amber: look at it soon) or FAIL (red: job seekers are missing jobs now). Declared from good to bad, so the worse
 * of two is the one declared later.
 */
public enum HealthStatus {
    PASS, WARN, FAIL;

    /** The worse of this and the other one: PASS and WARN give WARN, anything and FAIL gives FAIL. */
    public HealthStatus worst(HealthStatus other) {
        return other.ordinal() > ordinal() ? other : this;
    }
}
