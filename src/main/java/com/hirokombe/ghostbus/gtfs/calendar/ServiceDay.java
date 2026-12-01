package com.hirokombe.ghostbus.gtfs.calendar;

import java.time.*;

public record ServiceDay(LocalDate date, ZoneId zoneId) {

    public Instant start() {
        return date.atTime(LocalTime.NOON)
                .atZone(zoneId)
                .toInstant()
                .minus(Duration.ofHours(12));
    }

    public Instant at(int secondsSinceStart) {
        if (secondsSinceStart < 0) {
            throw new IllegalArgumentException("GTFS time can't be negative: " + secondsSinceStart);
        }
        return start().plusSeconds(secondsSinceStart);
    }
}
