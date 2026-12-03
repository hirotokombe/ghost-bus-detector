package com.hirokombe.ghostbus.engine;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TripStatusRulesTest {

    private static final TripStatusRules RULES = new TripStatusRules(
            new TripStatusLimits(Duration.ofMinutes(10), Duration.ofMinutes(15), 2));

    private static final Instant START = est("2026-11-30T00:01");
    private static final Instant END = est("2026-11-30T01:03");
    private static final FeedHealth HEALTHY = new FeedHealth(est("2026-11-29T23:00"));

    // Reads an Ottawa winter time (EST, UTC−5), e.g. "2026-11-30T00:12" = 12:12 a.m.
    private static Instant est(String localTime) {
        return OffsetDateTime.parse(localTime + "-05:00").toInstant();
    }

    private static TripFacts neverSeen(TripStatus current) {
        return new TripFacts(current, START, END, 40, null, null, false);
    }

    private static TripFacts seen(TripStatus current, String lastSeenAt, Integer lastSeenStop) {
        return new TripFacts(current, START, END, 40, est(lastSeenAt), lastSeenStop, false);
    }

    // NEVER SEEN
    @Test
    void beforeTheStartIsScheduled() {
        assertEquals(TripStatus.SCHEDULED,
                RULES.decide(neverSeen(TripStatus.SCHEDULED), HEALTHY, est("2026-11-29T23:55")));
    }

    @Test
    void insideTheGracePeriodIsDue() {
        assertEquals(TripStatus.DUE,
                RULES.decide(neverSeen(TripStatus.SCHEDULED), HEALTHY, est("2026-11-30T00:05")));
    }

    @Test
    void afterTheGracePeriodIsMissing() {
        assertEquals(TripStatus.MISSING,
                RULES.decide(neverSeen(TripStatus.DUE), HEALTHY, est("2026-11-30T00:12")));
    }

    @Test
    void notSeenAfterTheEndWithAHealthyFeedIsAGhost() {
        assertEquals(TripStatus.GHOST,
                RULES.decide(neverSeen(TripStatus.MISSING), HEALTHY, est("2026-11-30T01:05")));
    }

    @Test
    void feedBackOnlyAfterTheStartStaysMissing() {
        FeedHealth healthySince1230 = new FeedHealth(est("2026-11-30T00:30"));
        assertEquals(TripStatus.MISSING,
                RULES.decide(neverSeen(TripStatus.MISSING), healthySince1230, est("2026-11-30T01:05")));
    }

    @Test
    void unhealthyFeedNeverMakesAGhost() {
        assertEquals(TripStatus.MISSING,
                RULES.decide(neverSeen(TripStatus.MISSING), FeedHealth.unhealthy(), est("2026-11-30T01:05")));
    }

    @Test
    void appOffDuringTheWholeTripJumpsStraightToGhost() {
        assertEquals(TripStatus.GHOST,
                RULES.decide(neverSeen(TripStatus.SCHEDULED), HEALTHY, est("2026-11-30T02:00")));
    }

    // SEEN
    @Test
    void ghostSeenLateBecomesTracked() {   // example 8
        assertEquals(TripStatus.TRACKED,
                RULES.decide(seen(TripStatus.GHOST, "2026-11-30T01:10", 2), HEALTHY, est("2026-11-30T01:10")));
    }

    @Test
    void seenRecentlyIsTracked() {   // example 9
        assertEquals(TripStatus.TRACKED,
                RULES.decide(seen(TripStatus.TRACKED, "2026-11-30T00:40", 20), HEALTHY, est("2026-11-30T00:50")));
    }

    @Test
    void quietFarFromTheEndIsVanished() {   // example 10
        assertEquals(TripStatus.VANISHED,
                RULES.decide(seen(TripStatus.TRACKED, "2026-11-30T00:40", 20), HEALTHY, est("2026-11-30T00:56")));
    }

    @Test
    void quietAfterAnOutageStaysTracked() {   // example 11
        FeedHealth healthySince1250 = new FeedHealth(est("2026-11-30T00:50"));
        assertEquals(TripStatus.TRACKED,
                RULES.decide(seen(TripStatus.TRACKED, "2026-11-30T00:40", 20), healthySince1250, est("2026-11-30T00:56")));
    }

    @Test
    void vanishedSeenAgainIsTracked() {   // example 12
        assertEquals(TripStatus.TRACKED,
                RULES.decide(seen(TripStatus.VANISHED, "2026-11-30T01:00", 30), HEALTHY, est("2026-11-30T01:00")));
    }

    @Test
    void quietNearTheEndIsCompleted() {   // example 13
        assertEquals(TripStatus.COMPLETED,
                RULES.decide(seen(TripStatus.TRACKED, "2026-11-30T01:02", 39), HEALTHY, est("2026-11-30T01:18")));
    }

    @Test
    void quietWithUnknownStopIsCompleted() {   // example 14
        assertEquals(TripStatus.COMPLETED,
                RULES.decide(seen(TripStatus.TRACKED, "2026-11-30T01:02", null), HEALTHY, est("2026-11-30T01:18")));
    }
}