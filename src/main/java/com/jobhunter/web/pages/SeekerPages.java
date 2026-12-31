package com.jobhunter.web.pages;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * The job seeker's pages. Only a VISITOR opens them: SecurityConfig sends the admin to /admin instead, because the
 * admin runs the platform and does not apply. Each method only names its template (templates/seeker/...); the page's
 * own script (static/js/pages/...) then reads the data from the JSON APIs, exactly as before.
 */
@Controller
public class SeekerPages {

    @GetMapping("/home")
    public String home() {
        return "seeker/home";
    }

    /** The job list. Its filters live in the address (/jobs?q=java&page=2), so Back, refresh and bookmarks work. */
    @GetMapping("/jobs")
    public String jobs() {
        return "seeker/jobs";
    }

    /** One job's own page; its script reads the job from GET /api/jobs/{id}. */
    @GetMapping("/jobs/{id}")
    public String job(@PathVariable long id, Model model) {
        model.addAttribute("jobId", id);
        return "seeker/job";
    }

    @GetMapping("/saved")
    public String saved() {
        return "seeker/saved";
    }

    @GetMapping("/applications")
    public String applications() {
        return "seeker/applications";
    }

    @GetMapping("/companies")
    public String companies() {
        return "seeker/companies";
    }

    @GetMapping("/hr-directory")
    public String hrDirectory() {
        return "seeker/hr-directory";
    }

    @GetMapping("/contacts")
    public String contacts() {
        return "seeker/contacts";
    }

    @GetMapping("/profile")
    public String profile() {
        return "seeker/profile";
    }
}
