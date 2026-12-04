package com.hirokombe.ghostbus.engine;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

public record FeedHealth(Instant healthySince) {

    public static FeedHealth unhealthy() {
        return new FeedHealth(null);
    }

    // True if the feed has been healthy without a break from this moment until now.
    public boolean isHealthySince(Instant moment) {
        return healthySince != null && !healthySince.isAfter(moment);
    }

    // Healthy while the newest feed is at most maxAge old; "since" = start of the current unbroken stretch.
    // sightings: each new feed timestamp with when we first downloaded it, oldest first.
    public static FeedHealth fromSightings(List<FeedSighting> sightings, Instant now, Duration maxAge) {
        Instant healthySince = null;
        Instant freshUntil = null;
        for (FeedSighting sighting : sightings) {
            Instant staleAt = sighting.feedTimestamp().plus(maxAge);
            if (sighting.firstSeenAt().isAfter(staleAt)) {          // already too old when it arrived
                healthySince = null;
                freshUntil = null;
                continue;
            }
            if (freshUntil == null || sighting.firstSeenAt().isAfter(freshUntil)) {   // gap: new stretch
                healthySince = sighting.firstSeenAt();
            }
            freshUntil = staleAt;
        }
        if (freshUntil == null || now.isAfter(freshUntil)) {
            return unhealthy();
        }
        return new FeedHealth(healthySince);
    }

    // Healthy only while both feeds are; since the later of the two
    public static FeedHealth both(FeedHealth first, FeedHealth second) {
        if (first.healthySince() == null || second.healthySince() == null) {
            return unhealthy();
        }
        Instant a = first.healthySince();
        Instant b = second.healthySince();
        return new FeedHealth(a.isAfter(b) ? a : b);
    }
}
