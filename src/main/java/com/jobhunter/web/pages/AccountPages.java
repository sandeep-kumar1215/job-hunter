package com.jobhunter.web.pages;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The signed-in user's own account pages, for both roles. /account shows "My account" (name, e-mail, password),
 * which static/account.js builds into the page. Like every page controller it only names the template.
 */
@Controller
public class AccountPages {

    @GetMapping("/account")
    public String account() {
        return "account/account";
    }

    /** Account & security: 2-step verification, devices and recent sign-ins (security/twostep, security/sessions). */
    @GetMapping("/account/security")
    public String security() {
        return "account/security";
    }
}
