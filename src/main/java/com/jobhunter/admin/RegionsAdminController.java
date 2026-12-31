package com.jobhunter.admin;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin → Settings → Regions (RegionSettingsService). Under /api/admin/**, so SecurityConfig lets only ADMIN users in,
 * and a save needs the CSRF token like every change. A refused value gives 400 {"error": "..."} (AdminErrorHandler),
 * naming the line.
 */
@RestController
@RequestMapping("/api/admin/regions")
public class RegionsAdminController {

    /** The box of "Regions", one region per line: "Japan = Tokyo, Osaka, Yokohama"; empty = the default list. */
    public record RegionsChange(String regions) {}

    /** The box of "Keep every job in": region names separated by commas ("Middle East, Japan"); empty = none. */
    public record KeepEveryJobChange(String regions) {}

    private final RegionSettingsService regions;

    public RegionsAdminController(RegionSettingsService regions) {
        this.regions = regions;
    }

    @GetMapping
    public RegionSettingsService.AdminView get() {
        return regions.adminView();
    }

    @PutMapping
    public RegionSettingsService.AdminView change(@RequestBody RegionsChange typed) {
        return regions.changeRegions(typed.regions());
    }

    @PutMapping("/keep-every-job")
    public RegionSettingsService.AdminView changeKeepEveryJob(@RequestBody KeepEveryJobChange typed) {
        return regions.changeKeepEveryJob(typed.regions());
    }
}
