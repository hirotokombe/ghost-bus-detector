package com.hirokombe.ghostbus.engine;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FeedHealthTest {

    private static final Instant TRIP_START = Instant.parse("2026-11-30T05:01:00Z"); // 12:01 a.m. EST

    @Test
    void healthyBeforeTheMomentCounts() {
        FeedHealth feed = new FeedHealth(Instant.parse("2026-11-30T04:00:00Z")); // 11:00 p.m. EST
        assertTrue(feed.isHealthySince(TRIP_START));
    }

    @Test
    void healthyAfterTheMomentDoesNotCount() {
        FeedHealth feed = new FeedHealth(Instant.parse("2026-11-30T05:30:00Z")); // 12:30 a.m. EST
        assertFalse(feed.isHealthySince(TRIP_START));
    }

    @Test
    void unhealthyNeverCounts() {
        assertFalse(FeedHealth.unhealthy().isHealthySince(TRIP_START));
    }

    @Test
    void healthyAtExactlyTheMomentCounts() {
        FeedHealth feed = new FeedHealth(TRIP_START);
        assertTrue(feed.isHealthySince(TRIP_START));
    }
}