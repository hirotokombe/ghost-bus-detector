package com.hirokombe.ghostbus.engine;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Objects;

// Thresholds for the trip status rules, read from ghostbus.engine.* in application.yaml.
@ConfigurationProperties(prefix = "ghostbus.engine")
public record TripStatusLimits(Duration gracePeriod,
                               Duration quietTime,
                               int nearEndStops) {

    public TripStatusLimits {
        Objects.requireNonNull(gracePeriod, "gracePeriod");
        Objects.requireNonNull(quietTime, "quietTime");
    }
}