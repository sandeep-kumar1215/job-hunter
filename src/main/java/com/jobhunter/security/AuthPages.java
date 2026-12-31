package com.jobhunter.security;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Short addresses for the account pages: /login shows static/login.html, and the same for /register, /setup,
 * /pending ("waiting for approval"), /invite (an invite link), /signup-closed and /change-password (the last one
 * only for a logged-in user, see SecurityConfig).
 */
@Configuration
public class AuthPages implements WebMvcConfigurer {

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController("/login").setViewName("forward:/login.html");
        registry.addViewController("/register").setViewName("forward:/register.html");
        registry.addViewController("/setup").setViewName("forward:/setup.html");
        registry.addViewController("/pending").setViewName("forward:/pending.html");
        registry.addViewController("/invite").setViewName("forward:/invite.html");
        registry.addViewController("/signup-closed").setViewName("forward:/signup-closed.html");
        registry.addViewController(PasswordChangeFilter.CHANGE_PASSWORD_PAGE).setViewName("forward:/change-password.html");
    }
}
