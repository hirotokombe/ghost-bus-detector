package com.hirokombe.ghostbus;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
public class ClockConfig {

    // The real clock; tests replace it with a fixed one
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}