package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.api.StatsResponse.RouteStats;
import com.hirokombe.ghostbus.engine.TripStatus;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static com.hirokombe.ghostbus.engine.TripStatus.*;
import static org.junit.jupiter.api.Assertions.*;

class StatsResponseTest {

    private static final LocalDate DEC_5 = LocalDate.of(2026, 12, 5);

    @Test
    void rowsOfOneRouteBecomeOneEntry() {
        StatsResponse stats = StatsResponse.from(DEC_5, List.of(
                new StatusCount("25", COMPLETED, 97),
                new StatusCount("25", GHOST, 2)));

        RouteStats route25 = stats.routes().get(0);
        assertEquals("25", route25.route());
        assertEquals(99, route25.trips());
        assertEquals(97, route25.counts().get(COMPLETED));
        assertEquals(2, route25.counts().get(GHOST));
    }

    @Test
    void everyStatusIsPresentWithZeroWhenNone() {
        StatsResponse stats = StatsResponse.from(DEC_5, List.of(new StatusCount("39", MISSING, 59)));

        assertEquals(TripStatus.values().length, stats.routes().get(0).counts().size());
        assertEquals(0, stats.routes().get(0).counts().get(GHOST));
        assertEquals(0, stats.totals().get(CANCELLED));
    }

    @Test
    void totalsAddUpEveryRoute() {
        StatsResponse stats = StatsResponse.from(DEC_5, List.of(
                new StatusCount("6", GHOST, 1),
                new StatusCount("25", GHOST, 2),
                new StatusCount("39", MISSING, 59)));

        assertEquals(3, stats.totals().get(GHOST));
        assertEquals(59, stats.totals().get(MISSING));
    }

    @Test
    void mostGhostsFirstThenRouteNumberOrder() {
        StatsResponse stats = StatsResponse.from(DEC_5, List.of(
                new StatusCount("39", COMPLETED, 80),
                new StatusCount("6", GHOST, 1),
                new StatusCount("110", COMPLETED, 40),
                new StatusCount("25", GHOST, 2),
                new StatusCount("10", COMPLETED, 90)));

        assertEquals(List.of("25", "6", "10", "39", "110"),
                stats.routes().stream().map(RouteStats::route).toList());
    }

    @Test
    void noTripsGiveNoRoutesAndZeroTotals() {
        StatsResponse stats = StatsResponse.from(DEC_5, List.of());

        assertTrue(stats.routes().isEmpty());
        assertEquals(0, stats.totals().get(GHOST));
    }
}