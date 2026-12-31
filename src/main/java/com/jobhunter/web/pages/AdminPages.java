package com.jobhunter.web.pages;

import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.server.ResponseStatusException;

import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserService;

/**
 * The admin's pages (/admin/** is ADMIN only, see SecurityConfig). Each method only names its template
 * (templates/admin/...); the page scripts read and change the data through the JSON APIs, as before.
 * "View as" (/admin/view-as/{userId}/jobs, ...) shows a job seeker's own page with that user's data, read only:
 * the same template as the job seeker's, with the viewed user's id for the page script (it adds ?userId= to its reads).
 */
@Controller
public class AdminPages {

    /** The job seeker's pages the admin may look at through "View as" (the template names in templates/seeker). */
    static final Set<String> VIEW_AS_PAGES = Set.of("jobs", "saved", "applications", "contacts", "profile", "companies");

    private final AppUserService users;

    public AdminPages(AppUserService users) {
        this.users = users;
    }

    @GetMapping("/admin")
    public String overview() {
        return "admin/overview";
    }

    @GetMapping("/admin/users")
    public String users() {
        return "admin/users";
    }

    /** Every job collected, without the personal actions (the admin does not apply). */
    @GetMapping("/admin/jobs")
    public String jobs() {
        return "admin/jobs";
    }

    /** Mailboxes, the Telegram bot and RSS channels, all sources and their health, Paste. */
    @GetMapping("/admin/sources")
    public String sources() {
        return "admin/sources";
    }

    @GetMapping("/admin/companies")
    public String companies() {
        return "admin/companies";
    }

    /** The company lists job seekers see on their Companies page: make, order, show or hide, fill and edit them. */
    @GetMapping("/admin/company-lists")
    public String companyLists() {
        return "admin/company-lists";
    }

    @GetMapping("/admin/hr-approvals")
    public String hrApprovals() {
        return "admin/hr-approvals";
    }

    /** The search backlog and the admin's search words. */
    @GetMapping("/admin/search")
    public String search() {
        return "admin/search";
    }

    @GetMapping("/admin/settings")
    public String settings() {
        return "admin/settings";
    }

    /** The security log (security/sessions/SecurityEvents). */
    @GetMapping("/admin/security")
    public String security() {
        return "admin/security";
    }

    /** "View as": a job seeker's page with that user's data, read only. Only the pages of VIEW_AS_PAGES exist. */
    @GetMapping("/admin/view-as/{userId}/{page}")
    public String viewAs(@PathVariable long userId, @PathVariable String page, Model model) {
        if (!VIEW_AS_PAGES.contains(page)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such page");
        AppUser user = users.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No such user"));
        model.addAttribute("viewAsId", user.getId());
        model.addAttribute("viewAsName", user.getDisplayName() == null ? user.getUsername() : user.getDisplayName());
        return "seeker/" + page;
    }
}
