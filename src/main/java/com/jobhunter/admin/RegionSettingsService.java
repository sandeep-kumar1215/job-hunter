package com.jobhunter.admin;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;

import com.jobhunter.service.JobKindBackfill;
import com.jobhunter.service.Regions;
import com.jobhunter.service.Regions.Region;
import com.jobhunter.service.SettingsStore;
import com.jobhunter.util.NameLines;

/**
 * Admin → Settings → Regions: the regions abroad that the Jobs page lists on their own, one per line with the place
 * names that put a job in it, e.g. "Japan = Tokyo, Osaka, Yokohama" (service.Regions has the rules and the defaults:
 * Europe, USA, Middle East and Japan). The order of the lines is the order of the Jobs page's switch, after India and
 * Remote. Saved as one AppSetting row ("site.regions"); an empty box, or the default list, saves nothing, so the
 * default applies (and a later default change reaches it too). A change applies at once; the regions of the stored
 * jobs are worked out again in the background (service.JobKindBackfill).
 */
@Service
public class RegionSettingsService {

    static final String REGIONS = "site.regions";
    /** The regions whose every job is kept, as keys separated by commas ("middle-east,japan"); "-" for none. */
    static final String KEEP_EVERY_JOB = "site.regions.keep-every-job";
    private static final String NONE = "-";

    /** One choice of the Jobs page's place switch: India, Remote, every region, All (GET /api/site/regions). */
    public record SwitchOption(String key, String label) {}

    /**
     * The admin's card (GET and PUT /api/admin/regions): the regions as in use (one per line), the default list (the
     * "Put back the default list" button), the regions as the Jobs page will show them, and the box's limits.
     */
    public record AdminView(String regions, String defaultRegions, List<Region> list, List<SwitchOption> switchOptions,
                            Map<String, Integer> limits, String keepEveryJob, String defaultKeepEveryJob) {}

    static final String REMOTE_KEY = "remote";
    static final String ALL_KEY = "all";

    private final SettingsStore settings;
    private final JobKindBackfill backfill;

    public RegionSettingsService(SettingsStore settings, JobKindBackfill backfill) {
        this.settings = settings;
        this.backfill = backfill;
    }

    /**
     * At start-up the classifiers get the admin's saved regions (until then they have the default list); before the
     * stored jobs are classified (JobKindBackfill runs last). A database that cannot be read never stops the start.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Order(1)
    public void useSavedRegions() {
        try {
            Regions.use(saved());
            Regions.useKeepEveryJob(savedKeepEveryJob());
        } catch (RuntimeException e) {
            Regions.use(null);
            Regions.useKeepEveryJob(null);
        }
    }

    /** The place switch of the Jobs page, in its order: India first, then Remote, the regions, and All. */
    public List<SwitchOption> switchOptions() {
        List<SwitchOption> options = new ArrayList<>();
        options.add(new SwitchOption(Regions.INDIA_KEY, Regions.INDIA_LABEL));
        options.add(new SwitchOption(REMOTE_KEY, "Remote"));
        for (Region region : Regions.list()) options.add(new SwitchOption(region.key(), region.label()));
        options.add(new SwitchOption(ALL_KEY, "All"));
        return options;
    }

    /** The admin's card: the regions as in use, the defaults and the limits. */
    public AdminView adminView() {
        Map<String, Integer> limits = Map.of("regions", Regions.MAX_REGIONS, "places", Regions.MAX_PLACES,
                "nameLength", Regions.MAX_NAME_LENGTH, "listLength", SiteSettingsService.MAX_LIST_LENGTH);
        return new AdminView(Regions.textOf(Regions.list()), Regions.DEFAULT_LINES, Regions.list(), switchOptions(), limits,
                labelsOf(Regions.keepEveryJobKeys()), labelsOf(Regions.DEFAULT_KEEP_EVERY_JOB));
    }

    /**
     * Saves the regions, one per line; an empty box goes back to the default list. Everything is checked first, and
     * a refusal names the line ("Regions · Line 2: ..."). The Jobs page uses the new regions at once.
     */
    public AdminView changeRegions(String typed) {
        List<Region> regions = checked(typed);
        String text = Regions.textOf(regions);
        settings.set(REGIONS, text.equals(Regions.DEFAULT_LINES) ? null : text);
        Regions.use(regions);
        backfill.regionsChanged();
        return adminView();
    }

    /**
     * Saves the regions whose every job is kept: their names (or keys) separated by commas, "Middle East, Japan"; an
     * empty box keeps none. A name that is not one of the regions is refused, naming it. Applies to the jobs read from
     * the next refresh on.
     */
    public AdminView changeKeepEveryJob(String typed) {
        Set<String> keys = new LinkedHashSet<>();
        for (String name : (typed == null ? "" : typed).split("[,\\n]")) {
            if (name.isBlank()) continue;
            Region region = regionNamed(name.trim()).orElseThrow(() -> new IllegalArgumentException(
                    "Keep every job · \"" + name.trim() + "\" is not one of the regions: " + labelsOf(Regions.keys())));
            keys.add(region.key());
        }
        boolean isDefault = keys.equals(Regions.DEFAULT_KEEP_EVERY_JOB);
        settings.set(KEEP_EVERY_JOB, isDefault ? null : keys.isEmpty() ? NONE : String.join(",", keys));
        Regions.useKeepEveryJob(keys);
        return adminView();
    }

    /** A region by its name ("Middle East") or key ("middle-east"), in any case. */
    private static Optional<Region> regionNamed(String name) {
        for (Region region : Regions.list()) {
            if (region.label().equalsIgnoreCase(name) || region.key().equals(Regions.keyOf(name))) return Optional.of(region);
        }
        return Optional.empty();
    }

    /** "Middle East, Japan" for the keys of regions that exist, in the order of the regions. */
    private static String labelsOf(java.util.Collection<String> keys) {
        List<String> labels = new ArrayList<>();
        for (Region region : Regions.list()) if (keys.contains(region.key())) labels.add(region.label());
        return String.join(", ", labels);
    }

    /** The saved choice: null for the default, an empty set for "none". */
    private Set<String> savedKeepEveryJob() {
        String stored = settings.get(KEEP_EVERY_JOB).orElse("");
        if (stored.isBlank()) return null;
        if (stored.equals(NONE)) return Set.of();
        return new LinkedHashSet<>(List.of(stored.split(",")));
    }

    /** The regions of the box, or the default ones for an empty box; IllegalArgumentException naming the line. */
    private static List<Region> checked(String typed) {
        if (NameLines.tidy(typed).isEmpty()) return Regions.defaults();
        List<Region> regions;
        try {
            regions = Regions.parse(typed);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Regions · " + e.getMessage(), e);
        }
        int length = Regions.textOf(regions).length();
        if (length > SiteSettingsService.MAX_LIST_LENGTH) {
            throw new IllegalArgumentException("Regions · the list is too long: at most " + SiteSettingsService.MAX_LIST_LENGTH
                    + " characters in all, now " + length + ". Remove some place names.");
        }
        return regions;
    }

    /** The saved regions; the default list when none are saved or a value edited by hand breaks a rule. */
    private List<Region> saved() {
        String stored = settings.get(REGIONS).orElse("");
        if (stored.isBlank()) return Regions.defaults();
        try {
            return Regions.parse(stored);
        } catch (IllegalArgumentException e) {
            return Regions.defaults();
        }
    }
}
