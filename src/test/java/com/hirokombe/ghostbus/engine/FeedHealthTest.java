package com.hirokombe.ghostbus.engine;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;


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

    // FROM REAL POLLS (times in UTC, from the first saving run on Dec 4, 2026)

    private static final Duration MAX_AGE = Duration.ofMinutes(3);

    private static final List<FeedSighting> STEADY_FEED = List.of(
            seen("19:58:01", "19:58:41"),
            seen("19:59:01", "19:59:42"),
            seen("20:00:04", "20:00:43"),
            seen("20:01:31", "20:01:44"),
            seen("20:02:32", "20:02:45"),
            seen("20:03:32", "20:03:46"),
            seen("20:04:01", "20:04:47"));

    @Test
    void steadyFeedIsHealthySinceTheFirstSighting() {
        FeedHealth health = FeedHealth.fromSightings(STEADY_FEED, utc("20:05:00"), MAX_AGE);

        assertEquals(utc("19:58:41"), health.healthySince());
    }

    @Test
    void feedThatStopsChangingTurnsUnhealthyAfterThreeMinutes() {
        // newest feed built 20:04:01 → fresh until 20:07:01
        assertNotNull(FeedHealth.fromSightings(STEADY_FEED, utc("20:07:01"), MAX_AGE).healthySince());   // exact tie: still healthy
        assertNull(FeedHealth.fromSightings(STEADY_FEED, utc("20:07:02"), MAX_AGE).healthySince());
    }

    @Test
    void afterAnOutageTheFeedIsHealthyOnlySinceItCameBack() {
        List<FeedSighting> outage = List.of(
                seen("19:58:01", "19:58:41"),
                seen("19:59:01", "19:59:42"),     // fresh until 20:02:01, then nothing new
                seen("20:15:00", "20:15:30"),     // back
                seen("20:16:00", "20:16:31"));

        FeedHealth health = FeedHealth.fromSightings(outage, utc("20:17:00"), MAX_AGE);

        assertEquals(utc("20:15:30"), health.healthySince());
    }

    @Test
    void feedThatArrivesAlreadyOldIsNotHealthy() {
        List<FeedSighting> stuck = List.of(seen("19:50:00", "19:58:41"));   // 8 min old when downloaded

        assertNull(FeedHealth.fromSightings(stuck, utc("19:59:00"), MAX_AGE).healthySince());
    }

    @Test
    void noFeedsYetIsUnhealthy() {
        assertNull(FeedHealth.fromSightings(List.of(), utc("20:00:00"), MAX_AGE).healthySince());
    }

    @Test
    void bothFeedsMustBeHealthy() {
        FeedHealth vehicles = new FeedHealth(utc("19:58:41"));
        FeedHealth tripUpdates = new FeedHealth(utc("19:59:12"));

        assertEquals(utc("19:59:12"), FeedHealth.both(vehicles, tripUpdates).healthySince());     // the later one
        assertNull(FeedHealth.both(vehicles, FeedHealth.unhealthy()).healthySince());
        assertNull(FeedHealth.both(FeedHealth.unhealthy(), tripUpdates).healthySince());
    }

    private static Instant utc(String time) {
        return Instant.parse("2026-12-04T" + time + "Z");
    }

    private static FeedSighting seen(String builtAt, String firstSeenAt) {
        return new FeedSighting(utc(builtAt), utc(firstSeenAt));
    }
}