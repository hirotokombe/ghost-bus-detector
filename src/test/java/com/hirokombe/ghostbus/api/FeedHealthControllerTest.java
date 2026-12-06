package com.hirokombe.ghostbus.api;

import com.hirokombe.ghostbus.engine.FeedHealth;
import com.hirokombe.ghostbus.realtime.FeedHealthService;
import com.hirokombe.ghostbus.realtime.FeedPoll;
import com.hirokombe.ghostbus.realtime.FeedPollRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static com.hirokombe.ghostbus.realtime.FeedType.TRIP_UPDATES;
import static com.hirokombe.ghostbus.realtime.FeedType.VEHICLE_POSITIONS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@WebMvcTest(FeedHealthController.class)
@Import(FeedHealthControllerTest.FixedClock.class)
class FeedHealthControllerTest {

    private static final Instant NOW = at("19:30:00");   // Sat Dec 5, 2:30 p.m. EST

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
    private FeedHealthService feedHealth;

    @MockitoBean
    private FeedPollRepository polls;

    @Test
    void healthyFeeds() {
        when(feedHealth.current(NOW)).thenReturn(new FeedHealth(at("17:16:20")));
        when(polls.latestSuccess(VEHICLE_POSITIONS)).thenReturn(Optional.of(
                FeedPoll.succeeded(VEHICLE_POSITIONS, at("19:29:42"), at("19:29:01"), 256)));
        when(polls.latestSuccess(TRIP_UPDATES)).thenReturn(Optional.of(
                FeedPoll.succeeded(TRIP_UPDATES, at("19:29:43"), at("19:29:21"), 640)));

        assertThat(mvc.get().uri("/api/feed/health"))
                .hasStatusOk()
                .bodyJson()
                .isLenientlyEqualTo("""
                        {
                          "checkedAt": "2026-12-05T19:30:00Z",
                          "healthy": true,
                          "healthySince": "2026-12-05T17:16:20Z",
                          "vehiclePositions": {
                            "lastSuccessfulPollAt": "2026-12-05T19:29:42Z",
                            "builtAt": "2026-12-05T19:29:01Z",
                            "ageSeconds": 59,
                            "entityCount": 256
                          },
                          "tripUpdates": {
                            "lastSuccessfulPollAt": "2026-12-05T19:29:43Z",
                            "builtAt": "2026-12-05T19:29:21Z",
                            "ageSeconds": 39,
                            "entityCount": 640
                          }
                        }
                        """);
    }

    @Test
    void feedDownForTenMinutes() {
        when(feedHealth.current(NOW)).thenReturn(FeedHealth.unhealthy());
        when(polls.latestSuccess(VEHICLE_POSITIONS)).thenReturn(Optional.of(
                FeedPoll.succeeded(VEHICLE_POSITIONS, at("19:20:12"), at("19:19:31"), 251)));
        when(polls.latestSuccess(TRIP_UPDATES)).thenReturn(Optional.of(
                FeedPoll.succeeded(TRIP_UPDATES, at("19:20:13"), at("19:19:51"), 633)));

        assertThat(mvc.get().uri("/api/feed/health"))
                .hasStatusOk()
                .bodyJson()
                .isLenientlyEqualTo("""
                        {
                          "healthy": false,
                          "healthySince": null,
                          "vehiclePositions": {"ageSeconds": 629},
                          "tripUpdates": {"ageSeconds": 609}
                        }
                        """);
    }

    @Test
    void neverPolled() {
        when(feedHealth.current(NOW)).thenReturn(FeedHealth.unhealthy());
        when(polls.latestSuccess(VEHICLE_POSITIONS)).thenReturn(Optional.empty());
        when(polls.latestSuccess(TRIP_UPDATES)).thenReturn(Optional.empty());

        assertThat(mvc.get().uri("/api/feed/health"))
                .hasStatusOk()
                .bodyJson()
                .isLenientlyEqualTo("""
                        {"healthy": false, "vehiclePositions": null, "tripUpdates": null}
                        """);
    }

    private static Instant at(String utcTime) {
        return Instant.parse("2026-12-05T" + utcTime + "Z");
    }
}