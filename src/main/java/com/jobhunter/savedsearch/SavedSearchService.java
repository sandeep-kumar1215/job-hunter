package com.jobhunter.savedsearch;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.jobhunter.repo.JobRepository;
import com.jobhunter.service.ProfileService;
import com.jobhunter.util.Text;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * A job seeker's saved searches: save the Jobs page's filters under a name, rename, delete, and see how many open
 * jobs arrived for each since he last looked ("N new" on Home and in the menu), so a student never misses a new
 * opening. The count runs the Jobs page's own query (repo.JobPageQuery.countNewForUser): one count per saved search,
 * at most MAX_PER_USER of them. Every method takes the owner's id and only ever touches his rows.
 * The "notify" flag is only stored: e-mail / Telegram delivery comes later.
 */
@Service
public class SavedSearchService {

    public static final int MAX_PER_USER = 20;
    /** The "N new" stops counting here ("999+"): a bigger number tells the user nothing more. */
    public static final int MAX_NEW_COUNT = 999;

    /**
     * What POST /api/saved-searches sends: the Jobs page's address values, an optional name and the "notify" flag (in
     * Java wantsMessages: every object has a notify() method already).
     */
    public record SaveRequest(String name, String q, String where, String exp, String type, String loc,
                              List<String> company, @JsonProperty("notify") Boolean wantsMessages) {}

    /** What PATCH sends; null = leave as it is. */
    public record ChangeRequest(String name, @JsonProperty("notify") Boolean wantsMessages) {}

    /** One saved search as the pages show it; jobsLink opens it on the Jobs page, newest first. */
    public record SavedSearchView(Long id, String name, String q, String where, String exp, String type, String loc,
                                  List<String> company, String summary, String jobsLink,
                                  @JsonProperty("notify") boolean wantsMessages,
                                  Instant createdAt, Instant lastSeenAt, long newCount) {}

    /** GET /api/saved-searches: the user's saved searches, the new jobs of all of them together and the limit. */
    public record SavedSearchList(List<SavedSearchView> items, long totalNew, int limit) {}

    private final SavedSearchRepository savedSearches;
    private final JobRepository jobs;
    private final ProfileService profile;

    public SavedSearchService(SavedSearchRepository savedSearches, JobRepository jobs, ProfileService profile) {
        this.savedSearches = savedSearches;
        this.jobs = jobs;
        this.profile = profile;
    }

    /** The user's saved searches, oldest first, each with its new jobs. */
    @Transactional(readOnly = true)
    public SavedSearchList list(Long userId) {
        boolean skillMode = profile.skillMode(userId);
        List<SavedSearchView> views = new ArrayList<>();
        long totalNew = 0;
        for (SavedSearch saved : savedSearches.findByUserIdOrderByCreatedAtAscIdAsc(userId)) {
            SavedSearchView view = view(saved, newCount(saved, skillMode));
            totalNew += view.newCount();
            views.add(view);
        }
        return new SavedSearchList(views, totalNew, MAX_PER_USER);
    }

    /**
     * Saves the filters under the given name (or one made from them). IllegalArgumentException for a bad value (the
     * Jobs page's messages) or when the user has MAX_PER_USER already; SavedSearchExistsException when he saved the very
     * same filters before.
     */
    @Transactional
    public SavedSearchView save(Long userId, SaveRequest request) {
        SavedSearchFilters filters = SavedSearchFilters.of(request.q(), request.where(), request.exp(), request.type(),
                request.loc(), request.company());
        String name = Text.blank(request.name()) ? filters.defaultName() : cleanName(request.name());
        List<SavedSearch> existing = savedSearches.findByUserIdOrderByCreatedAtAscIdAsc(userId);
        if (existing.size() >= MAX_PER_USER) {
            throw new IllegalArgumentException("You can keep at most " + MAX_PER_USER
                    + " saved searches: delete one on the Home page first");
        }
        refuseSameFilters(existing, filters);
        SavedSearch saved = new SavedSearch();
        saved.setUserId(userId);
        saved.setName(name);
        copyFilters(filters, saved);
        saved.setCreatedAt(now());
        saved.setNotify(Boolean.TRUE.equals(request.wantsMessages()));
        return view(savedSearches.save(saved), 0);
    }

    /** Renames it and / or sets its notify flag; empty when the user has no saved search with this id. */
    @Transactional
    public Optional<SavedSearchView> change(Long userId, Long id, ChangeRequest request) {
        Optional<SavedSearch> found = savedSearches.findByIdAndUserId(id, userId);
        if (found.isEmpty()) return Optional.empty();
        SavedSearch saved = found.get();
        if (request.name() != null) saved.setName(cleanName(request.name()));
        if (request.wantsMessages() != null) saved.setNotify(request.wantsMessages());
        return Optional.of(view(saved, newCount(saved, profile.skillMode(userId))));
    }

    /** The user looked at its jobs: from now on only later jobs count as new. Empty for an id he has none of. */
    @Transactional
    public Optional<SavedSearchView> markSeen(Long userId, Long id) {
        Optional<SavedSearch> found = savedSearches.findByIdAndUserId(id, userId);
        if (found.isEmpty()) return Optional.empty();
        found.get().setLastSeenAt(now());
        return Optional.of(view(found.get(), 0));
    }

    /** False when the user has no saved search with this id. */
    @Transactional
    public boolean delete(Long userId, Long id) {
        Optional<SavedSearch> found = savedSearches.findByIdAndUserId(id, userId);
        found.ifPresent(savedSearches::delete);
        return found.isPresent();
    }

    /** The open jobs of its Jobs page first seen after the last look (or the saving), up to MAX_NEW_COUNT. */
    long newCount(SavedSearch saved, boolean skillMode) {
        SavedSearchFilters filters = SavedSearchFilters.of(saved);
        long count = jobs.countNewForUser(saved.getUserId(), filters.jobFilter(skillMode), saved.newSince());
        return Math.min(MAX_NEW_COUNT, count);
    }

    private static void refuseSameFilters(List<SavedSearch> existing, SavedSearchFilters filters) {
        for (SavedSearch other : existing) {
            if (SavedSearchFilters.of(other).sameAs(filters)) {
                throw new SavedSearchExistsException(other.getName());
            }
        }
    }

    private static void copyFilters(SavedSearchFilters filters, SavedSearch saved) {
        saved.setQ(filters.q());
        saved.setPlace(filters.where());
        saved.setExp(filters.exp());
        saved.setJobType(filters.type());
        saved.setLocation(filters.loc());
        saved.setCompanies(filters.companiesText());
    }

    /** The name trimmed; IllegalArgumentException when it is empty or too long. */
    private static String cleanName(String typed) {
        String name = typed == null ? "" : typed.strip().replaceAll("\\p{Cntrl}", " ");
        if (name.isBlank()) throw new IllegalArgumentException("Give the saved search a name");
        if (name.length() > SavedSearch.MAX_NAME) {
            throw new IllegalArgumentException("The name must be at most " + SavedSearch.MAX_NAME + " characters");
        }
        return name;
    }

    /**
     * Now, to the microsecond: PostgreSQL keeps no finer time, so the time read back is the time compared with
     * Job.firstSeen.
     */
    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private static SavedSearchView view(SavedSearch saved, long newCount) {
        SavedSearchFilters filters = SavedSearchFilters.of(saved);
        return new SavedSearchView(saved.getId(), saved.getName(), filters.q(), filters.where(), filters.exp(),
                filters.type(), filters.loc(), filters.companies(), filters.summary(), filters.jobsLink(),
                saved.isNotify(), saved.getCreatedAt(), saved.getLastSeenAt(), newCount);
    }
}
