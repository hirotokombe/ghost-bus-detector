package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.api.TripListResponse.Trip;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static com.hirokombe.ghostbus.engine.TripStatus.GHOST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@WebMvcTest(TripController.class)
@Import(TripControllerTest.FixedClock.class)
class TripControllerTest {

    // Sat Dec 5, 9:30 p.m. in Ottawa, which is already Sun Dec 6 in UTC
    private static final Instant NOW = Instant.parse("2026-12-06T02:30:00Z");
    private static final LocalDate DEC_5 = LocalDate.of(2026, 12, 5);

    @TestConfiguration
    static class FixedClock {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private TripSearchRepository trips;

    @Test
    void noDateMeansTodayInOttawa() {
        when(trips.find(DEC_5, null, null)).thenReturn(List.of());

        assertThat(mvc.get().uri("/api/trips"))
                .hasStatusOk()
                .bodyJson()
                .isLenientlyEqualTo("""
                        {"date": "2026-12-05", "route": null, "status": null, "count": 0, "trips": []}
                        """);
    }

    @Test
    void filtersArePassedOnAndTheTripsReturned() {
        when(trips.find(DEC_5, "39", GHOST)).thenReturn(List.of(
                ghost("39-1632", "Blair", "21:32", "22:05"),
                ghost("39-1755", "Trim", "22:55", "23:40")));

        assertThat(mvc.get().uri("/api/trips?date=2026-12-05&route=39&status=GHOST"))
                .hasStatusOk()
                .bodyJson()
                .isLenientlyEqualTo("""
                        {
                          "date": "2026-12-05", "route": "39", "status": "GHOST", "count": 2,
                          "trips": [
                            {"tripId": "39-1632", "route": "39", "headsign": "Blair",
                             "scheduledStart": "2026-12-05T21:32:00Z", "status": "GHOST",
                             "firstSeenAt": null, "vehicleId": null, "lastStop": 40},
                            {"tripId": "39-1755", "headsign": "Trim"}
                          ]
                        }
                        """);
    }

    @Test
    void unknownStatusIsABadRequest() {
        assertThat(mvc.get().uri("/api/trips?status=BANANA")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void dateMustBeYearMonthDay() {
        assertThat(mvc.get().uri("/api/trips?date=05/12/2026")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    // A route 39 trip that never showed up (IDs and stop numbers made up; times are the real block's)
    private static Trip ghost(String tripId, String headsign, String startUtc, String endUtc) {
        Instant start = Instant.parse("2026-12-05T" + startUtc + ":00Z");
        Instant end = Instant.parse("2026-12-05T" + endUtc + ":00Z");
        return new Trip(tripId, "39", headsign, start, end, GHOST, end, null, null, null, null, 40);
    }
}