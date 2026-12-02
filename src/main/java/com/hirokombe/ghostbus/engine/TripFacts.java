package com.hirokombe.ghostbus.engine;

import java.time.Instant;
import java.util.Objects;

public record TripFacts(TripStatus currentStatus,
                        Instant scheduledStart,
                        Instant scheduledEnd,
                        Integer lastStopSequence,
                        Instant lastSeenAt,
                        Integer lastSeenStopSequence,
                        boolean cancelled) {

    public TripFacts {
        Objects.requireNonNull(currentStatus, "currentStatus");
        Objects.requireNonNull(scheduledStart, "scheduledStart");
        Objects.requireNonNull(scheduledEnd, "scheduledEnd");
        if (scheduledEnd.isBefore(scheduledStart)) {
            throw new IllegalArgumentException("scheduledEnd is before scheduledStart");
        }
    }

    public boolean seen() {
        return lastSeenAt != null;
    }
}
