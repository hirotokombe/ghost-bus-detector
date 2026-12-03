package com.hirokombe.ghostbus;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@ConfigurationPropertiesScan
public class GhostBusDetectorApplication {

    public static void main(String[] args) {
        SpringApplication.run(GhostBusDetectorApplication.class, args);
    }

}