package com.jobhunter;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

import com.jobhunter.config.PrivateFolderCheck;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class JobHunterApplication {

    public static void main(String[] args) {
        SpringApplication app = new SpringApplication(JobHunterApplication.class);
        // Your private folder and the secret key in it: only this real start prepares them, never a test
        app.addListeners(new PrivateFolderCheck());
        app.run(args);
    }
}
