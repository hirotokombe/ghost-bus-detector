package com.hirokombe.ghostbus.api;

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

import static com.hirokombe.ghostbus.engine.TripStatus.COMPLETED;
import static com.hirokombe.ghostbus.engine.TripStatus.GHOST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@WebMvcTest(StatsController.class)
@Import(StatsControllerTest.FixedClock.class)
class StatsControllerTest {

    // Sat Dec 5, 10:10 p.m. in Ottawa, which is already Sun Dec 6 in UTC
    private static final Instant NOW = Instant.parse("2026-12-06T03:10:00Z");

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
    private StatsRepository stats;

    @Test
    void noDateMeansTodayInOttawa() {
        when(stats.countByRouteAndStatus(LocalDate.of(2026, 12, 5))).thenReturn(List.of(
                new StatusCount("25", COMPLETED, 97),
                new StatusCount("25", GHOST, 2)));

        assertThat(mvc.get().uri("/api/stats"))
                .hasStatusOk()
                .bodyJson()
                .isLenientlyEqualTo("""
                        {
                          "date": "2026-12-05",
                          "totals": {"GHOST": 2, "COMPLETED": 97, "MISSING": 0},
                          "routes": [
                            {"route": "25", "trips": 99, "counts": {"GHOST": 2, "COMPLETED": 97, "VANISHED": 0}}
                          ]
                        }
                        """);
    }

    @Test
    void aDateShowsThatDay() {
        when(stats.countByRouteAndStatus(LocalDate.of(2026, 12, 4))).thenReturn(List.of(
                new StatusCount("41", GHOST, 1)));

        assertThat(mvc.get().uri("/api/stats?date=2026-12-04"))
                .hasStatusOk()
                .bodyJson()
                .isLenientlyEqualTo("""
                        {"date": "2026-12-04", "totals": {"GHOST": 1}, "routes": [{"route": "41"}]}
                        """);
    }

    @Test
    void dateMustBeYearMonthDay() {
        assertThat(mvc.get().uri("/api/stats?date=05/12/2026")).hasStatus(HttpStatus.BAD_REQUEST);
    }
}