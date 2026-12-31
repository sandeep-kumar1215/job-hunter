package com.jobhunter.source;

import java.util.List;

/** A place jobs come from. Every implementation is a Spring bean and is picked up automatically. */
public interface JobSource {

    /** Short unique name shown in the dashboard, e.g. "remotive". */
    String name();

    /** One line for the dashboard explaining what this source reads. */
    String description();

    /** False when a needed key, password or channel list is missing; the source is then skipped. */
    default boolean configured() {
        return true;
    }

    /** What to set up when {@link #configured()} is false. */
    default String setupHint() {
        return "";
    }

    /**
     * A short warning for Admin → Sources when this source's terms need the admin's attention, e.g. something to do
     * before a public launch; "" when there is none.
     */
    default String termsNote() {
        return "";
    }

    /** Fetches the current jobs. May throw; the refresh records the error and moves on. */
    List<RawJob> fetch() throws Exception;

    /** True for sources that can search by keyword (used by "Explore" on a skill). */
    default boolean searchable() {
        return false;
    }

    /** Keyword search with the given terms; only called when {@link #searchable()} is true. */
    default List<RawJob> search(List<String> terms) throws Exception {
        return List.of();
    }
}
