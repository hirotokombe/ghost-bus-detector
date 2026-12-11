package com.hirokombe.ghostbus.tracking;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Objects;

// When a bus named for a never-seen trip counts as having run it, read from ghostbus.runner.arrival.*
@ConfigurationProperties(prefix = "ghostbus.runner.arrival")
public record ArrivalLimits(Duration afterEnd,    // how long after the scheduled end the bus may still arrive
                            double radiusKm,      // how close to the trip's last stop counts as arrived
                            double minKmAway) {   // how far away the bus must have been before arriving

    public ArrivalLimits {
        Objects.requireNonNull(afterEnd, "afterEnd");
    }
}