package com.hirokombe.ghostbus.engine;

import java.time.Duration;

public record TripStatusLimits(Duration gracePeriod,
                               Duration quietTime,
                               int nearEndStops) {
}
