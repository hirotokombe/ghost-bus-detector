package com.hirokombe.ghostbus.engine;

import java.time.Instant;

public class TripStatusRules {

    private final TripStatusLimits limits;

    public TripStatusRules(TripStatusLimits limits) {
        this.limits = limits;
    }

    public TripStatus decide(TripFacts trip, FeedHealth feed, Instant now) {
        if (!trip.seen()) {
            return decideNeverSeen(trip, feed, now);
        }
        throw new UnsupportedOperationException("seen trips not written yet");
    }

    private TripStatus decideNeverSeen(TripFacts trip, FeedHealth feed, Instant now) {
        if (now.isBefore(trip.scheduledStart())) {
            return TripStatus.SCHEDULED;
        }
        Instant graceEnds = trip.scheduledStart().plus(limits.gracePeriod());
        if (now.isBefore(graceEnds)) {
            return TripStatus.DUE;
        }
        if (now.isBefore(trip.scheduledEnd())) {
            return TripStatus.MISSING;
        }
        if (feed.isHealthySince(trip.scheduledStart())) {
            return TripStatus.GHOST;
        }
        return TripStatus.MISSING;
    }
}