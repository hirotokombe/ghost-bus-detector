package com.hirokombe.ghostbus.engine;

import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
public class TripStatusRules {

    private final TripStatusLimits limits;

    public TripStatusRules(TripStatusLimits limits) {
        this.limits = limits;
    }

    public TripStatus decide(TripFacts trip, FeedHealth feed, Instant now) {
        if (trip.currentStatus() == TripStatus.CANCELLED || trip.currentStatus() == TripStatus.COMPLETED) {
            return trip.currentStatus();
        }
        if (trip.cancelled()) {
            return TripStatus.CANCELLED;
        }
        if (!trip.seen()) {
            return decideNeverSeen(trip, feed, now);
        }
        return decideSeen(trip, feed, now);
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

    private TripStatus decideSeen(TripFacts trip, FeedHealth feed, Instant now) {
        Instant goneAt = trip.lastSeenAt().plus(limits.quietTime());
        if (now.isBefore(goneAt)) {
            return TripStatus.TRACKED;
        }
        if (trip.lastSeenStopSequence() == null || trip.lastStopSequence() == null) {
            return TripStatus.COMPLETED;
        }
        if (trip.lastSeenStopSequence() >= trip.lastStopSequence() - limits.nearEndStops()) {
            return TripStatus.COMPLETED;
        }
        // Watched the whole trip without a break, so the stop number isn't from before an outage
        if (feed.isHealthySince(trip.firstSeenAt())) {
            return TripStatus.VANISHED;
        }
        return TripStatus.TRACKED;
    }
}