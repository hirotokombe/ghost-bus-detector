package com.hirokombe.ghostbus.engine;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class TripFactsTest {

    private static final Instant START = Instant.parse("2026-11-30T05:01:00Z"); // 12:01 a.m. EST
    private static final Instant END = Instant.parse("2026-11-30T06:03:00Z");   // 1:03 a.m. EST

    @Test
    void endBeforeStartIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new TripFacts(TripStatus.SCHEDULED, END, START, 40, null, null, null, false));
    }

    @Test
    void onlyOneOfTheTwoSightingTimesIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new TripFacts(TripStatus.TRACKED, START, END, 40, null, START, 20, false));
    }
}