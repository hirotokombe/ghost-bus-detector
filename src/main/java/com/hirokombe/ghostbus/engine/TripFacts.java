package com.hirokombe.ghostbus.engine;

import java.time.Instant;
import java.util.Objects;

public record TripFacts(TripStatus currentStatus,
                        Instant scheduledStart,
                        Instant scheduledEnd,
                        Integer lastStopSequence,
                        Instant firstSeenAt,
                        Instant lastSeenAt,
                        Integer lastSeenStopSequence,
                        boolean cancelled,
                        Instant busNextSeenAt) {   // when the same bus was first seen on a later trip; null if not

    public TripFacts {
        Objects.requireNonNull(currentStatus, "currentStatus");
        Objects.requireNonNull(scheduledStart, "scheduledStart");
        Objects.requireNonNull(scheduledEnd, "scheduledEnd");
        if (scheduledEnd.isBefore(scheduledStart)) {
            throw new IllegalArgumentException("scheduledEnd is before scheduledStart");
        }
        if ((firstSeenAt == null) != (lastSeenAt == null)) {
            throw new IllegalArgumentException("firstSeenAt and lastSeenAt must both be set or both be null");
        }
    }

    // Same facts when the bus hasn't been seen on another trip
    public TripFacts(TripStatus currentStatus, Instant scheduledStart, Instant scheduledEnd,
                     Integer lastStopSequence, Instant firstSeenAt, Instant lastSeenAt,
                     Integer lastSeenStopSequence, boolean cancelled) {
        this(currentStatus, scheduledStart, scheduledEnd, lastStopSequence, firstSeenAt, lastSeenAt,
                lastSeenStopSequence, cancelled, null);
    }

    public boolean seen() {
        return lastSeenAt != null;
    }
}