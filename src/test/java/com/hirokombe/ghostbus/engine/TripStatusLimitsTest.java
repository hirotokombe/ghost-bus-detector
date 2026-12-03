package com.hirokombe.ghostbus.engine;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertThrows;

class TripStatusLimitsTest {

    @Test
    void missingDurationIsRejected() {
        assertThrows(NullPointerException.class,
                () -> new TripStatusLimits(null, Duration.ofMinutes(15), 2));
    }
}