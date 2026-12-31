package com.jobhunter.security.sessions;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.web.session.HttpSessionEventPublisher;

/**
 * Tells Spring Security when a login session ends (sign out, timeout) or gets a new id, so SignedInDevices
 * forgets ended sessions. Spring Boot registers this listener with the web server.
 */
@Configuration
public class SessionsConfig {

    @Bean
    public HttpSessionEventPublisher httpSessionEventPublisher() {
        return new HttpSessionEventPublisher();
    }
}
