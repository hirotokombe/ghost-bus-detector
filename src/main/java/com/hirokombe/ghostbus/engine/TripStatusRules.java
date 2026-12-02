package com.hirokombe.ghostbus.engine;

import java.time.Instant;

public class TripStatusRules {

    private final TripStatusLimits limits;

    public TripStatusRules(TripStatusLimits limits) {
        this.limits = limits;
    }

    public TripStatus decide(TripFacts trip, FeedHealth feed, Instant now) {
        throw new UnsupportedOperationException("not written yet");
    }
}