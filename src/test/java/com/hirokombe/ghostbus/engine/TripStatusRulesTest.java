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
        return new TripFacts(current, START, END, 40, null, null, null, false);
    }

    private static TripFacts seen(TripStatus current, String firstSeenAt, String lastSeenAt, Integer lastSeenStop) {
        return new TripFacts(current, START, END, 40, est(firstSeenAt), est(lastSeenAt), lastSeenStop, false);
    }

    // NEVER SEEN
    @Test
    void beforeTheStartIsScheduled() {   // example 1
        assertEquals(TripStatus.SCHEDULED,
                RULES.decide(neverSeen(TripStatus.SCHEDULED), HEALTHY, est("2026-11-29T23:55")));
    }

    @Test
    void insideTheGracePeriodIsDue() {   // example 2
        assertEquals(TripStatus.DUE,
                RULES.decide(neverSeen(TripStatus.SCHEDULED), HEALTHY, est("2026-11-30T00:05")));
    }

    @Test
    void afterTheGracePeriodIsMissing() {   // example 3
        assertEquals(TripStatus.MISSING,
                RULES.decide(neverSeen(TripStatus.DUE), HEALTHY, est("2026-11-30T00:12")));
    }

    @Test
    void notSeenAfterTheEndWithAHealthyFeedIsAGhost() {   // example 4
        assertEquals(TripStatus.GHOST,
                RULES.decide(neverSeen(TripStatus.MISSING), HEALTHY, est("2026-11-30T01:05")));
    }

    @Test
    void feedBackOnlyAfterTheStartStaysMissing() {   // example 5
        FeedHealth healthySince1230 = new FeedHealth(est("2026-11-30T00:30"));
        assertEquals(TripStatus.MISSING,
                RULES.decide(neverSeen(TripStatus.MISSING), healthySince1230, est("2026-11-30T01:05")));
    }

    @Test
    void unhealthyFeedNeverMakesAGhost() {   // example 6
        assertEquals(TripStatus.MISSING,
                RULES.decide(neverSeen(TripStatus.MISSING), FeedHealth.unhealthy(), est("2026-11-30T01:05")));
    }

    @Test
    void appOffDuringTheWholeTripJumpsStraightToGhost() {   // example 7
        assertEquals(TripStatus.GHOST,
                RULES.decide(neverSeen(TripStatus.SCHEDULED), HEALTHY, est("2026-11-30T02:00")));
    }

    // SEEN (first seen 12:05 a.m. unless stated)
    @Test
    void ghostSeenLateBecomesTracked() {   // example 8
        assertEquals(TripStatus.TRACKED,
                RULES.decide(seen(TripStatus.GHOST, "2026-11-30T01:10", "2026-11-30T01:10", 2),
                        HEALTHY, est("2026-11-30T01:10")));
    }

    @Test
    void seenRecentlyIsTracked() {   // example 9
        assertEquals(TripStatus.TRACKED,
                RULES.decide(seen(TripStatus.TRACKED, "2026-11-30T00:05", "2026-11-30T00:40", 20),
                        HEALTHY, est("2026-11-30T00:50")));
    }

    @Test
    void quietFarFromTheEndIsVanished() {   // example 10
        assertEquals(TripStatus.VANISHED,
                RULES.decide(seen(TripStatus.TRACKED, "2026-11-30T00:05", "2026-11-30T00:40", 20),
                        HEALTHY, est("2026-11-30T00:56")));
    }

    @Test
    void quietAfterAnOutageStaysTracked() {   // example 11
        FeedHealth healthySince1250 = new FeedHealth(est("2026-11-30T00:50"));
        assertEquals(TripStatus.TRACKED,
                RULES.decide(seen(TripStatus.TRACKED, "2026-11-30T00:05", "2026-11-30T00:40", 20),
                        healthySince1250, est("2026-11-30T00:56")));
    }

    @Test
    void vanishedSeenAgainIsTracked() {   // example 12
        assertEquals(TripStatus.TRACKED,
                RULES.decide(seen(TripStatus.VANISHED, "2026-11-30T00:05", "2026-11-30T01:00", 30),
                        HEALTHY, est("2026-11-30T01:00")));
    }

    @Test
    void quietNearTheEndIsCompleted() {   // example 13
        assertEquals(TripStatus.COMPLETED,
                RULES.decide(seen(TripStatus.TRACKED, "2026-11-30T00:05", "2026-11-30T01:02", 39),
                        HEALTHY, est("2026-11-30T01:18")));
    }

    @Test
    void quietWithUnknownStopIsCompleted() {   // example 14
        assertEquals(TripStatus.COMPLETED,
                RULES.decide(seen(TripStatus.TRACKED, "2026-11-30T00:05", "2026-11-30T01:02", null),
                        HEALTHY, est("2026-11-30T01:18")));
    }

    @Test
    void outageDuringTheTripStaysTracked() {   // example 19
        FeedHealth healthySince1230 = new FeedHealth(est("2026-11-30T00:30"));   // broken before 12:30
        assertEquals(TripStatus.TRACKED,
                RULES.decide(seen(TripStatus.TRACKED, "2026-11-30T00:05", "2026-11-30T00:40", 20),
                        healthySince1230, est("2026-11-30T00:56")));
    }

    // Seen 12:05–12:40 a.m. heading to stop 20 of 40; the same bus first seen on another trip at this time
    private static TripFacts seenThenBusOnAnotherTrip(String busNextSeenAt) {
        return new TripFacts(TripStatus.TRACKED, START, END, 40,
                est("2026-11-30T00:05"), est("2026-11-30T00:40"), 20, false, est(busNextSeenAt));
    }

    @Test
    void busOnItsNextTripSoonAfterIsCompleted() {   // example 20
        assertEquals(TripStatus.COMPLETED,
                RULES.decide(seenThenBusOnAnotherTrip("2026-11-30T00:41"), HEALTHY, est("2026-11-30T00:56")));
    }

    @Test
    void busOnAnotherTripOnlyMuchLaterIsVanished() {   // example 21
        assertEquals(TripStatus.VANISHED,
                RULES.decide(seenThenBusOnAnotherTrip("2026-11-30T01:10"), HEALTHY, est("2026-11-30T01:12")));
    }

    // CANCELLED AND FINAL STATES
    @Test
    void trackedThenCancelledIsCancelled() {   // example 15
        TripFacts trip = new TripFacts(TripStatus.TRACKED, START, END, 40,
                est("2026-11-30T00:05"), est("2026-11-30T00:40"), 20, true);
        assertEquals(TripStatus.CANCELLED, RULES.decide(trip, HEALTHY, est("2026-11-30T00:45")));
    }

    @Test
    void completedStaysCompletedEvenIfCancelled() {   // example 16
        TripFacts trip = new TripFacts(TripStatus.COMPLETED, START, END, 40,
                est("2026-11-30T00:05"), est("2026-11-30T01:02"), 39, true);
        assertEquals(TripStatus.COMPLETED, RULES.decide(trip, HEALTHY, est("2026-11-30T01:20")));
    }

    @Test
    void cancelledStaysCancelledEvenIfSeen() {   // example 17
        TripFacts trip = new TripFacts(TripStatus.CANCELLED, START, END, 40,
                est("2026-11-30T00:30"), est("2026-11-30T00:30"), 5, false);
        assertEquals(TripStatus.CANCELLED, RULES.decide(trip, HEALTHY, est("2026-11-30T00:30")));
    }

    @Test
    void cancelledBeforeItLeavesIsNotAGhost() {   // example 18
        TripFacts trip = new TripFacts(TripStatus.SCHEDULED, START, END, 40, null, null, null, true);
        assertEquals(TripStatus.CANCELLED, RULES.decide(trip, HEALTHY, est("2026-11-30T01:05")));
    }

    // VERDICTS SURVIVE A LATER OUTAGE
    @Test
    void ghostStaysAGhostAfterALaterOutage() {   // example 22
        TripFacts trip = new TripFacts(TripStatus.GHOST, START, END, 40, null, null, null, false);
        FeedHealth healthySince130 = new FeedHealth(est("2026-11-30T01:30"));   // outage after the 1:03 end
        assertEquals(TripStatus.GHOST, RULES.decide(trip, healthySince130, est("2026-11-30T01:35")));
    }

    @Test
    void vanishedStaysVanishedAfterALaterOutage() {   // example 23
        TripFacts trip = new TripFacts(TripStatus.VANISHED, START, END, 40,
                est("2026-11-30T00:05"), est("2026-11-30T00:40"), 20, false);
        FeedHealth healthySince100 = new FeedHealth(est("2026-11-30T01:00"));   // outage after the 12:56 verdict
        assertEquals(TripStatus.VANISHED, RULES.decide(trip, healthySince100, est("2026-11-30T01:05")));
    }
}