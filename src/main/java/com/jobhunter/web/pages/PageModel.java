package com.jobhunter.web.pages;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import com.jobhunter.admin.SiteContactService;
import com.jobhunter.admin.SiteContactView;
import com.jobhunter.admin.SiteSettingsService;
import com.jobhunter.admin.SiteTexts;
import com.jobhunter.security.AppUser;
import com.jobhunter.security.AppUserPrincipal;
import com.jobhunter.security.AppUserService;
import com.jobhunter.userdata.CityNames;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Adds who is signed in to every page of this package (PublicPages, SeekerPages, AdminPages, AccountPages), so the
 * shared layout (templates/layout.html) shows the right navigation and the account menu without waiting for an API
 * call: signedIn, isAdmin, userId, userName, userInitials, userLogin and userRoleLabel; the admin's contact
 * details for the footer (siteContact), the site's name and texts (site) and the Location filter's cities (jobCities).
 * Only the page controllers get it: the JSON API controllers live elsewhere and never pay for the extra lookup.
 * isAdmin follows the login's role, the one SecurityConfig's URL rules check, so the navigation never offers a page
 * the server would refuse.
 */
@ControllerAdvice(basePackageClasses = PageModel.class)
public class PageModel {

    private final AppUserService users;
    private final SiteContactService siteContact;
    private final SiteSettingsService siteSettings;

    public PageModel(AppUserService users, SiteContactService siteContact, SiteSettingsService siteSettings) {
        this.users = users;
        this.siteContact = siteContact;
        this.siteSettings = siteSettings;
    }

    /**
     * The site's own words (Admin → Settings → Site texts): the app name and tagline of the header, the tab titles
     * and the footer, the landing page's headline and sub-line. admin/SiteSettingsService keeps them for a minute and
     * never fails: without a database the defaults show.
     */
    @ModelAttribute("site")
    public SiteTexts site() {
        return siteSettings.textsOrDefaults();
    }

    /** The cities of the Jobs page's Location list (Admin → Settings → Cities), from memory (userdata/CityNames). */
    @ModelAttribute("jobCities")
    public List<String> jobCities() {
        return CityNames.cityNames();
    }

    /**
     * The admin's contact details for the footer of every page and for /contact: only the filled ones
     * (admin/SiteContactService keeps them for a minute, so pages do not pay a query each). The error pages get
     * them from ErrorPageModel.
     */
    @ModelAttribute("siteContact")
    public SiteContactView siteContact() {
        return siteContact.publicViewOrNone();
    }

    @ModelAttribute
    public void addSignedInUser(@AuthenticationPrincipal AppUserPrincipal principal, HttpServletRequest request,
                                Model model) {
        Optional<AppUser> account = principal == null ? Optional.empty() : users.findById(principal.appUserId());
        boolean isAdmin = account.isPresent() && request.isUserInRole("ADMIN");
        model.addAttribute("signedIn", account.isPresent());
        model.addAttribute("isAdmin", isAdmin);
        if (account.isEmpty()) return;
        AppUser user = account.get();
        String name = nameOf(user);
        model.addAttribute("userId", user.getId());
        model.addAttribute("userName", name);
        model.addAttribute("userInitials", initialsOf(name));
        model.addAttribute("userLogin", user.getEmail() == null ? user.getUsername() : user.getUsername() + " · " + user.getEmail());
        model.addAttribute("userRoleLabel", isAdmin ? "Admin" : "Job seeker");
    }

    private static String nameOf(AppUser user) {
        String name = user.getDisplayName();
        return name == null || name.isBlank() ? user.getUsername() : name.trim();
    }

    /** "Priya Sharma" -> "PS", "neha" -> "N": the round badge of the account menu. */
    static String initialsOf(String name) {
        String[] words = name.trim().split("\\s+");
        String first = words[0].isEmpty() ? "?" : words[0].substring(0, 1);
        String last = words.length > 1 ? words[words.length - 1].substring(0, 1) : "";
        return (first + last).toUpperCase(Locale.ROOT);
    }
}
