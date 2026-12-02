package com.hirokombe.ghostbus.engine;

import java.time.Instant;

public record FeedHealth(Instant healthySince) {

    public static FeedHealth unhealthy() {
        return new FeedHealth(null);
    }

    // True if the feed has been healthy without a break from this moment until now.
    public boolean isHealthySince(Instant moment) {
        return healthySince != null && !healthySince.isAfter(moment);
    }
}
