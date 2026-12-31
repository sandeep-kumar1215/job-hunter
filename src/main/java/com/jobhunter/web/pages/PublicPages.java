package com.jobhunter.web.pages;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

import com.jobhunter.security.AppUserPrincipal;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The pages everybody may open, signed in or not: the landing page, Privacy, Terms, Help and Contact.
 * A signed-in user who opens "/" goes straight to his own start page: the admin to /admin, a job seeker to /home.
 * Like every page controller it only picks a template (templates/public/...); PageModel adds who is signed in.
 */
@Controller
public class PublicPages {

    @GetMapping("/")
    public String landing(@AuthenticationPrincipal AppUserPrincipal signedIn, HttpServletRequest request) {
        if (signedIn == null) return "public/landing";
        return request.isUserInRole("ADMIN") ? "redirect:/admin" : "redirect:/home";
    }

    @GetMapping("/privacy")
    public String privacy() {
        return "public/privacy";
    }

    @GetMapping("/terms")
    public String terms() {
        return "public/terms";
    }

    @GetMapping("/help")
    public String help() {
        return "public/help";
    }

    /** The admin's contact details, larger than in the footer (PageModel adds them as siteContact). */
    @GetMapping("/contact")
    public String contact() {
        return "public/contact";
    }
}
