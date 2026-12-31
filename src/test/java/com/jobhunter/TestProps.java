package com.jobhunter;

import java.io.IOException;
import java.util.List;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import com.jobhunter.config.AppProperties;

/** Loads the real jobhunter settings from application.yml (same binding rules as the app). */
public final class TestProps {

    private TestProps() {}

    public static AppProperties load() {
        try {
            List<PropertySource<?>> sources = new YamlPropertySourceLoader().load("app", new ClassPathResource("application.yml"));
            return new Binder(ConfigurationPropertySources.from(sources)).bind("jobhunter", AppProperties.class).get();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
