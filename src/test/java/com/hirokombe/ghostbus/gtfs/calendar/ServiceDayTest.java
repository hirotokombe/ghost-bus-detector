package com.hirokombe.ghostbus.gtfs.calendar;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ServiceDayTest {

    private static final ZoneId OTTAWA = ZoneId.of("America/Toronto");

    // Each line is one run: service date | GTFS seconds | expected moment (with its UTC offset)
    @ParameterizedTest(name = "{0} + {1} s -> {2}")
    @CsvSource(delimiter = '|', textBlock = """
            2026-11-29 | 0     | 2026-11-29T00:00-05:00
            2026-11-29 | 28800 | 2026-11-29T08:00-05:00
            2026-11-29 | 83820 | 2026-11-29T23:17-05:00
            2026-11-29 | 86400 | 2026-11-30T00:00-05:00
            2026-11-29 | 88800 | 2026-11-30T00:40-05:00
            2026-11-29 | 90180 | 2026-11-30T01:03-05:00
            2026-11-01 | 0     | 2026-11-01T01:00-04:00
            2026-11-01 | 28800 | 2026-11-01T08:00-05:00
            2027-03-14 | 0     | 2027-03-13T23:00-05:00
            2027-03-14 | 28800 | 2027-03-14T08:00-04:00
            """)
    void convertsGtfsSecondsToTheRightMoment(LocalDate serviceDate, int seconds, OffsetDateTime expected) {
        ServiceDay day = new ServiceDay(serviceDate, OTTAWA);

        assertEquals(expected.toInstant(), day.at(seconds));
    }

    @Test
    void rejectsNegativeSeconds() {
        ServiceDay day = new ServiceDay(LocalDate.of(2026, 11, 29), OTTAWA);

        assertThrows(IllegalArgumentException.class, () -> day.at(-1));
    }
}