package com.jobhunter.web;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.jobhunter.admin.RegionSettingsService;

/**
 * The choices of the Jobs page's place switch for every signed-in user (GET /api/site/regions): India first, then
 * Remote, the admin's regions abroad (Admin → Settings → Regions) in his order, and All, each as {key, label}. The
 * page sends a key back as GET /api/jobs?where=key. Nothing else: no place names, no setting, no secret.
 */
@RestController
public class RegionsController {

    private final RegionSettingsService regions;

    public RegionsController(RegionSettingsService regions) {
        this.regions = regions;
    }

    @GetMapping("/api/site/regions")
    public List<RegionSettingsService.SwitchOption> regions() {
        return regions.switchOptions();
    }
}
