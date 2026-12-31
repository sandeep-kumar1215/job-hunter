package com.jobhunter.security.twostep;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** The short address of the 2-step page: /login/two-step shows static/two-step.html (like AuthPages). */
@Configuration
public class TwoStepPages implements WebMvcConfigurer {

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController(SignInSteps.TWO_STEP_PAGE).setViewName("forward:/two-step.html");
    }
}
