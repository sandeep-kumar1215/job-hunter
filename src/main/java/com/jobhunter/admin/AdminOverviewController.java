package com.jobhunter.admin;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The admin's Overview cards. Under /api/admin/**, so SecurityConfig lets only ADMIN users in. */
@RestController
@RequestMapping("/api/admin/overview")
public class AdminOverviewController {

    private final AdminOverviewService overview;

    public AdminOverviewController(AdminOverviewService overview) {
        this.overview = overview;
    }

    @GetMapping
    public AdminOverviewService.Overview get() {
        return overview.overview();
    }
}
